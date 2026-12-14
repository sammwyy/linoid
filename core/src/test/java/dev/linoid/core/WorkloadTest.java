package dev.linoid.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class WorkloadTest {
    private static final String HEADER = "[Desktop Entry]\nName=Editor\nType=Application\n";

    @Test public void ignoresActionsAndUnsupportedEntries() {
        Workload editor = Workload.desktop(HEADER + "Exec=edit %F\n[Desktop Action New]\nExec=other");
        assertEquals("/usr/bin/edit", editor.executable());
        assertNull(Workload.desktop(HEADER + "Hidden=true\nExec=edit"));
        assertNull(Workload.desktop(HEADER + "Exec=edit; whoami"));
        assertNull(Workload.desktop(HEADER + "Exec=/usr/bin/../../other"));
    }

    @Test public void servicesStayInTheirDirectory() {
        assertNull(Workload.service("../invalid"));
        assertNull(Workload.service("job\nQ"));
        assertEquals("/etc/linoid/services/my-job", Workload.service("my-job").executable());
    }

    @Test public void catalogsComplexLaunchersWithoutExecutingThem() {
        var item = DesktopEntry.parse("demo.desktop", HEADER + "Exec=edit --new-window %U\n");
        assertEquals("Editor", item.name());
        assertNull(item.workload());
        assertNull(DesktopEntry.parse("demo.desktop", HEADER + "NoDisplay=true\nExec=edit"));
        assertNull(DesktopEntry.parse("demo.desktop", HEADER + "Terminal=true\nExec=edit").workload());
    }
}
