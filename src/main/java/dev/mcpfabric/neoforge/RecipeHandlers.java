package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import com.google.gson.*;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.ServerHolder;
import dev.mcpfabric.bridge.*;
import dev.mcpfabric.handlers.support.Gates;
import net.minecraft.resources.ResourceLocation;
import java.util.function.Supplier;
import dev.mcpfabric.recipes.MaterialPlanner;
import java.util.Map;
import java.util.TreeMap;
*///?}

/** Experimental read-only recipe RPC. Graph work uses copied metadata outside the server thread. */
//? if <1.21.2 {
/*final class RecipeHandlers {
	private static final Gson JSON = new Gson();
	interface Action<T> { T run(RuntimeRecipeIndex index) throws RpcException; }
	static <T> T onServer(RpcContext ctx,Supplier<RuntimeRecipeIndex> service,Action<T> action) throws RpcException {
		var server=ServerHolder.get();if(server==null)throw RpcException.noServer();
		return MainThread.call(server,5000,()->{
			Gates.registryRead();
			if(ctx.credentialId()==null || !McpFabric.readCredentialIsActive(ctx.credentialId()))throw new RpcException("forbidden","Recipe read authorization required.");
			var index=service.get();if(index==null)throw RpcException.unavailable("Recipe index unavailable.");
			index.refreshManager();
			return action.run(index);
		});
	}
	static long epoch(RpcContext ctx) throws RpcException {
		try{return Long.parseLong(ctx.getString("epoch"));}catch(NumberFormatException error){throw RpcException.badRequest("Invalid epoch.");}
	}
	private static JsonObject envelope(RuntimeRecipeIndex index) {
		var o=new JsonObject();o.addProperty("schema_version",1);o.addProperty("epoch",Long.toString(index.epoch()));
		o.addProperty("index_status",index.state());o.addProperty("decoded",index.decoded());o.addProperty("failures",index.failures());
		o.addProperty("active_recipe_count",index.totalRecipes());
		o.addProperty("source","active_server_recipe_manager");return o;
	}
	static void register(RpcRouter router,Supplier<RuntimeRecipeIndex> service) {
		router.register("experimental.recipeCapabilities",ctx->onServer(ctx,service,index->{
			var o=envelope(index);o.addProperty("experimental",true);o.addProperty("minecraft_version","1.21.1");
			o.add("decoder_contracts",JSON.toJsonTree(RuntimeRecipeDecoder.capabilities()));
			o.add("coverage",JSON.toJsonTree(index.coverage()));o.add("metrics",JSON.toJsonTree(index.metrics()));
			o.addProperty("create_contract","6.0.10");o.addProperty("unsupported_policy","unknown_contracts_are_not_executed");
			o.addProperty("read_budget","8 recipes/tick; cooperative 2ms; cannot preempt synchronous getters");return o;
		}));
		router.register("experimental.recipeInspect",ctx->onServer(ctx,service,index->{
			if(index.epoch()!=epoch(ctx))throw new RpcException("stale_epoch","Recipes changed; obtain a new epoch.");
			String id=ctx.getString("recipeId");if(id.length()>256 || ResourceLocation.tryParse(id)==null)throw RpcException.badRequest("Invalid recipe ID.");
			var o=envelope(index);o.add("recipe",JSON.toJsonTree(index.inspect(ResourceLocation.parse(id))));return o;
		}));
		router.register("experimental.recipeFind",ctx->{
			String target=resource(ctx);int offset=ctx.optInt("offset",0),limit=ctx.optInt("limit",20);
			if(offset<0||offset>32768||limit<1||limit>50)throw RpcException.badRequest("Invalid recipe page.");
			long e=epoch(ctx);
			var graph=onServer(ctx,service,index->{var g=index.current(e);if(g==null)throw new RpcException(index.epoch()!=e?"stale_epoch":"index_not_ready","Obtain a current ready epoch.");return g;});
			var recipes=graph.find(target);var o=new JsonObject();o.addProperty("epoch",Long.toString(e));o.addProperty("total",recipes.size());
			o.add("recipes",JSON.toJsonTree(recipes.stream().skip(offset).limit(limit).toList()));
			if(offset+limit<recipes.size())o.addProperty("nextOffset",offset+limit);
			o.add("index",onServer(ctx,service,index->{if(index.current(e)!=graph)throw new RpcException("stale_epoch","Recipes changed during query.");return envelope(index);}));return o;
		});
		router.register("experimental.recipeGraph",ctx->{
			String mode=ctx.optString("mode","inline");
			if(mode.equals("page")||mode.equals("cancel"))return onServer(ctx,service,index->{
				long e=epoch(ctx);if(e!=index.epoch())throw new RpcException("stale_epoch","Recipes changed.");
				String job=ctx.getString("job");if(job.length()>128)throw RpcException.badRequest("Invalid graph job.");
				if(mode.equals("cancel")){var response=new JsonObject();response.addProperty("cancelled",index.jobs().cancel(ctx.credentialId(),job));return response;}
			try {var page=index.jobs().page(ctx.credentialId(),job,e,ctx.optInt("offset",0),ctx.optInt("limit",20),System.nanoTime(),()->McpFabric.readCredentialIsActive(ctx.credentialId()));page.add("index",envelope(index));return page;}
				catch(IllegalArgumentException error){throw RpcException.badRequest("Invalid graph page.");}
			});
			if(!mode.equals("inline")&&!mode.equals("start"))throw RpcException.badRequest("Invalid graph mode.");
			String target=resource(ctx);int depth=ctx.optInt("depth",4),limit=ctx.optInt("maxRoutes",64);
			if(depth<0||depth>12||limit<1||limit>128)throw RpcException.badRequest("Invalid graph budget.");
			boolean extended=mode.equals("start")&&Boolean.getBoolean("mechagent.experimentalProductionFeasibility");
			int captureLimit=ctx.optInt("captureRoutes",limit), producerOffset=ctx.optInt("producerOffset",0);
			if((!extended&&(ctx.has("captureRoutes")||producerOffset!=0))||captureLimit<1||captureLimit>2048||producerOffset<0)
				throw RpcException.badRequest("Extended graph capture requires v1.1-C and start mode.");
			long amount=ctx.optLong("amount",1);if(amount<1||amount>1_000_000_000L)throw RpcException.badRequest("Invalid target amount.");
			var routeChoices=selections(ctx,"routes",256);var ingredientChoices=selections(ctx,"alternatives",1024);
			if(mode.equals("start"))return onServer(ctx,service,index->{
				long e=epoch(ctx);var snapshot=index.current(e);if(snapshot==null)throw new RpcException(index.epoch()!=e?"stale_epoch":"index_not_ready","Obtain a current ready epoch.");
				if(producerOffset>snapshot.find(target).size())throw RpcException.badRequest("Invalid root producer offset.");
				String job=index.jobs().start(ctx.credentialId(),e,snapshot,target,depth,captureLimit,producerOffset,amount,routeChoices,ingredientChoices,System.nanoTime(),
					()->McpFabric.config().enableRegistryRead&&McpFabric.readCredentialIsActive(ctx.credentialId()));
				if(job==null)throw new RpcException("quota_exceeded","Graph task budget exhausted.");
				var response=new JsonObject();response.addProperty("job",job);response.addProperty("epoch",Long.toString(e));response.addProperty("status","accepted");return response;
			});
			long e=epoch(ctx);var graph=onServer(ctx,service,index->{var g=index.current(e);if(g==null)throw new RpcException(index.epoch()!=e?"stale_epoch":"index_not_ready","Obtain a current ready epoch.");return g;});
			var result=graph.query(target,depth,limit,()->Thread.currentThread().isInterrupted());
			var materials=MaterialPlanner.plan(graph,target,amount,routeChoices,ingredientChoices);
			var o=new JsonObject();o.addProperty("epoch",Long.toString(e));var body=JSON.toJsonTree(result).getAsJsonObject();body.addProperty("epoch",Long.toString(e));o.add("graph",body);o.add("materials",JSON.toJsonTree(materials));o.add("probability_analysis",JSON.toJsonTree(graph.find(target).stream().limit(32).map(r->dev.mcpfabric.recipes.ProbabilityAnalysis.analyze(r,target,amount)).toList()));
			o.add("index",onServer(ctx,service,index->{if(index.current(e)!=graph)throw new RpcException("stale_epoch","Recipes changed during query.");return envelope(index);}));return o;
		});
	}
	static Map<String,String> selections(RpcContext ctx,String key,int limit) throws RpcException {
		if(!ctx.has(key))return Map.of();var object=ctx.getObject(key);if(object.size()>limit)throw RpcException.badRequest("Too many selections.");
		var result=new TreeMap<String,String>();for(var entry:object.entrySet()) {
			if(entry.getKey().length()>512||!entry.getValue().isJsonPrimitive()||!entry.getValue().getAsJsonPrimitive().isString()||entry.getValue().getAsString().length()>512)throw RpcException.badRequest("Invalid selection.");
			result.put(entry.getKey(),entry.getValue().getAsString());
		}return Map.copyOf(result);
	}
	static String resource(RpcContext ctx) throws RpcException {
		String target=ctx.getString("target");int split=target.indexOf(':');
		if(target.length()>270||split<0||!(target.startsWith("item:")||target.startsWith("fluid:"))||ResourceLocation.tryParse(target.substring(split+1))==null)
			throw RpcException.badRequest("Use item:namespace:id or fluid:namespace:id.");
		return target;
	}
}
*///?}
