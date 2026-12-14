package dev.linoid.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;

public class ProfileTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();

    @Test public void rejectsPathsReservedNamesAndShellSyntax() {
        for (String name : new String[]{"", "root", "..", "a/b", "a\nQ", "a$(id)", "x".repeat(32)}) {
            assertThrows(IllegalArgumentException.class, () -> new Profile(name));
        }
        assertEquals("/home/sam-1", new Profile("sam-1").directory());
    }

    @Test public void migratesLegacyConsoleOnceAndRetainsExistingHomes() throws IOException {
        var root = files.newFolder("fedora").toPath();
        Files.createDirectory(root.resolve("home"));
        var previous = files.newFolder("console").toPath();
        Files.write(previous.resolve("example"), "hello".getBytes());
        Profile profile = new Profile("sam");
        profile.prepare(root);
        new Profile("dev").prepare(root);
        assertEquals("hello", new String(Files.readAllBytes(profile.prepare(root).resolve("example"))));
        Files.createSymbolicLink(root.resolve("home/link"), root);
        assertThrows(IOException.class, () -> new Profile("link").prepare(root));
    }
}
