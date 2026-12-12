use std::{
    collections::{BTreeMap, BTreeSet},
    sync::{
        Arc,
        atomic::{AtomicU64, Ordering},
    },
    time::Duration,
};

use anyhow::{Context, Result, bail};
use futures_util::FutureExt;
use rmcp::{
    ErrorData, RoleServer, ServerHandler,
    model::{
        CallToolRequestParams, CallToolResponse, CallToolResult, ContentBlock, Implementation,
        InitializeRequestParams, InitializeResult, ListResourcesResult, ListToolsResult,
        PaginatedRequestParams, ProtocolVersion, ReadResourceRequestParams, ReadResourceResponse,
        ReadResourceResult, Resource, ResourceContents, ServerCapabilities, ServerConfig, Tool,
    },
    service::{NotificationContext, RequestContext},
};
use serde::Deserialize;
use serde_json::{Value, json};
use tokio::sync::Mutex;
use tokio_util::sync::CancellationToken;

use crate::{
    agent::{Runtime, dashboard, tools as agent},
    bridge::{Bridge, BridgeError},
    channel::{self, Channel},
    monitor::Factory,
    script::{HostError, ScriptHost},
};

#[derive(Deserialize)]
struct Definition {
    method: String,
    group: String,
    kind: Option<String>,
    #[serde(default)]
    untrusted: bool,
    #[serde(default)]
    supervised: bool,
    tool: Tool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Export {
    groups: Vec<String>,
    profiles: BTreeMap<String, Vec<String>>,
    instructions: String,
    untrusted_notice: String,
    tools: Vec<Definition>,
    aero_tools: Vec<Definition>,
    #[serde(default)]
    aero_test_tools: Vec<Definition>,
    experiments: BTreeMap<String, Vec<usize>>,
    variants: Vec<Definition>,
    agent_instructions: String,
    script_instructions: String,
    extensions: Vec<LocalDefinition>,
    dashboard_resource: Resource,
}

#[derive(Clone, Copy, Deserialize)]
#[serde(rename_all = "lowercase")]
enum LocalTool {
    Agent,
    Script,
    Dashboard,
    Aero,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct LocalDefinition {
    #[serde(rename = "type")]
    kind: LocalTool,
    #[serde(default)]
    needs_runtime: bool,
    tool: Tool,
}

struct Checked {
    definition: Definition,
    validator: jsonschema::Validator,
    schema: Value,
}

pub struct Catalogue {
    entries: BTreeMap<String, Arc<Checked>>,
    order: Vec<Tool>,
    instructions: String,
    untrusted_notice: String,
    factory_validators: BTreeMap<String, jsonschema::Validator>,
    local_entries: BTreeMap<String, (LocalTool, jsonschema::Validator, Value)>,
    local_tools: Vec<Tool>,
    scriptable: BTreeMap<String, Arc<Checked>>,
    script_helpers: Vec<String>,
    agent_enabled: bool,
    scripts_enabled: bool,
    dashboard_enabled: bool,
    dashboard_resource: Resource,
}

impl Catalogue {
    pub fn load() -> Result<Self> {
        let export: Export = serde_json::from_str(include_str!("catalogue.json"))?;
        let selection = std::env::var("MCPFABRIC_TOOLSETS").unwrap_or_default();
        let groups = selection
            .split(',')
            .map(str::trim)
            .map(str::to_ascii_lowercase)
            .filter(|s| !s.is_empty())
            .collect::<BTreeSet<_>>();
        let readonly = groups.contains("readonly");
        let mut enabled = BTreeSet::from(["info".to_owned()]);
        if groups.iter().all(|name| name == "readonly") {
            enabled.extend(export.groups.iter().cloned());
        }
        for name in groups.iter().filter(|name| name.as_str() != "readonly") {
            if let Some(profile) = export.profiles.get(name) {
                enabled.extend(profile.iter().cloned());
            } else if export.groups.contains(name) {
                enabled.insert(name.clone());
            } else {
                bail!("MCPFABRIC_TOOLSETS: unknown tool set \"{name}\"");
            }
        }
        let is_true = |name: &str| std::env::var(name).as_deref() == Ok("true");
        let enabled_flag = |name| {
            !std::env::var(name).is_ok_and(|value| {
                matches!(
                    value.to_ascii_lowercase().as_str(),
                    "0" | "false" | "off" | "no"
                )
            })
        };
        let agent_enabled = enabled.contains("agent") && enabled_flag("MCPFABRIC_AGENT");
        let scripts_configured = enabled.contains("script") && enabled_flag("MCPFABRIC_SCRIPTS");
        let scripts_enabled = scripts_configured && !readonly;
        let dashboard_enabled = agent_enabled && !readonly;
        let mut instructions = export.instructions;
        if agent_enabled {
            instructions.push_str(&export.agent_instructions);
        }
        if scripts_configured {
            instructions.push_str(&export.script_instructions);
        }
        let mut definitions = export.tools;
        let base_count = definitions.len();
        if is_true("MECHAGENT_EXPERIMENTAL_RECIPES") {
            let options = [
                "PRODUCTION",
                "EXECUTION",
                "PROVENANCE",
                "LOGISTICS_CLOSURE",
                "FACTORY_PLANNER",
            ];
            let mask = options.iter().enumerate().fold(0_u32, |mask, (bit, flag)| {
                mask | (u32::from(is_true(&format!("MECHAGENT_EXPERIMENTAL_{flag}"))) << bit)
            });
            let mut variants = export.variants.into_iter().map(Some).collect::<Vec<_>>();
            for index in &export.experiments[&mask.to_string()] {
                definitions.push(
                    variants[*index]
                        .take()
                        .context("Duplicate tool variant in one profile")?,
                );
            }
        }
        if is_true("MECHAGENT_EXPERIMENTAL_AERO") {
            definitions.extend(export.aero_tools);
        }
        if is_true("MECHAGENT_EXPERIMENTAL_AERO_TEST") && !readonly {
            definitions.extend(export.aero_test_tools);
        }
        let mut entries = BTreeMap::new();
        let mut order = Vec::new();
        let mut scriptable = BTreeMap::new();
        let mut script_helpers = Vec::new();
        for (index, definition) in definitions.into_iter().enumerate() {
            let read_only_hint = definition
                .tool
                .annotations
                .as_ref()
                .and_then(|a| a.read_only_hint);
            let served =
                enabled.contains(&definition.group) && (!readonly || read_only_hint == Some(true));
            let in_scripts = scripts_enabled
                && index < base_count
                && !definition.supervised
                && !definition.method.starts_with("supervised.");
            if !served && !in_scripts {
                continue;
            }
            let schema = Value::Object((*definition.tool.input_schema).clone());
            let validator = jsonschema::validator_for(&schema).map_err(|err| {
                anyhow::anyhow!("Invalid schema for {}: {err}", definition.tool.name)
            })?;
            let entry = Arc::new(Checked {
                definition,
                validator,
                schema,
            });
            let name = entry.definition.tool.name.to_string();
            if served {
                order.push(entry.definition.tool.clone());
                entries.insert(name.clone(), entry.clone());
            }
            if in_scripts {
                script_helpers.push(name.clone());
                scriptable.insert(name, entry.clone());
                scriptable.insert(entry.definition.method.clone(), entry);
            }
        }
        let mut factory_validators = BTreeMap::new();
        if enabled.contains("world") {
            for name in ["factory_overview", "factory_history"] {
                let tool = factory_tool(name);
                let schema = Value::Object((*tool.input_schema).clone());
                let validator = jsonschema::validator_for(&schema)
                    .map_err(|err| anyhow::anyhow!("Invalid schema for {name}: {err}"))?;
                factory_validators.insert(name.to_owned(), validator);
                order.push(tool);
            }
        }
        let mut local_entries = BTreeMap::new();
        let mut local_tools = Vec::new();
        for def in export.extensions {
            let served = match def.kind {
                LocalTool::Agent => {
                    agent_enabled
                        && (!readonly
                            || def.tool.annotations.as_ref().and_then(|a| a.read_only_hint)
                                == Some(true))
                }
                LocalTool::Script => scripts_enabled && (!def.needs_runtime || agent_enabled),
                LocalTool::Dashboard => dashboard_enabled,
                LocalTool::Aero => is_true("MECHAGENT_EXPERIMENTAL_AERO"),
            };
            if served {
                let schema = Value::Object((*def.tool.input_schema).clone());
                let validator = jsonschema::validator_for(&schema).map_err(|err| {
                    anyhow::anyhow!("Invalid schema for {}: {err}", def.tool.name)
                })?;
                local_entries.insert(def.tool.name.to_string(), (def.kind, validator, schema));
                local_tools.push(def.tool);
            }
        }
        Ok(Self {
            entries,
            order,
            instructions,
            untrusted_notice: export.untrusted_notice,
            factory_validators,
            local_entries,
            local_tools,
            scriptable,
            script_helpers,
            agent_enabled,
            scripts_enabled,
            dashboard_enabled,
            dashboard_resource: export.dashboard_resource,
        })
    }

