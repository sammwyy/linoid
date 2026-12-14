package dev.linoid.core;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.util.Log;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class CoreService extends Service {
    static final String STRICT = "strict", AUTO = "auto", STOP = "stop";
    private static final String CHANNEL = "runtime";
    private static final String MUTE = "mute";
    final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private SharedPreferences history;
    private boolean destroyed;
    private volatile boolean stopping;
    long startedAt;
    Fedora fedora;
    PackageJobs packages;
    AppShortcuts shortcuts;
    final GraphicsSession graphics = new GraphicsSession(this);
    AudioBridge audio;
    private boolean microphone;
    private String pendingFinish;
    AndroidBridge bridge;
    AndroidStorage storage;
    private Runnable stopWatchingVolumes;

    private void watchVolumes() {
        if (Build.VERSION.SDK_INT >= 30) {
            var callback = new StorageManager.StorageVolumeCallback() {
                @Override public void onStateChanged(StorageVolume volume) {
                    if (fedora.installed()) storage.scan();
                }
            };
            storage.manager.registerStorageVolumeCallback(worker, callback);
            stopWatchingVolumes = () -> storage.manager.unregisterStorageVolumeCallback(callback);
        } else {
            var receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    worker.execute(() -> {
                        if (fedora.installed()) storage.scan();
                    });
                }
            };
            IntentFilter media = new IntentFilter(Intent.ACTION_MEDIA_MOUNTED);
            media.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
            media.addAction(Intent.ACTION_MEDIA_REMOVED);
            media.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL);
            media.addDataScheme("file");
            registerReceiver(receiver, media);
            stopWatchingVolumes = () -> unregisterReceiver(receiver);
        }
    }

    void scanStorage() { worker.execute(storage::scan); }
    volatile Diagnostics.Report report;
    RuntimePolicy.Backend backend;
    String selection = "";
    String mounts = "";
    String distribution = "";
    String status;
    String mode;
    Session session;

    final class Local extends Binder {
        CoreService service() { return CoreService.this; }
    }

    @Override public IBinder onBind(Intent intent) { return new Local(); }

    @Override public void onCreate() {
        fedora = new Fedora(this);
        bridge = new AndroidBridge(this);
        storage = new AndroidStorage(this, fedora.root);
        watchVolumes();
        history = getSharedPreferences("runtime", MODE_PRIVATE);
        shortcuts = new AppShortcuts(this);
        shortcuts.refresh();
        status = history.getBoolean("active", false) ? "Interrupted - start a new session"
                : history.getString("status", "Stopped");
        record(status, false);
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Linux runtime", NotificationManager.IMPORTANCE_LOW));
        inspect();
    }

    void inspect() {
        worker.execute(() -> {
            report = Diagnostics.inspect(fedora);
            String table = Diagnostics.mounts();
            String release;
            try {
                release = fedora.asset("release");
            } catch (IOException e) {
                release = e.toString();
            }
            String details = release;
            main.post(() -> {
                mounts = table;
                distribution = details;
            });
        });
    }

    private void record(String message, boolean active) {
        status = message;
        Log.i("Linoid", message);
        history.edit().putString("status", message).putBoolean("active", active).apply();
    }

    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.mark).setOngoing(true).setContentIntent(open)
                .setContentTitle(getString(R.string.app_name)).setContentText(status);
        if (microphone) {
            builder.setContentText("Microphone enabled for Fedora");
            PendingIntent mute = PendingIntent.getService(this, 0,
                    new Intent(this, CoreService.class).setAction(MUTE), PendingIntent.FLAG_IMMUTABLE);
            builder.addAction(new Notification.Action.Builder(null, "Mute microphone", mute).build());
        }
        PendingIntent stop = PendingIntent.getService(this, 0,
                new Intent(this, CoreService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        builder.addAction(new Notification.Action.Builder(null, "Stop", stop).build());
        return builder.build();
    }

    private void foreground() {
        int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
        if (Build.VERSION.SDK_INT >= 34) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
        if (Build.VERSION.SDK_INT >= 30 && microphone) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        startForeground(1, notification(), types);
    }

    boolean enableMicrophone() {
        if (!running() || audio == null || !audio.ready
                || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false;
        microphone = true;
        try {
            // Promote while the permission-granting Activity is visible.
            foreground();
            audio.enabled = true;
            return true;
        } catch (SecurityException | IllegalStateException denied) {
            microphone = false;
            Log.w("Linoid", "Microphone access denied", denied);
            return false;
        }
    }

    void disableMicrophone() {
        if (audio != null) audio.enabled = false;
        if (!microphone) return;
        microphone = false;
        if (mode != null && !destroyed) foreground();
    }

    private void stopAudio() {
        disableMicrophone();
        if (audio != null) audio.close();
        audio = null;
    }

    boolean paused() { return history.getBoolean("paused", false); }

    String username() { return history.getString("profile", ""); }

    private Profile profile;

    boolean running() {
        return mode != null && !stopping && session != null && session.ready && session.process.isAlive();
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        String action = intent.getAction();
        if (MUTE.equals(action)) {
            disableMicrophone();
            if (mode == null) stopSelf();
            return START_NOT_STICKY;
        }
        if (STOP.equals(action)) {
            if (mode == null) stopSelf();
            else stopRuntime();
            return START_NOT_STICKY;
        }
        if (mode != null) return START_NOT_STICKY;
        try {
            String requested = intent.getStringExtra("profile");
            profile = new Profile(requested == null ? username() : requested);
        } catch (IllegalArgumentException invalid) {
            finish(invalid.getMessage());
            return START_NOT_STICKY;
        }
        history.edit().putBoolean("paused", false).apply();
        session = null;
        startedAt = 0;
        backend = null;
        selection = "";
        mode = action;
        stopping = false;
        record(fedora.installed() ? "Starting" : "Preparing Fedora", true);
        foreground();
        worker.execute(() -> {
            try {
                fedora.install();
                if (stopping) {
                    main.post(() -> finish("Stopped"));
                    return;
                }
                RuntimePolicy.Probe probe = report.probe();
                RuntimePolicy.Backend selected = probe.choose(STRICT.equals(action));
                launch(selected, probe.reason());
            } catch (IOException | RuntimeException e) {
                main.post(() -> finish("Failed: " + e.getMessage()));
            }
        });
        return START_NOT_STICKY;
    }

    private void launch(RuntimePolicy.Backend selected, String reason) {
        try {
            boolean isolated = selected == RuntimePolicy.Backend.ISOLATED;
            storage.direct = !isolated;
            storage.scan();
            if (!isolated) {
                try {
                    bridge.startResolver();
                } catch (IOException unavailable) {
                    Log.w("Linoid", "Android DNS unavailable", unavailable);
                }
            }
            var environment = bridge.snapshot();
            if (!isolated && graphics.installed()) environment.put("LINOID_KEEP_RUNTIME", "1");
            environment.put("LINOID_SHARED", "/" + AndroidStorage.SHARED);
            if (!isolated) {
                for (var volume : storage.volumes) {
                    if ("internal".equals(volume.name()) && volume.shared() != null) {
                        environment.put("LINOID_ANDROID_STORAGE", "/" + AndroidStorage.BASE + "/" + volume.storageName());
                    }
                }
            }
            Session started = new Session(fedora.start(isolated, environment, profile));
            main.post(() -> {
                backend = selected;
                selection = reason;
                attach(started);
            });
        } catch (IOException | RuntimeException e) {
            main.post(() -> finish("Launch failed: " + e.getMessage()));
        }
    }

    private void attach(Session started) {
        if (destroyed) {
            started.process.destroyForcibly();
            return;
        }
        session = started;
        if (!stopping && backend == RuntimePolicy.Backend.CONSOLE) {
            audio = new AudioBridge(this);
            audio.start();
        }
        packages = backend == RuntimePolicy.Backend.CONSOLE ? new PackageJobs(this, fedora) : null;
        Thread output = new Thread(started::readOutput, "fedora-output");
        Thread events = new Thread(started::readEvents, "supervisor-events");
        output.start();
        events.start();
        new Thread(() -> {
            try {
                int code = started.process.waitFor();
                output.join(500);
                events.join(500);
                main.post(() -> {
                    if (destroyed) return;
                    if (stopping) finish("Stopped");
                    else if (RuntimePolicy.canRetry(backend, STRICT.equals(mode), started.ready, code)) {
                        String reason = "Isolation setup failed (" + code + "): " + started.log().trim();
                        record("Starting in compatibility mode", true);
                        session = null;
                        worker.execute(() -> launch(RuntimePolicy.Backend.CONSOLE, reason));
                    } else if (!started.ready && code == 159) finish("Host rejected a system call (SIGSYS)");
                    else if (!started.ready) finish("Startup failed (" + code + ") - see Logs");
                    else finish("Shell exited (" + code + ")");
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "supervisor-wait").start();
        if (stopping) shutdown(started);
        else checkStartup(started, 100);
    }

    private void checkStartup(Session started, int remaining) {
        if (destroyed || stopping || session != started || mode == null) return;
        if (started.ready) {
            history.edit().putString("profile", profile.name()).apply();
            shortcuts.refresh();
            startedAt = SystemClock.elapsedRealtime();
            record(backend == RuntimePolicy.Backend.ISOLATED ? "Running - isolated" : "Running - Compatibility Mode / Not isolated", true);
            foreground();
            if (backend == RuntimePolicy.Backend.CONSOLE && graphics.autostart()) graphics.start();
            send("P");
        } else if (remaining == 0) {
            started.process.destroyForcibly();
        } else {
            main.postDelayed(() -> checkStartup(started, remaining - 1), 100);
        }
    }

    void send(String line) {
        Session target = session;
        if (target != null && target.ready && mode != null && !stopping && Session.valid(line)) {
            worker.execute(() -> target.send(line));
        }
    }

    void input(String keys) {
        Session target = session;
        if (target != null && target.ready && mode != null && !stopping) {
            worker.execute(() -> target.input(keys));
        }
    }

    void launchWorkload(Workload item) {
        if (backend == RuntimePolicy.Backend.CONSOLE && graphics.running() && item.executable().startsWith("/usr/bin/")) {
            graphics.launch(item.executable().substring("/usr/bin/".length()));
            return;
        }
        if (backend != RuntimePolicy.Backend.ISOLATED || session == null || !session.ready
                || session.jobs().containsValue(item.executable())) return;
        send("R" + item.executable());
    }

    void stopRuntime() {
        if (mode == null || stopping) return;
        history.edit().putBoolean("paused", true).apply();
        stopping = true;
        stopAudio();
        graphics.stop();
        if (packages != null && packages.active != null) {
            record("Stopping after package operation", true);
            foreground();
            return;
        }
        record("Stopping", true);
        if (session != null) shutdown(session);
    }

    private void shutdown(Session target) {
        worker.execute(() -> target.send("Q"));
        main.postDelayed(() -> {
            if (target.process.isAlive()) target.process.destroyForcibly();
        }, 2500);
    }

    void packagesFinished() {
        if (pendingFinish != null) {
            String message = pendingFinish;
            pendingFinish = null;
            finish(message);
        } else if (stopping && session != null) shutdown(session);
    }

    private void finish(String message) {
        stopAudio();
        if (packages != null && packages.active != null) {
            pendingFinish = message;
            record("Waiting for package operation", true);
            return;
        }
        packages = null;
        graphics.stop();
        storage.direct = false;
        bridge.stopResolver();
        if (destroyed) return;
        mode = null;
        record(message, false);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        destroyed = true;
        shortcuts.close();
        stopAudio();
        graphics.stop();
        stopWatchingVolumes.run();
        bridge.stopResolver();
        if (session != null && session.process.isAlive()) shutdown(session);
        worker.shutdown();
        super.onDestroy();
    }

    void background(Runnable work) { worker.execute(work); }
}
