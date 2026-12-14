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

    @Test public void wheelEnrollmentPreservesMembersAndExplicitRemoval() throws IOException {
        var root = files.newFolder("fedora").toPath();
        var group = Files.createDirectory(root.resolve("etc")).resolve("group");
        String original = "root:x:0:\nwheel:x:10:admin\nusers:x:100:\n";
        Files.write(group, original.getBytes());
        Profile sam = new Profile("sam");
        sam.enrollWheel(root);
        sam.enrollWheel(root);
        assertEquals(original.replace("admin", "admin,sam"), new String(Files.readAllBytes(group)));
        Files.write(group, original.getBytes());
        sam.enrollWheel(root);
        assertEquals(original, new String(Files.readAllBytes(group)));
        var redirected = files.newFolder("redirected").toPath();
        Files.createSymbolicLink(redirected.resolve("etc"), group.getParent());
        assertThrows(IOException.class, () -> new Profile("other").enrollWheel(redirected));
    }
}