    async fn script_call(
        &self,
        bridge: &Bridge,
        name: &str,
        mut args: Value,
    ) -> Result<Value, HostError> {
        let error = |code: &str, message| HostError {
            code: code.into(),
            message,
            data: None,
        };
        if name.starts_with("supervised") {
            return Err(error(
                "forbidden",
                format!(
                    "{name} is not available to scripts: supervised actions need the supervisor session; use the supervised_* tools"
                ),
            ));
        }
        let tool = self.scriptable.get(name).ok_or_else(|| error("unknown_method",
            format!("unknown method \"{name}\": use a bridge tool name (get_self) or its method (player.getState)")))?;
        let tool_name = &tool.definition.tool.name;
        if !args.is_object() {
            return Err(error(
                "invalid_params",
                format!("{tool_name} takes an object of parameters"),
            ));
        }
        // Script arguments follow the same schema and strip unknown fields as normal MCP arguments.
        if let Err(err) = tool.validator.validate(&args) {
            return Err(error(
                "invalid_params",
                format!("invalid parameters for {tool_name}: {err}"),
            ));
        }
        strip_extra(&tool.schema, &mut args);
        bridge
            .call(&tool.definition.method, args)
            .await
            .map_err(|err| HostError {
                code: err.code,
                message: err.message,
                data: err.data,
            })
    }
}

#[derive(Clone)]
pub struct Extensions {
    runtime: Option<Arc<Runtime>>,
    scripts: Option<Arc<ScriptHost>>,
}

impl Extensions {
    pub fn new(bridge: &Bridge, catalogue: &Arc<Catalogue>) -> Self {
        let runtime = catalogue
            .agent_enabled
            .then(|| Runtime::new(bridge.clone(), catalogue.scripts_enabled));
        let scripts = catalogue.scripts_enabled.then(|| {
            let invoke = {
                let cat = catalogue.clone();
                let bridge = bridge.clone();
                Arc::new(move |name: String, args| {
                    let cat = cat.clone();
                    let bridge = bridge.clone();
                    async move { cat.script_call(&bridge, &name, args).await }.boxed()
                })
            };
            Arc::new(ScriptHost::new(
                bridge.clone(),
                runtime.clone(),
                catalogue.script_helpers.clone(),
                invoke,
            ))
        });
        Self { runtime, scripts }
    }

