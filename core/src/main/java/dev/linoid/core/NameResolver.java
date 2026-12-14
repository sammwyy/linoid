package dev.linoid.core;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Process;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Forward lookups only. Android chooses the active network and resolver policy. */
final class NameResolver implements AutoCloseable {
    final String address = "linoid-" + UUID.randomUUID();
    private final LocalServerSocket server;
    private volatile boolean closed;

    NameResolver() throws IOException {
        server = new LocalServerSocket(address);
        new Thread(this::serve, "linoid-dns").start();
    }

    private void serve() {
        while (!closed) {
            LocalSocket client;
            try {
                client = server.accept();
            } catch (IOException stopped) {
                return;
            }
            try (client) {
                if (client.getPeerCredentials().getUid() != Process.myUid()) continue;
                client.setSoTimeout(3000);
                DataInputStream in = new DataInputStream(client.getInputStream());
                byte[] bytes = new byte[in.readUnsignedByte()];
                in.readFully(bytes);
                String host = new String(bytes, StandardCharsets.US_ASCII);
                if (!host.matches("[a-zA-Z0-9_.-]{1,253}")) continue;
                ByteArrayOutputStream reply = new ByteArrayOutputStream();
                try {
                    InetAddress[] results = InetAddress.getAllByName(host);
                    int count = Math.min(results.length, 16);
                    reply.write(count);
                    for (int i = 0; i < count; i++) {
                        byte[] ip = results[i].getAddress();
                        reply.write(ip.length);
                        reply.write(ip);
                    }
                } catch (UnknownHostException unknown) {
                    reply.write(0);
                }
                reply.writeTo(client.getOutputStream());
            } catch (IOException ignored) {
                // A guest can cancel a pending request by closing its end.
            }
        }
    }

    @Override public void close() {
        closed = true;
        try {
            server.close();
        } catch (IOException ignored) {
            // The service is shutting down.
        }
    }
}
