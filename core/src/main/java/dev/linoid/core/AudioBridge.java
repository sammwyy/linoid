package dev.linoid.core;

import android.Manifest;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Process;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.util.Log;

import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** One private pair of PCM pipes per Fedora runtime, independent of Wayland. */
final class AudioBridge implements AutoCloseable {
    private static final int RATE = 48000, PCM = AudioFormat.ENCODING_PCM_16BIT;
    private static final int STEREO = AudioFormat.CHANNEL_OUT_STEREO, MONO = AudioFormat.CHANNEL_IN_MONO;
    private final CoreService core;
    private final Path dir;
    private volatile java.lang.Process watcher;
    private volatile boolean closed, requested, focused;
    volatile boolean ready, playing, recording, enabled;

    AudioBridge(CoreService core) {
        this.core = core;
        dir = core.fedora.runtimeDir().resolve("pulse");
    }

    void start() {
        new Thread(this::watch, "audio-session").start();
    }

    private FileDescriptor pipe(String name) throws ErrnoException, IOException {
        FileDescriptor fd = Os.open(dir.resolve(name).toString(),
                OsConstants.O_RDWR | OsConstants.O_NONBLOCK | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC, 0);
        var info = Os.fstat(fd);
        if (info.st_uid != Process.myUid() || !OsConstants.S_ISFIFO(info.st_mode)) {
            Os.close(fd);
            throw new IOException("Invalid audio pipe");
        }
        return fd;
    }

    private void watch() {
        try {
            Path socket = dir.resolve("native");
            for (int i = 0; !closed && !Files.exists(socket) && i < 100; i++) SystemClock.sleep(40);
            if (closed) return;
            if (!Files.exists(socket)) throw new IOException("PulseAudio did not start");
            watcher = core.fedora.watchAudio();
            if (closed) return;
            try (var source = watcher.getInputStream()) {
                int state;
                while (!closed && (state = source.read()) >= 0) {
                    if (!ready) {
                        ready = true;
                        new Thread(this::playback, "audio-output").start();
                        new Thread(this::capture, "audio-input").start();
                    }
                    synchronized (this) {
                        requested = state == '1';
                        notifyAll();
                    }
                }
            }
            if (!closed) throw new IOException("PulseAudio disconnected");
        } catch (IOException | RuntimeException failure) {
            if (!closed) Log.w("Linoid", "Audio unavailable", failure);
        } finally {
            close();
            core.main.post(() -> {
                if (core.audio == this) core.disableMicrophone();
            });
        }
    }

    private static AudioFormat format(int mask) {
        return new AudioFormat.Builder().setEncoding(PCM).setSampleRate(RATE).setChannelMask(mask).build();
    }

    private void playback() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        AudioManager manager = core.getSystemService(AudioManager.class);
        var attributes = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
        var focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener(change -> focused = change == AudioManager.AUDIOFOCUS_GAIN).build();
        var poll = new StructPollfd();
        poll.events = (short) OsConstants.POLLIN;
        var fds = new StructPollfd[]{poll};
        AudioTrack track = null;
        try {
            poll.fd = pipe("out");
            byte[] pcm = new byte[4096];
            while (!closed) {
                if (Os.poll(fds, 500) == 0) {
                    if (track != null) {
                        playing = false;
                        track.release();
                        track = null;
                        manager.abandonAudioFocusRequest(focus);
                    }
                    continue;
                }
                int count = Os.read(poll.fd, pcm, 0, pcm.length);
                if (count <= 0) continue;
                if (track == null) {
                    track = new AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format(STEREO))
                            .setBufferSizeInBytes(Math.max(8192, AudioTrack.getMinBufferSize(RATE, STEREO, PCM)))
                            .setTransferMode(AudioTrack.MODE_STREAM).build();
                    focused = manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
                    track.play();
                }
                // Keep the server clock moving while another app owns audio focus.
                if (!focused) Arrays.fill(pcm, (byte) 0);
                int offset = 0;
                while (!closed && offset < count) {
                    int n = track.write(pcm, offset, count - offset, AudioTrack.WRITE_BLOCKING);
                    if (n <= 0) throw new IOException("AudioTrack write: " + n);
                    offset += n;
                }
                playing = focused;
            }
        } catch (ErrnoException | IOException | RuntimeException failure) {
            if (!closed) Log.w("Linoid", "Playback stopped", failure);
            close();
        } finally {
            playing = false;
            if (track != null) {
                track.release();
                manager.abandonAudioFocusRequest(focus);
            }
            release(poll.fd);
        }
    }

    private AudioRecord openMicrophone() {
        if (core.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("Microphone permission required");
        var mic = new AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(format(MONO))
                .setBufferSizeInBytes(Math.max(7680, AudioRecord.getMinBufferSize(RATE, MONO, PCM))).build();
        try {
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
                throw new IllegalStateException("Microphone unavailable");
            return mic;
        } catch (RuntimeException failure) {
            mic.release();
            throw failure;
        }
    }

    private void capture() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        FileDescriptor fd = null;
        try {
            fd = pipe("in");
            byte[] pcm = new byte[RATE / 50 * 2]; // 20 ms, smaller than PIPE_BUF
            while (!closed) {
                synchronized (this) {
                    while (!closed && !requested) wait();
                }
                if (closed) break;
                if (!enabled) {
                    // Muted clients still get a clock, without opening AudioRecord.
                    Arrays.fill(pcm, (byte) 0);
                    send(fd, pcm, pcm.length);
                    SystemClock.sleep(20);
                    continue;
                }
                AudioRecord mic = null;
                try {
                    mic = openMicrophone();
                    recording = true;
                    while (!closed && requested && enabled) {
                        int count = mic.read(pcm, 0, pcm.length, AudioRecord.READ_BLOCKING);
                        if (count <= 0) throw new IllegalStateException("AudioRecord read: " + count);
                        if (!closed && enabled && requested) send(fd, pcm, count);
                    }
                } catch (RuntimeException failure) {
                    Log.w("Linoid", "Microphone unavailable", failure);
                    enabled = false;
                    core.main.post(() -> {
                        if (core.audio == this) core.disableMicrophone();
                    });
                } finally {
                    if (mic != null) mic.release();
                    recording = false;
                    // No buffered microphone samples should reach a later stream.
                    try {
                        while (Os.read(fd, pcm, 0, pcm.length) > 0) {}
                    } catch (ErrnoException empty) {
                        if (empty.errno != OsConstants.EAGAIN) throw empty;
                    }
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (ErrnoException | IOException | RuntimeException failure) {
            if (!closed) Log.w("Linoid", "Audio input stopped", failure);
            close();
        } finally {
            release(fd);
        }
    }

    private static void send(FileDescriptor fd, byte[] data, int size) throws ErrnoException, IOException {
        try {
            Os.write(fd, data, 0, size);
        } catch (ErrnoException full) {
            // Drop stale samples rather than block when the last reader pauses.
            if (full.errno != OsConstants.EAGAIN) throw full;
        }
    }

    private static void release(FileDescriptor fd) {
        if (fd != null) try { Os.close(fd); } catch (ErrnoException ignored) {}
    }

    @Override public synchronized void close() {
        closed = true;
        ready = enabled = false;
        notifyAll();
        if (watcher != null) watcher.destroy();
    }
}