    fn cancel_script(&self, owner: u64) {
        if let Some(scripts) = &self.scripts {
            scripts.cancel_owner(owner);
        }
    }
}

#[derive(Clone)]
pub enum FactoryAccess {
    Local(Factory),
    Remote {
        client: reqwest::Client,
        url: String,
    },
}

impl FactoryAccess {
    pub fn remote(port: u16) -> Result<Self> {
        let client = reqwest::Client::builder()
            .no_proxy()
            .timeout(Duration::from_secs(5))
            .redirect(reqwest::redirect::Policy::none())
            .build()?;
        Ok(Self::Remote {
            client,
            url: format!("http://127.0.0.1:{port}/api"),
        })
    }

    async fn query(&self, name: &str, args: &Value) -> Result<Value> {
        let series = args["series"].as_str();
        let since = args["since"].as_u64().unwrap_or_default();
        let limit = args["limit"].as_u64().unwrap_or(120).clamp(1, 720);
        let history = name == "factory_history";
        match self {
            Self::Local(factory) => Ok(if history {
                factory.history(series, since, limit as usize).await
            } else {
                factory.overview().await
            }),
            Self::Remote { client, url } => {
                let mut request = client.get(format!(
                    "{url}/{}",
                    if history { "history" } else { "overview" }
                ));
                if history {
                    request = request.query(&[("since", since), ("limit", limit)]);
                    if let Some(series) = series {
                        request = request.query(&[("series", series)]);
                    }
                }
                Ok(request
                    .send()
                    .await
                    .context("Factory daemon is offline. Start mcbridge serve.")?
                    .error_for_status()?
                    .json()
                    .await?)
            }
        }
    }
}

#[derive(Default)]
struct Grant {
    session: Option<String>,
    sequence: u64,
}

struct Supervisor {
    bridge: Bridge,
    grant: Mutex<Grant>,
}

impl Supervisor {
    async fn call(&self, method: &str, mut args: Value) -> Result<Value, BridgeError> {
        let mut grant = self.grant.lock().await;
        if grant.session.is_none() {
            let opened = self.bridge.call("supervised.begin", json!({})).await?;
            grant.session = opened["session"]
                .as_str()
                .filter(|id| !id.is_empty())
                .map(str::to_owned);
            grant.sequence = 0;
        }
        grant.sequence += 1;
        args["session"] = json!(grant.session);
        args["seq"] = json!(grant.sequence);
        let result = self.bridge.call(method, args).await;
        if result
            .as_ref()
            .err()
            .is_some_and(|e| matches!(e.code.as_str(), "stale_session" | "no_session"))
        {
            grant.session = None;
        }
        result
    }

