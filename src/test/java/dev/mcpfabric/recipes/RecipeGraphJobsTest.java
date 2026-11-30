package dev.mcpfabric.recipes;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class RecipeGraphJobsTest {
	private ProductionGraph graph(){return new ProductionGraph(7,List.of(new ProcessRecipe("test:recipe","test:type","test:serializer","test","partial",List.of(new ProcessRecipe.Input(List.of("item:raw"),1,"ingredient")),List.of(new ProcessRecipe.Output("item:target",1,1.0)),List.of("runtime_conditions"))));}
	@Test void handlesAreOwnedPagedAndInvalidated() throws Exception {
		try(var jobs=new RecipeGraphJobs()) {
			long now=System.nanoTime();String id=jobs.start("alice",7,graph(),"item:target",4,64,1,Map.of(),Map.of(),now,()->true);assertNotNull(id);
			assertEquals("unavailable_or_expired",jobs.page("bob",id,7,0,1,now,()->true).get("status").getAsString());
			com.google.gson.JsonObject page=null;
			for(int i=0;i<2000;i++){page=jobs.page("alice",id,7,0,1,System.nanoTime(),()->true);if(!page.get("status").getAsString().equals("pending"))break;Thread.sleep(1);}
			assertEquals("complete",page.get("status").getAsString());assertEquals(1,page.getAsJsonArray("routes").size());
			assertEquals(page,jobs.page("alice",id,7,0,1,System.nanoTime(),()->true));
			assertEquals("stale_epoch",jobs.page("alice",id,8,0,1,System.nanoTime(),()->true).get("status").getAsString());
			assertFalse(jobs.cancel("alice",id));
		}
	}
	@Test void quotaRevocationCancellationAndExpiryReleaseReservations() {
		try(var jobs=new RecipeGraphJobs()) {
			long now=System.nanoTime();String a=jobs.start("alice",7,graph(),"item:target",4,64,1,Map.of(),Map.of(),now,()->true);
			String b=jobs.start("alice",7,graph(),"item:target",4,64,1,Map.of(),Map.of(),now,()->true);
			assertNotNull(a);assertNotNull(b);assertNull(jobs.start("alice",7,graph(),"item:target",4,64,1,Map.of(),Map.of(),now,()->true));
			assertEquals("unavailable_or_expired",jobs.page("alice",a,7,0,1,now,()->false).get("status").getAsString());
			assertTrue(jobs.cancel("alice",b));
			String c=jobs.start("alice",7,graph(),"item:target",4,64,1,Map.of(),Map.of(),now,()->true);assertNotNull(c);
			assertEquals("unavailable_or_expired",jobs.page("alice",c,7,0,1,now+61_000_000_000L,()->true).get("status").getAsString());
		}
	}
}
