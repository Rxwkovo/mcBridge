package dev.mcpfabric.neoforge;

//? if <1.21.2 {
/*import com.google.gson.JsonObject;
import dev.mcpfabric.McpFabric;
import dev.mcpfabric.ServerHolder;
import dev.mcpfabric.bridge.MainThread;
import dev.mcpfabric.bridge.RpcContext;
import dev.mcpfabric.bridge.RpcException;
import dev.mcpfabric.bridge.RpcRouter;
import dev.mcpfabric.handlers.support.Levels;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
*///?}

/** Explicitly opt-in experimental RPC, not exposed as an MCP tool. */
//? if <1.21.2 {
/*final class ProbeHandlers {
    private ProbeHandlers() {}
    private interface Action { JsonObject run(MinecraftServer server,ProbeService service) throws RpcException; }
    private static JsonObject run(RpcContext ctx,Supplier<ProbeService> service,Action action) throws RpcException {
        if(ctx.credentialId()==null)throw new RpcException("forbidden","Authenticated token required.");
        MinecraftServer server=ServerHolder.get(); if(server==null)throw RpcException.noServer();
        return MainThread.call(server,5000,()->{
            if(!McpFabric.readCredentialIsActive(ctx.credentialId()))throw new RpcException("forbidden","Read authorization revoked.");
            ProbeService s=service.get(); if(s==null)throw RpcException.unavailable("Probe service unavailable.");
            return action.run(server,s);
        });
    }
    private static JsonObject id(String name,String value){JsonObject o=new JsonObject();o.addProperty(name,value);return o;}
    private static JsonObject started(String name,ProbeService.StartResult result) throws RpcException {
        if(result.id()==null)throw new RpcException(result.failure(),"Experimental probe start rejected: "+result.failure()+".");return id(name,result.id());
    }
    static void register(RpcRouter router,Supplier<ProbeService> service) {
        router.register("experimental.probeOpen",ctx -> run(ctx,service,(server,s)->
                started("session",s.open(ctx.credentialId(),true,System.nanoTime()))));
        router.register("experimental.probeCreate",ctx -> run(ctx,service,(server,s)->{
            var world=Levels.resolve(server,ctx.optString("dimension",null));
            var pos=BlockPos.containing(ctx.getDouble("x"),ctx.getDouble("y"),ctx.getDouble("z"));
            var result=s.create(ctx.getString("session"),ctx.credentialId(),world,pos,System.nanoTime(),()->McpFabric.readCredentialIsActive(ctx.credentialId()));
            return started("job",result);
        }));
        router.register("experimental.probeNext",ctx -> run(ctx,service,(server,s)->
                s.step(ctx.getString("session"),ctx.credentialId(),ctx.getString("job"),ctx.getInt("sequence"),System.nanoTime(),()->McpFabric.readCredentialIsActive(ctx.credentialId()))));
        router.register("experimental.probeSnapshot",ctx -> run(ctx,service,(server,s)->
                s.snapshot(ctx.getString("session"),ctx.credentialId(),ctx.getString("snapshot"),System.nanoTime(),()->McpFabric.readCredentialIsActive(ctx.credentialId()))));
        router.register("experimental.probeCancel",ctx -> run(ctx,service,(server,s)->{
            JsonObject o=new JsonObject();o.addProperty("cancelled",s.cancel(ctx.getString("session"),ctx.credentialId(),ctx.getString("job"),System.nanoTime(),()->McpFabric.readCredentialIsActive(ctx.credentialId())));return o;
        }));
        router.register("experimental.probeClose",ctx -> run(ctx,service,(server,s)->{
            JsonObject o=new JsonObject();o.addProperty("closed",s.closeSession(ctx.getString("session"),ctx.credentialId(),System.nanoTime()));return o;
        }));
        router.register("experimental.probeLeaseCheck",ctx -> run(ctx,service,(server,s)->{
            JsonObject o=new JsonObject();o.addProperty("valid",s.validSession(ctx.getString("session"),ctx.credentialId(),System.nanoTime()));return o;
        }));
    }
}
*///?}
