package dev.linoid.core;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.system.Os;
import android.util.Log;

import dev.linoid.protocol.IDisplay;
import dev.linoid.protocol.IWindowEvents;

import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

final class GraphicsSession {
    private static final String PACKAGE = "dev.linoid.compositor";
    private final CoreService core;
    final Map<Long, String> windows = new LinkedHashMap<>();
    private Connection link;
    private boolean visible;
    Session session;
    String status = "Stopped";

    GraphicsSession(CoreService core) { this.core = core; }

    boolean installed() {
        return core.getPackageManager().checkSignatures(core.getPackageName(), PACKAGE) == PackageManager.SIGNATURE_MATCH;
    }

    boolean autostart() {
        return core.getSharedPreferences("runtime", 0).getBoolean("graphics", true);
    }

    void autostart(boolean value) {
        core.getSharedPreferences("runtime", 0).edit().putBoolean("graphics", value).apply();
    }

    boolean running() { return session != null && session.ready && session.process.isAlive(); }
    boolean active() { return link != null; }

    void start() {
        if (link != null || !core.running() || core.backend != RuntimePolicy.Backend.CONSOLE) return;
        if (!installed()) { status = "Compositor not installed or signed differently"; return; }
        status = "Connecting";
        Connection next = new Connection();
        link = next;
        try {
            int flags = Context.BIND_AUTO_CREATE;
            if (Build.VERSION.SDK_INT >= 34) flags |= Context.BIND_ALLOW_ACTIVITY_STARTS;
            if (!core.bindService(new Intent().setClassName(PACKAGE, PACKAGE + ".DisplayService"),
                    next, flags)) next.fail("Cannot bind display service");
            else core.main.postDelayed(() -> {
                if (link == next && !running()) next.fail("Display startup timed out");
            }, 10000);
        } catch (SecurityException denied) {
            link = null;
            status = "Display permission denied";
        }
    }

    void stop() {
        if (link == null) return;
        Connection old = link;
        link = null;
        Session target = session;
        session = null;
        for (long id : windows.keySet()) notification(id, null);
        windows.clear();
        status = "Stopped";
        core.background(() -> {
            if (target != null) target.send("Q");
            if (old.server != null) {
                try { old.server.stop(old.events); } catch (RemoteException ignored) {}
            }
            try { Files.deleteIfExists(core.fedora.runtimeDir().resolve("wayland-0")); }
            catch (IOException error) { Log.w("Linoid", "Cannot release Wayland socket", error); }
        });
        core.unbindService(old);
    }

    void launch(String program) {
        Session target = session;
        if (running() && program.matches("[a-zA-Z0-9_][a-zA-Z0-9_.+-]{0,179}"))
            core.background(() -> target.send("R" + program));
    }

    void show(long id) {
        if (link == null || link.server == null || !windows.containsKey(id)) return;
        try {
            link.server.show(link.events, id);
        } catch (RemoteException lost) {
            link.fail("Compositor disconnected");
        }
    }

    void visible(boolean value) {
        visible = value;
        if (link == null || session == null) return;
        try {
            link.server.visible(link.events, value);
        } catch (RemoteException lost) {
            link.fail("Compositor disconnected");
        }
    }

    // Core holds the optional notification grant. Only the compositor can
    // create the action, and only the user tapping it invokes that action.
    private void notification(long id, PendingIntent open) {
        NotificationManager manager = core.getSystemService(NotificationManager.class);
        String tag = "window-" + id;
        if (open == null) {
            manager.cancel(tag, 2);
            return;
        }
        if (!PACKAGE.equals(open.getCreatorPackage()) || !windows.containsKey(id) || !manager.areNotificationsEnabled()) return;
        manager.createNotificationChannel(new NotificationChannel("windows", "Linux windows", NotificationManager.IMPORTANCE_DEFAULT));
        manager.notify(tag, 2, new Notification.Builder(core, "windows")
                .setSmallIcon(R.drawable.mark).setContentTitle(windows.get(id))
                .setContentText("Tap to open this Linux window").setContentIntent(open)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).build());
    }

    private final class Connection implements ServiceConnection {
        IDisplay server;
        final IWindowEvents events = new IWindowEvents.Stub() {
            @Override public void changed(long id, String title, boolean mapped) {
                core.main.post(() -> {
                    if (link != Connection.this) return;
                    if (mapped) windows.put(id, title);
                    else {
                        windows.remove(id);
                        notification(id, null);
                    }
                });
            }

            @Override public void pending(long id, PendingIntent open) {
                core.main.post(() -> {
                    if (link == Connection.this) notification(id, open);
                });
            }

            @Override public void failed() { core.main.post(() -> fail("Display failed")); }
        };

        void fail(String message) {
            if (link != this) return;
            stop();
            status = message;
            Log.w("Linoid", message);
        }

        @Override public void onServiceDisconnected(ComponentName name) { fail("Compositor disconnected"); }
        @Override public void onBindingDied(ComponentName name) { fail("Compositor updated"); }
        @Override public void onNullBinding(ComponentName name) { fail("Invalid display provider"); }

        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (link != this) return;
            server = IDisplay.Stub.asInterface(binder);
            core.background(() -> {
                try (LocalSocket socket = new LocalSocket()) {
                    var path = core.fedora.runtimeDir().resolve("wayland-0");
                    Files.deleteIfExists(path);
                    socket.bind(new LocalSocketAddress(path.toString(), LocalSocketAddress.Namespace.FILESYSTEM));
                    Os.listen(socket.getFileDescriptor(), 32);
                    try (var fd = ParcelFileDescriptor.dup(socket.getFileDescriptor())) {
                        if (!server.start(IDisplay.VERSION, fd, events)) throw new IOException("Update both Core and Compositor");
                    }
                    Session started = new Session(core.fedora.graphics());
                    core.main.post(() -> attach(started));
                } catch (Exception error) {
                    core.main.post(() -> fail("Wayland unavailable: " + error.getMessage()));
                }
            });
        }

        void attach(Session started) {
            if (link != this) { started.process.destroyForcibly(); return; }
            session = started;
            visible(visible);
            new Thread(started::readOutput, "graphics-output").start();
            new Thread(started::readEvents, "graphics-events").start();
            new Thread(() -> {
                try {
                    int code = started.process.waitFor();
                    core.main.post(() -> fail("Graphics supervisor exited (" + code + ")"));
                } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }, "graphics-wait").start();
        }
    }
}
