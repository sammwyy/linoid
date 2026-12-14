package dev.linoid.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;

public class StorageNameTest {
    @Test public void documentGrantsAreBoundToWholeComponents() throws IOException {
        assertEquals("mnt/android/shared/draft/a.txt", StorageName.documentPath("shared/draft/a.txt"));
        assertTrue(StorageName.child("shared/draft", "shared/draft/a.txt"));
        assertFalse(StorageName.child("shared/draft", "shared/drafts/a.txt"));
        assertFalse(StorageName.child("shared", "shared/../internal"));
        for (String id : new String[]{"", "internal", "shared/", "shared//etc", "shared/./a", "shared/../../etc"}) {
            assertThrows(IOException.class, () -> StorageName.documentPath(id));
        }
    }

    @Test public void providerNamesMustBeSingleComponents() throws IOException {
        assertEquals("My photo.jpg", StorageName.checked("My photo.jpg"));
        for (String name : new String[]{null, ".", "..", "/abs", "../other", "dir\\name", "a\nb", "x".repeat(256)}) {
            assertThrows(IOException.class, () -> StorageName.checked(name));
        }
    }

    @Test public void secondaryVolumeCannotReplaceReservedFolders() {
        assertEquals("internal", StorageName.volume(true, null));
        assertEquals("ABCD-1234", StorageName.volume(false, "ABCD-1234"));
        for (String id : new String[]{null, "..", "../shared", "internal", "shared", "storage", "storage-F", ""}) {
            assertNull(StorageName.volume(false, id));
        }
    }
}
