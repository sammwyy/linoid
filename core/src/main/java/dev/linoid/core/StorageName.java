package dev.linoid.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

final class StorageName {
    static final String ROOT = "shared";

    static String documentPath(String id) throws IOException {
        if (id == null || !(id.equals(ROOT) || id.startsWith(ROOT + "/"))) {
            throw new IOException("Unknown document");
        }
        for (String part : id.split("/", -1)) checked(part);
        return "mnt/android/" + id;
    }

    static boolean child(String parent, String id) {
        try {
            return documentPath(id).startsWith(documentPath(parent) + "/");
        } catch (IOException invalid) {
            return false;
        }
    }

    static String checked(String name) throws IOException {
        if (name == null || name.codePoints().allMatch(Character::isWhitespace) || name.equals(".") || name.equals("..")
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.chars().anyMatch(Character::isISOControl)
                || name.getBytes(StandardCharsets.UTF_8).length > 255) throw new IOException("Invalid Android file name");
        return name;
    }

    static String volume(boolean primary, String uuid) {
        if (primary) return "internal";
        if (uuid == null || !uuid.matches("[a-zA-Z0-9_-]{1,64}") || uuid.equals("internal") || uuid.equals(ROOT)
                || uuid.equals("storage") || uuid.startsWith("storage-")) {
            return null;
        }
        return uuid;
    }
}