    async fn close(&self) {
        let session = self.grant.lock().await.session.take();
        if let Some(session) = session {
            let _ = self
                .bridge
                .call("supervised.end", json!({"session":session}))
                .await;
        }
    }
}

impl Drop for Supervisor {
    fn drop(&mut self) {
        if let Some(session) = self.grant.get_mut().session.take()
            && let Ok(handle) = tokio::runtime::Handle::try_current()
        {
            let bridge = self.bridge.clone();
            handle.spawn(async move {
                let _ = bridge
                    .call("supervised.end", json!({"session":session}))
                    .await;
            });
        }
    }
}

#[derive(Clone)]
pub struct Mcp {
    bridge: Bridge,
    catalogue: Arc<Catalogue>,
    factory: FactoryAccess,
    supervisor: Arc<Supervisor>,
    session: Arc<Session>,
    native_channel: Option<Arc<Channel>>,
}

struct Session {
    owner: u64,
    agent: agent::Session,
    extensions: Extensions,
    closed: CancellationToken,
}

impl Drop for Session {
    fn drop(&mut self) {
        self.cancel();
    }
}

impl Session {
    fn cancel(&self) {
        self.closed.cancel();
        self.extensions.cancel_script(self.owner);
        if let Some(rt) = &self.extensions.runtime
            && let Ok(handle) = tokio::runtime::Handle::try_current()
        {
            let jobs = rt.jobs.clone();
            let owner = self.owner;
            handle.spawn(async move {
                jobs.cancel(None, Some(owner)).await;
            });
        }
    }
}

impl Mcp {
    pub fn new(
        bridge: Bridge,
        catalogue: Arc<Catalogue>,
        extensions: Extensions,
        factory: FactoryAccess,
        stdio: bool,
    ) -> Self {
        let supervisor = Arc::new(Supervisor {
            bridge: bridge.clone(),
            grant: Mutex::default(),
        });
        static NEXT_OWNER: AtomicU64 = AtomicU64::new(1);
        let session = Arc::new(Session {
            owner: NEXT_OWNER.fetch_add(1, Ordering::Relaxed),
            agent: agent::Session::default(),
            extensions,
            closed: CancellationToken::new(),
        });
        let native_channel = (stdio && channel::enabled()).then(|| Arc::new(Channel::default()));
        Self {
            bridge,
            catalogue,
            factory,
            supervisor,
            session,
            native_channel,
        }
    }

