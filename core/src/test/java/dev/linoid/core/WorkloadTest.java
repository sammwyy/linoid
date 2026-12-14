package dev.linoid.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Locale;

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

    @Test public void shortcutUsesLocalizedNameAndStableDesktopId() {
        String text = HEADER + "Name[es]=Editor de texto\nName[es_AR]=Notas\nIcon=editor\nExec=edit %u\n"
                + "[Desktop Action New]\nName=New document\nIcon=other\nExec=edit --new\n";
        var user = DesktopEntry.parse("home/alex/.local/share/applications/tools/edit.desktop", text,
                Locale.forLanguageTag("es-AR"));
        var system = DesktopEntry.parse("usr/share/applications/tools-edit.desktop", text, Locale.forLanguageTag("es-MX"));
        assertEquals("Notas", user.name());
        assertEquals("Editor de texto", system.name());
        assertEquals("editor", user.icon());
        assertEquals("tools-edit.desktop", user.id());
        assertEquals(user.id(), system.id());
        assertEquals("/usr/bin/edit", user.workload().executable());
    }
}
