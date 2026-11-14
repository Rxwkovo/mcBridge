package dev.mcpfabric.compatibility;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CallerSessionsTest {
    @Test void sessionsAreDistinctEvenWithSharedCredential() {
        var s=new CallerSessions(2,100); String a=s.issue("read",0).orElseThrow(),b=s.issue("read",0).orElseThrow();
        assertNotEquals(a,b); assertNotEquals(s.owner(a,"read",1),s.owner(b,"read",1));
        assertTrue(s.owner(a,"full",1).isEmpty()); assertTrue(s.issue("read",1).isEmpty());
        assertTrue(s.close(a,"full",1).isEmpty()); assertTrue(s.close(a,"read",1).isPresent());
        assertTrue(s.owner(a,"read",2).isEmpty()); s.expire(100); assertEquals(0,s.size());
    }
    @Test void expiryClosesOwnedTasks() {
        var tasks=new ProbeTasks<ProbeTasksTest.Task>(3,3,1000,100);
        var sessions=new CallerSessions(2,10,tasks::closeOwner);
        String secret=sessions.issue("read",0).orElseThrow(); String owner=sessions.owner(secret,"read",1).orElseThrow();
        var task=new ProbeTasksTest.Task(); tasks.create(owner,task,1,1,()->true).orElseThrow();
        sessions.expire(10); assertEquals(1,task.closes); assertEquals(0,tasks.size());
    }
    @Test void credentialRevocationCleansOnlyAffectedOwner() {
        var tasks=new ProbeTasks<ProbeTasksTest.Task>(3,3,1000,100);
        var sessions=new CallerSessions(2,100,tasks::closeOwner);
        String a=sessions.issue("read-old",0).orElseThrow(), b=sessions.issue("full",0).orElseThrow();
        var one=new ProbeTasksTest.Task(); var two=new ProbeTasksTest.Task();
        tasks.create(sessions.owner(a,"read-old",1).orElseThrow(),one,1,1,()->true).orElseThrow();
        tasks.create(sessions.owner(b,"full",1).orElseThrow(),two,1,1,()->true).orElseThrow();
        sessions.revokeInvalid(id -> id.equals("full"));
        assertEquals(1,one.closes); assertEquals(0,two.closes); assertEquals(1,tasks.size());
    }
    @Test void limitsSessionsPerCredential() {
        var sessions=new CallerSessions(8,2,100,ignored->{});
        assertTrue(sessions.issue("a",0).isPresent());assertTrue(sessions.issue("a",0).isPresent());
        assertTrue(sessions.issue("a",0).isEmpty());assertTrue(sessions.issue("b",0).isPresent());
    }
}
