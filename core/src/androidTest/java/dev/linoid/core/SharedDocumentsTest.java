package dev.linoid.core;

import android.net.Uri;
import android.provider.DocumentsContract;
import android.test.InstrumentationTestCase;

import java.io.FileNotFoundException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

/** Run on an idle, provisioned Core installation, not during a live session. */
@SuppressWarnings("deprecation")
public class SharedDocumentsTest extends InstrumentationTestCase {
    public void testSharedRoundTrip() throws Exception {
        var context = getInstrumentation().getTargetContext();
        var resolver = context.getContentResolver();
        String authority = context.getPackageName() + ".documents";
        var base = new Fedora(context).root.resolve(AndroidStorage.SHARED);
        assertTrue("Prepare Fedora first", Files.isDirectory(base));
        String name = "round-trip-" + UUID.randomUUID() + ".txt";
        var output = base.resolve(name);
        var link = base.resolve(name + ".link");
        Uri root = DocumentsContract.buildDocumentUri(authority, "shared");
        Uri uri = DocumentsContract.createDocument(resolver, root, "text/plain", name);
        assertNotNull(uri);
        try {
            try (var stream = resolver.openOutputStream(uri, "wt")) {
                stream.write("Android".getBytes(StandardCharsets.UTF_8));
            }
            assertEquals("Android", new String(Files.readAllBytes(output), StandardCharsets.UTF_8));
            Files.write(output, "Fedora".getBytes(StandardCharsets.UTF_8));
            try (var stream = resolver.openInputStream(uri)) {
                assertEquals("Fedora", new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            }
            Files.createSymbolicLink(link, output.getFileName());
            try {
                for (String id : new String[]{"shared/" + name + ".link", "shared/../../../etc/os-release"}) {
                    try (var ignored = resolver.openFileDescriptor(DocumentsContract.buildDocumentUri(authority, id), "r")) {
                        fail("Unexpected access to " + id);
                    } catch (FileNotFoundException expected) {
                        // Neither a symlink nor a parent reference is a document.
                    }
                }
            } finally {
                Files.delete(link);
            }
        } finally {
            Files.delete(output);
        }
    }
}
