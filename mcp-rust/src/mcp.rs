use std::{
    collections::{BTreeMap, BTreeSet},
    sync::Arc,
    time::Duration,
};

use anyhow::{Context, Result, bail};
use rmcp::{
    ErrorData, RoleServer, ServerHandler,
    model::{
        CallToolRequestParams, CallToolResponse, CallToolResult, ContentBlock, Implementation,
        ListResourcesResult, ListToolsResult, PaginatedRequestParams, ProtocolVersion,
        ReadResourceRequestParams, ReadResourceResponse, ServerCapabilities, ServerConfig, Tool,
    },
    service::{NotificationContext, RequestContext},
};
use serde::Deserialize;
use serde_json::{Value, json};
use tokio::sync::{Mutex, Semaphore};

use crate::{
    bridge::{Bridge, BridgeError},
    channel::{self, Channel},
    legacy::Legacy,
    monitor::Factory,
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
    experiments: BTreeMap<String, Vec<usize>>,
    variants: Vec<Definition>,
    legacy_tools: Vec<String>,
}

struct Checked {
    definition: Definition,
    validator: jsonschema::Validator,
    schema: Value,
}

pub struct Catalogue {
    entries: BTreeMap<String, Checked>,
    order: Vec<Tool>,
    instructions: String,
    untrusted_notice: String,
    world: bool,
    legacy_tools: Vec<String>,
    legacy_http_session: Arc<Semaphore>,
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
        let mut definitions = export.tools;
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
        let mut entries = BTreeMap::new();
        let mut order = Vec::new();
        for definition in definitions {
            let read_only_hint = definition
                .tool
                .annotations
                .as_ref()
                .and_then(|a| a.read_only_hint);
            if !enabled.contains(&definition.group) || (readonly && read_only_hint != Some(true)) {
                continue;
            }
            let schema = Value::Object((*definition.tool.input_schema).clone());
            let validator = jsonschema::validator_for(&schema).map_err(|err| {
                anyhow::anyhow!("Invalid schema for {}: {err}", definition.tool.name)
            })?;
            order.push(definition.tool.clone());
            entries.insert(
                definition.tool.name.to_string(),
                Checked {
                    definition,
                    validator,
                    schema,
                },
            );
        }
        Ok(Self {
            entries,
            order,
            instructions: export.instructions,
            untrusted_notice: export.untrusted_notice,
            world: enabled.contains("world"),
            legacy_tools: export.legacy_tools,
            legacy_http_session: Arc::new(Semaphore::new(1)),
        })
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
    legacy: Option<Legacy>,
    native_channel: Option<Arc<Channel>>,
}

impl Mcp {
    pub fn new(
        bridge: Bridge,
        catalogue: Arc<Catalogue>,
        factory: FactoryAccess,
        stdio: bool,
    ) -> Self {
        let supervisor = Arc::new(Supervisor {
            bridge: bridge.clone(),
            grant: Mutex::default(),
        });
        let legacy = Legacy::from_env(
            stdio,
            (!stdio).then(|| catalogue.legacy_http_session.clone()),
        );
        let native_channel =
            (stdio && channel::enabled() && legacy.is_none()).then(|| Arc::new(Channel::default()));
        Self {
            bridge,
            catalogue,
            factory,
            supervisor,
            legacy,
            native_channel,
        }
    }

