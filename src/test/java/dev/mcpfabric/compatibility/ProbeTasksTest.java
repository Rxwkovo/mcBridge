package dev.mcpfabric.compatibility;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProbeTasksTest {
    static class Task implements AutoCloseable { int closes; public void close() { closes++; } }
    @Test void isolatesOwnersRevokesAndExpires() {
        var tasks=new ProbeTasks<Task>(3, 1, 100, 8); var t=new Task();
        String id=tasks.create("a",t,4,10,()->true).orElseThrow();
        assertTrue(tasks.get("b",id,11,()->true).isEmpty()); assertEquals(0,t.closes);
        assertTrue(tasks.create("a",new Task(),1,11,()->true).isEmpty());
        assertTrue(tasks.get("a",id,12,()->false).isEmpty()); assertEquals(1,t.closes); assertEquals(0,tasks.bytes());
        var expiring=new Task(); tasks.create("b",expiring,4,20,()->true).orElseThrow();
        tasks.expire(120); assertEquals(1,expiring.closes); assertEquals(0,tasks.size());
    }
    @Test void enforcesLimitsAndClosesAll() {
        var tasks=new ProbeTasks<Task>(2,2,100,3); var a=new Task(); var b=new Task();
        tasks.create("a",a,2,1,()->true).orElseThrow();
        assertTrue(tasks.create("b",b,2,1,()->true).isEmpty());
        tasks.create("b",b,1,1,()->true).orElseThrow();
        assertTrue(tasks.create("c",new Task(),0,1,()->true).isEmpty());
        tasks.closeOwner("a"); assertEquals(1,a.closes); tasks.close(); assertEquals(1,b.closes); assertEquals(0,tasks.bytes());
    }
    @Test void repeatedCreateExpireDoesNotRetainTasks() {
        var tasks=new ProbeTasks<Task>(64,4,10,1_000_000);int closed=0;
        for(int batch=0;batch<1000;batch++){
            Task[] made=new Task[4];long time=batch*20L;
            for(int i=0;i<made.length;i++){made[i]=new Task();assertTrue(tasks.create("owner",made[i],1024,time,()->true).isPresent());}
            tasks.expire(time+10);for(Task t:made)closed+=t.closes;
            assertEquals(0,tasks.size());assertEquals(0,tasks.bytes());
        }
        assertEquals(4000,closed);
    }
    @Test void closesOnlyMatchedResources() {
        var tasks=new ProbeTasks<Task>(3,3,100,100);var a=new Task();var b=new Task();
        tasks.create("a",a,10,0,()->true).orElseThrow();tasks.create("a",b,10,0,()->true).orElseThrow();
        tasks.closeWhere(task->task==a);assertEquals(1,a.closes);assertEquals(0,b.closes);assertEquals(10,tasks.bytes());
        tasks.close();assertEquals(1,b.closes);
    }
    @Test void oneCleanupFailureDoesNotPreventOtherCleanup() {
        var tasks=new ProbeTasks<AutoCloseable>(2,2,100,10);int[] closed={0};
        tasks.create("a",()->{throw new IllegalStateException();},1,0,()->true).orElseThrow();
        tasks.create("a",()->closed[0]++,1,0,()->true).orElseThrow();
        tasks.close();assertEquals(1,closed[0]);assertEquals(0,tasks.bytes());assertEquals(0,tasks.size());
    }
}
