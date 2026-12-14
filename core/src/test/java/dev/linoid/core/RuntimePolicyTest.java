package dev.linoid.core;

import static dev.linoid.core.RuntimePolicy.Backend.CONSOLE;
import static dev.linoid.core.RuntimePolicy.Backend.ISOLATED;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RuntimePolicyTest {
    @Test public void missingNamespacesSelectConsoleUnlessStrict() {
        assertTrue(RuntimePolicy.missingNamespaces(new String[]{"net", "mnt", "uts", "time"}));
        assertFalse(RuntimePolicy.missingNamespaces(null));
        var probe = new RuntimePolicy.Probe(false, "Kernel unsupported");
        assertEquals(CONSOLE, probe.choose(false));
        assertThrows(IllegalStateException.class, () -> probe.choose(true));
    }

    @Test public void workingNamespacesTakePriority() {
        var probe = new RuntimePolicy.Probe(true, "Created");
        assertEquals(ISOLATED, probe.choose(false));
        assertEquals(ISOLATED, probe.choose(true));
    }

    @Test public void neverRetryAfterSessionStartsOrIsolationWasRequired() {
        for (int code : new int[]{125, 159}) {
            assertTrue(RuntimePolicy.canRetry(ISOLATED, false, false, code));
            assertFalse(RuntimePolicy.canRetry(ISOLATED, false, true, code));
            assertFalse(RuntimePolicy.canRetry(ISOLATED, true, false, code));
            assertFalse(RuntimePolicy.canRetry(CONSOLE, false, false, code));
        }
        assertFalse(RuntimePolicy.canRetry(ISOLATED, false, false, 137));
    }

    @Test public void shellInputCannotInjectControlMessages() {
        assertFalse(Session.valid("Iecho ok\nQ"));
        assertFalse(Session.valid("I\0P"));
        assertFalse(Session.valid("I" + "a".repeat(4095)));
        assertTrue(Session.valid("Iprintf 'one\\ntwo'"));
    }
}
