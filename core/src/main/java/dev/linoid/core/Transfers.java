package dev.linoid.core;

import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.widget.Toast;

import java.io.IOException;

/** A document provider grant is not a filesystem path. Copy only user-selected files. */
final class Transfers {
    private static final int IMPORT = 21, EXPORT = 22, BOOKMARK = 23;
    private final MainActivity app;
    String source;
    private Uri selected;
    private int action;
    int revision;
    String status = "";

    Transfers(MainActivity app) { this.app = app; }

    void pick(Uri folder) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (folder != null) intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder)));
        app.startActivityForResult(intent, IMPORT);
    }

    void bookmark() {
        app.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), BOOKMARK);
    }

    void export(String path, String name) {
        source = path;
        app.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, name), EXPORT);
    }

    void receive(int request, Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme())) return;
        selected = uri;
        action = request;
        resume();
    }

    void resume() {
        if (selected == null || app.core == null) return;
        var uri = selected;
        selected = null;
        int request = action;
        var storage = app.core.storage;
        var root = app.core.fedora.root;
        String relative = source;
        source = null;
        var resolver = app.getContentResolver();
        status = "Working...";
        revision++;
        app.files.execute(() -> {
            try {
                if (request == BOOKMARK && DocumentsContract.isTreeUri(uri)) {
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    done("Folder saved");
                } else if (request == EXPORT && relative != null) {
                    var from = storage.locate(relative);
                    try (var output = resolver.openOutputStream(uri, "w")) {
                        if (output == null) throw new IOException("Cannot open destination");
                        GuestFiles.exportFile(from.root(), from.relative(), output);
                    }
                    done("File exported");
                } else if (request == IMPORT) {
                    String name;
                    try (var cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                        if (cursor == null || !cursor.moveToFirst()) throw new IOException("Missing file name");
                        name = StorageName.checked(cursor.getString(0));
                    }
                    try (var input = resolver.openInputStream(uri)) {
                        if (input == null) throw new IOException("Cannot open document");
                        GuestFiles.importFile(root, AndroidStorage.SHARED, name, input);
                    }
                    done("Imported /" + AndroidStorage.SHARED + "/" + name);
                }
            } catch (Exception e) {
                done("Transfer failed: " + e.getMessage());
            }
        });
    }

    void forget(Uri folder) {
        app.files.execute(() -> {
            try {
                app.getContentResolver().releasePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                done("Folder forgotten. Imported copies are unchanged.");
            } catch (SecurityException e) {
                done("Folder permission is no longer available");
            }
        });
    }

    private void done(String message) {
        app.runOnUiThread(() -> {
            if (app.isDestroyed()) return;
            status = message;
            revision++;
            Toast.makeText(app, message, Toast.LENGTH_LONG).show();
        });
    }
}