    pub async fn close(self) {
        self.supervisor.close().await;
        if let Some(legacy) = self.legacy {
            legacy.close().await;
        }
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
        if self.legacy.is_some() {
            info.capabilities = ServerCapabilities::builder()
                .enable_tools()
                .enable_resources()
                .build();
        }
        if self.native_channel.is_some() || self.legacy.as_ref().is_some_and(Legacy::channel) {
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

    async fn on_initialized(&self, ctx: NotificationContext<RoleServer>) {
        if let Some(channel) = &self.native_channel {
            channel.start(self.bridge.clone(), ctx.peer);
            return;
        }
        if let Some(legacy) = &self.legacy
            && legacy.channel()
            && let Err(error) = legacy.connect(ctx.peer, &self.catalogue.legacy_tools).await
        {
            eprintln!("[mcbridge] legacy channel startup: {error}");
        }
    }

    async fn list_tools(
        &self,
        _request: Option<PaginatedRequestParams>,
        ctx: RequestContext<RoleServer>,
    ) -> Result<ListToolsResult, ErrorData> {
        let mut tools = self.catalogue.order.clone();
        if self.catalogue.world {
            tools.extend(["factory_overview", "factory_history"].map(factory_tool));
        }
        if let Some(legacy) = &self.legacy {
            match legacy.connect(ctx.peer, &self.catalogue.legacy_tools).await {
                Ok(client) => tools.extend(client.tools.iter().cloned()),
                Err(error) => eprintln!("[mcbridge] legacy tools unavailable: {error}"),
            }
        }
        Ok(ListToolsResult::with_all_items(tools))
    }

    async fn list_resources(
        &self,
        request: Option<PaginatedRequestParams>,
        ctx: RequestContext<RoleServer>,
    ) -> Result<ListResourcesResult, ErrorData> {
        if let Some(legacy) = &self.legacy {
            let client = legacy
                .connect(ctx.peer, &self.catalogue.legacy_tools)
                .await
                .map_err(legacy_error)?;
            if client
                .tools
                .iter()
                .any(|tool| tool.name == "open_dashboard")
            {
                return client
                    .connection
                    .list_resources(request)
                    .await
                    .map_err(legacy_error);
            }
        }
        Ok(ListResourcesResult::default())
    }

    async fn read_resource(
        &self,
        request: ReadResourceRequestParams,
        ctx: RequestContext<RoleServer>,
    ) -> Result<ReadResourceResponse, ErrorData> {
        if request.uri == "ui://mcpfabric/dashboard.html"
            && let Some(legacy) = &self.legacy
        {
            let client = legacy
                .connect(ctx.peer, &self.catalogue.legacy_tools)
                .await
                .map_err(legacy_error)?;
            if client
                .tools
                .iter()
                .any(|tool| tool.name == "open_dashboard")
            {
                return client
                    .connection
                    .read_resource(request)
                    .await
                    .map(Into::into)
                    .map_err(legacy_error);
            }
        }
        Err(ErrorData::invalid_params("Unknown resource", None))
    }

    async fn call_tool(
        &self,
        mut request: CallToolRequestParams,
        ctx: RequestContext<RoleServer>,
    ) -> Result<CallToolResponse, ErrorData> {
        let name = request.name.as_ref();
        let mut args = Value::Object(request.arguments.take().unwrap_or_default());
        let response = if let Some(tool) = self.catalogue.entries.get(name) {
            if let Err(err) = tool.validator.validate(&args) {
                return Ok(tool_error(format!("Input validation error: {err}")).into());
            }
            strip_extra(&tool.schema, &mut args);
            let def = &tool.definition;
            let reply = if def.supervised {
                self.supervisor.call(&def.method, args).await
            } else {
                self.bridge.call(&def.method, args).await
            };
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
        } else if self.catalogue.world && matches!(name, "factory_overview" | "factory_history") {
            let schema = Value::Object((*factory_tool(name).input_schema).clone());
            if !jsonschema::is_valid(&schema, &args) {
                return Ok(tool_error("Input validation error: invalid factory query").into());
            }
            self.factory
                .query(name, &args)
                .await
                .map(json_result)
                .unwrap_or_else(|err| tool_error(err.to_string()))
        } else if self.catalogue.legacy_tools.iter().any(|tool| tool == name)
            && let Some(legacy) = &self.legacy
        {
            let client = legacy
                .connect(ctx.peer, &self.catalogue.legacy_tools)
                .await
                .map_err(legacy_error)?;
            if !client.tools.iter().any(|tool| tool.name == name) {
                return Ok(tool_error(format!("Tool {name} not found")).into());
            }
            request.arguments = args.as_object().cloned();
            return client
                .connection
                .call_tool_once(request)
                .await
                .map_err(legacy_error);
        } else {
            tool_error(format!("Tool {name} not found"))
        };
        Ok(response.into())
    }
}

fn legacy_error(error: impl std::fmt::Display) -> ErrorData {
    ErrorData::internal_error(format!("TypeScript compatibility: {error}"), None)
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
