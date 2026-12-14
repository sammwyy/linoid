package dev.linoid.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

import java.io.IOException;

import org.junit.Test;

public class PackageJobsTest {
    @Test public void readsDnfRecordsAndRejectsUnrecognizedOutput() throws IOException {
        var items = PackageJobs.parse("Index warning\nzlib\t1.3.2-1\tnoarch\tCompression\n"
                + "gcc-c++\t2:15.0-1.fc44\taarch64\tCompiler for C++");
        assertEquals(2, items.size());
        assertEquals("gcc-c++", items.get(0).name());
        assertEquals("2:15.0-1.fc44", items.get(0).version());
        assertThrows(IOException.class, () -> PackageJobs.parse("Error loading metadata"));
    }

    @Test public void acceptsNeitherDnfOptionsNorShellExpressions() {
        for (String input : new String[]{"--nogpgcheck", "../test.rpm", "pkg;cmd", "pkg\ncmd", "$(id)", "a*b"}) {
            assertFalse(PackageJobs.valid(input));
        }
    }
}
