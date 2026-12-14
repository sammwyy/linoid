package dev.linoid.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ServiceUnitTest {
    @Test public void acceptsOnlyUserServicesAndPreservesDescriptions() {
        var list = ServiceUnit.list("  work@one.service loaded active running Queue = One\n"
                + "unexpected output\n../work.service loaded active running\n"
                + "--system.service loaded inactive dead\napp.socket loaded active listening");
        assertEquals(1, list.size());
        assertEquals("work@one", list.get(0).title());
        assertEquals("Queue = One", list.get(0).description());
        assertTrue(list.get(0).running());
        assertEquals("x=y", ServiceUnit.properties("Id=test.service\nDescription=x=y").get("Description"));
    }

    @Test public void distinguishesBrokenFilesFromFailedOrPendingProcesses() {
        var list = ServiceUnit.list("dead.service bad-setting inactive dead\n"
                + "missing.service not-found active running\n"
                + "retry.service loaded activating auto-restart\n"
                + "error.service loaded failed failed");
        assertFalse(list.get(0).canStop());
        assertTrue(list.get(0).issue());
        assertTrue(list.get(1).issue());
        assertTrue(list.get(1).canStop());
        assertFalse(list.get(1).loaded());
        assertFalse(list.get(2).running());
        assertTrue(list.get(2).canStop());
        assertEquals("Restarting", list.get(2).state());
        assertTrue(list.get(3).issue());
        assertTrue(list.get(3).loaded());
    }
}
