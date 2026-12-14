package dev.linoid.compositor;

import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.view.Surface;

import dev.linoid.protocol.IDisplay;
import dev.linoid.protocol.IWindowEvents;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public final class DisplayService extends Service {
    static { System.loadLibrary("display"); }

    private static final HandlerThread THREAD = new HandlerThread("wayland");
    static { THREAD.start(); }
    final Handler server = new Handler(THREAD.getLooper());
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile IWindowEvents owner;
    private IBinder.DeathRecipient death;
    private final String instance = UUID.randomUUID().toString();
    private boolean coreVisible;
    static DisplayService current;
    final Map<Long, WindowActivity> windows = new HashMap<>();
    final Map<Long, String> titles = new HashMap<>();

    private native boolean begin(int socket, int width, int height);
    private native void end();
    native void present(long id, Surface surface, int width, int height);
    native void pointer(long id, int action, float x, float y, boolean right);
    native void scroll(long id, float x, float y, float dx, float dy, boolean stop);
    native boolean supportsTouch(long id);
    native void touch(long id, int action, int contact, float x, float y, boolean frame);
    native void focus(long id, boolean active);
    native void key(long id, int code, int modifiers, boolean down);
    native void closeWindow(long id);
    native void disconnect(long id);
    native void suspendWindow(long id, boolean suspended);

    private void minimize(long id) {
        main.post(() -> {
            WindowActivity window = windows.get(id);
            if (window != null && window.visible) window.moveTaskToBack(true);
        });
    }

    private void changed(long id, byte[] bytes, boolean mapped) {
        String title = new String(bytes, StandardCharsets.UTF_8).replaceAll("\\p{C}", "").trim();
        String name = title.isEmpty() ? "Linux window" : title;
        IWindowEvents client = owner;
        main.post(() -> {
            boolean first = mapped && !titles.containsKey(id);
            if (mapped) {
                if (client == null || owner != client || name.equals(titles.put(id, name))) return;
            } else titles.remove(id);
            WindowActivity window = windows.get(id);
            if (window != null) {
                if (mapped) window.title(name);
                else window.finishAndRemoveTask();
            }
            if (client == null || owner != client) return;
            try {
                client.changed(id, name, mapped);
                if (first) open(id);
            } catch (RemoteException lost) {
                server.post(() -> stop(client));
            }
        });
    }

    boolean valid(Intent intent, long id) {
        return titles.containsKey(id) && uri(id).equals(intent.getData());
    }

    private Uri uri(long id) { return Uri.parse("linoid://window/" + instance + "/" + id); }

    private void open(long id) {
        if (!titles.containsKey(id)) return;
        Intent intent = new Intent(this, WindowActivity.class).setData(uri(id)).putExtra("window", id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NEW_DOCUMENT);
        if ((coreVisible || windows.values().stream().anyMatch(window -> window.visible))
                && !getSystemService(KeyguardManager.class).isKeyguardLocked()) {
            try {
                startActivity(intent);
                // Android can silently decline a launch during an app switch.
                main.postDelayed(() -> {
                    WindowActivity window = windows.get(id);
                    if (window == null || !window.presented) pending(id, intent);
                }, 2000);
                return;
            } catch (SecurityException denied) {
                // The user can still open the window from the notification.
            }
        }
        pending(id, intent);
    }

    void pending(long id, Intent intent) {
        IWindowEvents client = owner;
        if (client == null || !titles.containsKey(id)) return;
        try {
            client.pending(id, intent == null ? null : PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE));
        } catch (RemoteException lost) {
            server.post(() -> stop(client));
        }
    }

    private boolean owns(IWindowEvents client) {
        IWindowEvents active = owner;
        return active != null && client != null && active.asBinder() == client.asBinder();
    }

    private void stop(IWindowEvents client) {
        if (!owns(client)) return;
        owner.asBinder().unlinkToDeath(death, 0);
        owner = null;
        main.post(() -> coreVisible = false);
        end();
    }

    private final IDisplay.Stub binder = new IDisplay.Stub() {
        @Override public boolean start(int version, ParcelFileDescriptor listener, IWindowEvents events) {
            if (listener == null) return false;
            int uid = Binder.getCallingUid();
            FutureTask<Boolean> job = new FutureTask<>(() -> {
                try (listener) {
                    if (owner != null || version != VERSION || events == null
                            || getPackageManager().getPackageUid("dev.linoid.core", 0) != uid) return false;
                    death = () -> server.post(() -> stop(events));
                    events.asBinder().linkToDeath(death, 0);
                    var metrics = getResources().getDisplayMetrics();
                    if (!begin(listener.detachFd(), metrics.widthPixels, metrics.heightPixels)) {
                        events.asBinder().unlinkToDeath(death, 0);
                        return false;
                    }
                    owner = events;
                    return true;
                }
            });
            server.post(job);
            try {
                return job.get(5, TimeUnit.SECONDS);
            } catch (Exception failure) {
                server.post(() -> stop(events));
                return false;
            }
        }

        @Override public void stop(IWindowEvents events) {
            server.post(() -> DisplayService.this.stop(events));
        }

        @Override public void visible(IWindowEvents events, boolean visible) {
            main.post(() -> { if (owns(events)) coreVisible = visible; });
        }

        @Override public void show(IWindowEvents events, long id) {
            main.post(() -> { if (owns(events)) open(id); });
        }
    };

    @Override public IBinder onBind(Intent intent) {
        current = this;
        return binder;
    }

    @Override public boolean onUnbind(Intent intent) {
        server.post(() -> stop(owner));
        return false;
    }

    @Override public void onDestroy() {
        current = null;
        server.post(() -> stop(owner));
        super.onDestroy();
    }
}