    pub async fn close(self) {
        self.session.closed.cancel();
        self.session.extensions.cancel_script(self.session.owner);
        tokio::join!(self.supervisor.close(), async {
            if let Some(rt) = &self.session.extensions.runtime {
                rt.jobs.cancel(None, Some(self.session.owner)).await;
            }
        });
    }
}

fn factory_tool(name: &str) -> Tool {
    let (description, properties) = if name == "factory_history" {
        (
            "Read timestamped telemetry trends from the independent local factory monitor.",
            json!({"series":{"type":"string","maxLength":512},"since":{"type":"integer","minimum":0},
                "limit":{"type":"integer","minimum":1,"maximum":720}}),
        )
    } else {
        (
            "Read the cached factory overview, observed networks, boundary counters and alerts.",
            json!({}),
        )
    };
    serde_json::from_value(json!({"name":name,"description":description,
        "inputSchema":{"type":"object","properties":properties},
        "annotations":{"readOnlyHint":true,"destructiveHint":false,"idempotentHint":true,"openWorldHint":false}}))
        .expect("factory tool schema")
}

impl ServerHandler for Mcp {
    fn get_info(&self) -> ServerConfig {
        let mut info = ServerConfig::new(ServerCapabilities::builder().enable_tools().build());
        info.server_info = Implementation::new("mechagent-bridge", env!("CARGO_PKG_VERSION"));
        info.instructions = Some(self.catalogue.instructions.clone());
        info.protocol_version = ProtocolVersion::V_2025_11_25;
        if self.catalogue.dashboard_enabled {
            info.capabilities = ServerCapabilities::builder()
                .enable_tools()
                .enable_resources()
                .build();
        }
        if self.native_channel.is_some() {
            let mut caps = serde_json::to_value(&info.capabilities).expect("server capabilities");
            caps["experimental"] = json!({"claude/channel":{}});
            info.capabilities = serde_json::from_value(caps).expect("channel capability");
            if let Some(instructions) = &mut info.instructions {
                instructions.push_str(channel::INSTRUCTIONS);
            }
        }
        info
    }

    fn supported_protocol_versions(&self) -> std::borrow::Cow<'static, [ProtocolVersion]> {
        std::borrow::Cow::Borrowed(&[
            ProtocolVersion::V_2025_11_25,
            ProtocolVersion::V_2025_06_18,
            ProtocolVersion::V_2025_03_26,
            ProtocolVersion::V_2024_11_05,
        ])
    }

    async fn initialize(
        &self,
        request: InitializeRequestParams,
        ctx: RequestContext<RoleServer>,
    ) -> Result<InitializeResult, ErrorData> {
        let info = self.negotiate_initialize(&request)?;
        ctx.peer.set_peer_info(request);
        if let Some(lifetime) = ctx
            .extensions
            .get::<axum::http::request::Parts>()
            .and_then(|parts| parts.extensions.get::<crate::web::HttpSession>())
        {
            let lifetime = lifetime.0.clone();
            let session = Arc::downgrade(&self.session);
            let closed = self.session.closed.clone();
            tokio::spawn(async move {
                tokio::select! {
                    _ = closed.cancelled() => lifetime.cancel(),
                    _ = lifetime.cancelled() => {
                        if let Some(session) = session.upgrade() {
                            session.cancel();
                        }
                    }
                }
            });
        }
        Ok(info)
    }

    async fn on_initialized(&self, ctx: NotificationContext<RoleServer>) {
        if let Some(channel) = &self.native_channel {
            let job_events = self
                .session
                .extensions
                .runtime
                .as_ref()
                .map(|rt| rt.job_events.subscribe());
            channel.start(self.bridge.clone(), ctx.peer, job_events);
        }
    }

    async fn list_tools(
        &self,
        _request: Option<PaginatedRequestParams>,
        _ctx: RequestContext<RoleServer>,
    ) -> Result<ListToolsResult, ErrorData> {
        let mut tools = self.catalogue.order.clone();
        tools.extend(self.catalogue.local_tools.iter().cloned());
        Ok(ListToolsResult::with_all_items(tools))
    }

    async fn list_resources(
        &self,
        _request: Option<PaginatedRequestParams>,
        _ctx: RequestContext<RoleServer>,
    ) -> Result<ListResourcesResult, ErrorData> {
        if self.catalogue.dashboard_enabled {
            return Ok(ListResourcesResult::with_all_items(vec![
                self.catalogue.dashboard_resource.clone(),
            ]));
        }
        Ok(ListResourcesResult::default())
    }

