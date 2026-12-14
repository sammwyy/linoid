package dev.linoid.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class RootImageTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void rejectsTraversalAndNeverWritesThroughGuestLinks() throws IOException {
        var base = temp.getRoot().toPath();
        var root = base.resolve("root");
        for (String file : new String[]{"f/../escaped", "f/link/escaped"}) {
            var bytes = new ByteArrayOutputStream();
            try (var zip = new ZipOutputStream(bytes)) {
                zip.putNextEntry(new ZipEntry("x/usr/bin/bash"));
                zip.putNextEntry(new ZipEntry("s/link"));
                zip.write(base.toString().getBytes());
                zip.putNextEntry(new ZipEntry(file));
                zip.write(1);
            }
            assertThrows(IOException.class, () ->
                    RootImage.install(new ByteArrayInputStream(bytes.toByteArray()), root));
            assertFalse(Files.exists(base.resolve("escaped")));
            assertFalse(Files.exists(root));
            try (var files = Files.list(base)) {
                assertFalse(files.findAny().isPresent());
            }
        }
    }
}
