package dev.linoid.core;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

/** Expose the same files to Android editors and Fedora, even when Bash is stopped. */
public final class SharedDocuments extends DocumentsProvider {
    private static final String[] ROOT_COLUMNS = {Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_TITLE, Root.COLUMN_ICON, Root.COLUMN_FLAGS};
    private static final String[] COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS};
    private Path root;

    @Override public boolean onCreate() {
        root = new Fedora(getContext()).root;
        return true;
    }

    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor rows = new MatrixCursor(projection == null ? ROOT_COLUMNS : projection);
        try (var dir = GuestFiles.resolve(root, AndroidStorage.SHARED)) {
            if (OsConstants.S_ISDIR(Os.fstat(dir.getFileDescriptor()).st_mode)) {
                rows.newRow().add(Root.COLUMN_ROOT_ID, StorageName.ROOT)
                        .add(Root.COLUMN_DOCUMENT_ID, StorageName.ROOT)
                        .add(Root.COLUMN_TITLE, "Linoid").add(Root.COLUMN_ICON, R.drawable.mark)
                        .add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD);
            }
        } catch (IOException | ErrnoException unavailable) {
            // The user may not have prepared Fedora yet.
        }
        return rows;
    }

    @Override public boolean isChildDocument(String parent, String id) { return StorageName.child(parent, id); }

    private static String mime(String name) {
        int dot = name.lastIndexOf('.');
        String type = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                name.substring(dot + 1).toLowerCase(Locale.ROOT));
        return type == null ? "application/octet-stream" : type;
    }

    private void add(MatrixCursor rows, String id) throws FileNotFoundException {
        try (var file = GuestFiles.resolve(root, StorageName.documentPath(id))) {
            var stat = Os.fstat(file.getFileDescriptor());
            boolean dir = OsConstants.S_ISDIR(stat.st_mode);
            if (!dir && (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1)) {
                throw new IOException("Not a shared file");
            }
            String name = id.equals(StorageName.ROOT) ? "Linoid" : id.substring(id.lastIndexOf('/') + 1);
            rows.newRow().add(Document.COLUMN_DOCUMENT_ID, id).add(Document.COLUMN_DISPLAY_NAME, name)
                    .add(Document.COLUMN_MIME_TYPE, dir ? Document.MIME_TYPE_DIR : mime(name))
                    .add(Document.COLUMN_SIZE, dir ? null : stat.st_size)
                    .add(Document.COLUMN_LAST_MODIFIED, stat.st_mtime * 1000)
                    .add(Document.COLUMN_FLAGS, dir ? Document.FLAG_DIR_SUPPORTS_CREATE : Document.FLAG_SUPPORTS_WRITE);
        } catch (IOException | ErrnoException e) {
            throw new FileNotFoundException("Document unavailable");
        }
    }

    @Override public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        MatrixCursor rows = new MatrixCursor(projection == null ? COLUMNS : projection);
        add(rows, id);
        return rows;
    }

    @Override public Cursor queryChildDocuments(String parent, String[] projection, String order)
            throws FileNotFoundException {
        MatrixCursor rows = new MatrixCursor(projection == null ? COLUMNS : projection);
        try {
            for (var entry : GuestFiles.list(root, StorageName.documentPath(parent))) {
                if (entry.link() != null) continue;
                try {
                    add(rows, parent + "/" + entry.name());
                } catch (FileNotFoundException ignored) {
                    // Skip special files and concurrently removed entries.
                }
            }
        } catch (IOException | ErrnoException e) {
            throw new FileNotFoundException("Folder unavailable");
        }
        rows.setNotificationUri(getContext().getContentResolver(),
                DocumentsContract.buildChildDocumentsUri(getContext().getPackageName() + ".documents", parent));
        return rows;
    }

    @Override public String createDocument(String parent, String type, String name) throws FileNotFoundException {
        try {
            GuestFiles.create(root, StorageName.documentPath(parent), StorageName.checked(name),
                    Document.MIME_TYPE_DIR.equals(type));
        } catch (IOException | ErrnoException e) {
            throw new FileNotFoundException("Cannot create document; choose a new name");
        }
        getContext().getContentResolver().notifyChange(
                DocumentsContract.buildChildDocumentsUri(getContext().getPackageName() + ".documents", parent), null);
        return parent + "/" + name;
    }

    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        if (signal != null) signal.throwIfCanceled();
        try (var file = GuestFiles.resolve(root, StorageName.documentPath(id))) {
            var stat = Os.fstat(file.getFileDescriptor());
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1) throw new IOException("Not a regular file");
            // Reopen the verified inode, never the mutable guest pathname.
            return ParcelFileDescriptor.open(new File("/proc/self/fd/" + file.getFd()),
                    ParcelFileDescriptor.parseMode(mode) & ~ParcelFileDescriptor.MODE_CREATE);
        } catch (IOException | ErrnoException e) {
            throw new FileNotFoundException("Cannot open shared document");
        }
    }
}