    async fn read_resource(
        &self,
        request: ReadResourceRequestParams,
        _ctx: RequestContext<RoleServer>,
    ) -> Result<ReadResourceResponse, ErrorData> {
        if request.uri == dashboard::URI && self.catalogue.dashboard_enabled {
            return Ok(ReadResourceResult::new(vec![
                ResourceContents::text(dashboard::HTML, dashboard::URI)
                    .with_mime_type(dashboard::MIME),
            ])
            .into());
        }
        Err(ErrorData::invalid_params("Unknown resource", None))
    }

    async fn call_tool(
        &self,
        mut request: CallToolRequestParams,
        ctx: RequestContext<RoleServer>,
    ) -> Result<CallToolResponse, ErrorData> {
        let name = request.name.as_ref();
        if self.session.closed.is_cancelled() {
            return Ok(tool_error("Session closed").into());
        }
        let mut args = Value::Object(request.arguments.take().unwrap_or_default());
        let response = if let Some(tool) = self.catalogue.entries.get(name) {
            if let Err(err) = tool.validator.validate(&args) {
                return Ok(tool_error(format!("Input validation error: {err}")).into());
            }
            strip_extra(&tool.schema, &mut args);
            let def = &tool.definition;
            let world_transition = matches!(
                def.method.as_str(),
                "session.join" | "supervised.enterWorld" | "supervised.leaveWorld"
            );
            let _world_guard =
                if world_transition && let Some(rt) = &self.session.extensions.runtime {
                    let guard = match rt.jobs.hold(&def.method, self.session.owner) {
                        Ok(guard) => guard,
                        Err(err) => return Ok(tool_error(err.to_string()).into()),
                    };
                    rt.reset_world();
                    Some(guard)
                } else {
                    None
                };
            let reply = if def.supervised {
                self.supervisor.call(&def.method, args).await
            } else {
                self.bridge.call(&def.method, args).await
            };
            if def.method == "screen.get"
                && reply.as_ref().is_ok_and(|v| v["inWorld"] == json!(false))
                && let Some(rt) = &self.session.extensions.runtime
            {
                rt.reset_world();
            }
            match reply {
                Ok(reply) if def.kind.as_deref() == Some("image") => {
                    crate::screenshots::result(reply)
                        .unwrap_or_else(|err| tool_error(format!("Error: {err}")))
                }
                Ok(reply) if def.untrusted => {
                    json_result(mark_untrusted(reply, &self.catalogue.untrusted_notice))
                }
                Ok(reply) => json_result(reply),
                Err(err) => tool_error(err.to_string()),
            }
        } else if let Some(validator) = self.catalogue.factory_validators.get(name) {
            if !validator.is_valid(&args) {
                return Ok(tool_error("Input validation error: invalid factory query").into());
            }
            self.factory
                .query(name, &args)
                .await
                .map(json_result)
                .unwrap_or_else(|err| tool_error(err.to_string()))
        } else if let Some((kind, validator, schema)) = self.catalogue.local_entries.get(name) {
            if let Err(err) = validator.validate(&args) {
                return Ok(tool_error(format!("Input validation error: {err}")).into());
            }
            strip_extra(schema, &mut args);
            let extensions = &self.session.extensions;
            let owner = self.session.owner;
            match *kind {
                LocalTool::Agent => agent::run(
                    extensions.runtime.as_ref().unwrap(),
                    &self.session.agent,
                    owner,
                    &self.session.closed,
                    name,
                    &args,
                )
                .await
                .map(text_result)
                .unwrap_or_else(local_error),
                LocalTool::Script => {
                    let host = extensions.scripts.as_ref().unwrap();
                    tokio::select! {
                        biased;
                        _ = self.session.closed.cancelled() => tool_error("Session closed"),
                        _ = ctx.ct.cancelled() => tool_error("Request cancelled"),
                        result = host.tool(owner, name, &args) => match result {
                            Ok((text, true)) => tool_error(text),
                            Ok((text, false)) => text_result(text),
                            Err(err) => local_error(err),
                        }
                    }
                }
                LocalTool::Dashboard => {
                    let runtime = extensions.runtime.as_ref().unwrap();
                    if name == "dashboard_stop" {
                        text_result(dashboard::stop(runtime).await)
                    } else {
                        match dashboard::snapshot(runtime).await {
                            Ok((text, snapshot)) => {
                                let mut result = text_result(text);
                                result.structured_content = Some(snapshot);
                                result
                            }
                            Err(err) => {
                                let detail = err
                                    .downcast_ref::<BridgeError>()
                                    .map(|e| e.message.clone())
                                    .unwrap_or_else(|| err.to_string());
                                tool_error(format!("Dashboard: {detail}"))
                            }
                        }
                    }
                }
                LocalTool::Aero => mcbridge::aero::tools::dispatch(name, &args)
                    .and_then(|v| Ok(serde_json::to_string_pretty(&v)?))
                    .map(text_result)
                    .unwrap_or_else(local_error),
            }
        } else {
            tool_error(format!("Tool {name} not found"))
        };
        Ok(response.into())
    }
}

fn text_result(text: String) -> CallToolResult {
    let mut result = CallToolResult::success(vec![ContentBlock::text(text)]);
    result.is_error = None;
    result
}

fn local_error(error: anyhow::Error) -> CallToolResult {
    if let Some(error) = error.downcast_ref::<BridgeError>() {
        tool_error(error.to_string())
    } else {
        tool_error(format!("Error: {error}"))
    }
}

fn strip_extra(schema: &Value, value: &mut Value) {
    if let Some(options) = schema["anyOf"].as_array()
        && let Some(matched) = options
            .iter()
            .find(|option| jsonschema::is_valid(option, value))
    {
        strip_extra(matched, value);
    }
    if let Some(values) = value.as_array_mut()
        && schema["items"].is_object()
    {
        for value in values {
            strip_extra(&schema["items"], value);
        }
    }
    if let Some(object) = value.as_object_mut() {
        if let Some(properties) = schema["properties"].as_object() {
            object.retain(|key, value| match properties.get(key) {
                Some(schema) => {
                    strip_extra(schema, value);
                    if schema["type"] == "integer"
                        && let Some(number) = value.as_f64()
                        && value.as_i64().is_none()
                        && number >= i64::MIN as f64
                        && number < i64::MAX as f64
                    {
                        *value = json!(number as i64);
                    }
                    true
                }
                None => schema["additionalProperties"] == true,
            });
            for (key, schema) in properties {
                if !object.contains_key(key)
                    && let Some(default) = schema.get("default")
                {
                    object.insert(key.clone(), default.clone());
                }
            }
        } else if schema["additionalProperties"].is_object() {
            for value in object.values_mut() {
                strip_extra(&schema["additionalProperties"], value);
            }
        }
    }
}

fn tool_error(text: impl Into<String>) -> CallToolResult {
    CallToolResult::error(vec![ContentBlock::text(text)])
}

fn json_result(value: Value) -> CallToolResult {
    let text = match &value {
        Value::Null => "ok".into(),
        Value::String(value) => value.clone(),
        _ => serde_json::to_string_pretty(&value).unwrap_or_default(),
    };
    let mut result = CallToolResult::success(vec![ContentBlock::text(text)]);
    result.is_error = None;
    if value.is_object() || value.is_array() {
        result.structured_content = Some(value);
    }
    result
}

fn mark_untrusted(mut value: Value, notice: &str) -> Value {
    for key in ["messages", "events"] {
        if let Some(events) = value.get_mut(key).and_then(Value::as_array_mut) {
            for event in events {
                let source = match event["type"].as_str() {
                    Some("system_message") => "server".into(),
                    Some("chat") => event["data"]["sender"]
                        .as_str()
                        .or_else(|| event["data"]["player"].as_str())
                        .map(|name| format!("player:{name}"))
                        .unwrap_or_else(|| "unknown".into()),
                    _ => continue,
                };
                if let Some(data) = event["data"].as_object_mut() {
                    data.insert("source".into(), json!(source));
                }
            }
        }
    }
    json!({"untrusted":true,"notice":notice,"data":value})
}
