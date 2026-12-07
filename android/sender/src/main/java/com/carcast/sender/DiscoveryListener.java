package com.carcast.sender;

import com.carcast.proto.CastProtocol;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;

/**
 * 监听车机广播，自动发现同一 Wi-Fi 下的 CarCast 接收端。
 */
public final class DiscoveryListener {

    public interface Listener {
        void onDevice(String name, String ip, int port, int width, int height);
    }

    private final Listener listener;
    private DatagramSocket socket;
    private Thread thread;
    private volatile boolean running;

    public DiscoveryListener(Listener listener) {
        this.listener = listener;
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "carcast-discovery");
        thread.setDaemon(true);
        thread.start();
    }

    private void loop() {
        try {
            socket = new DatagramSocket(null);
            socket.setReuseAddress(true);
            socket.setBroadcast(true);
            socket.bind(new InetSocketAddress(CastProtocol.DISCOVERY_PORT));
        } catch (Exception e) {
            running = false;
            return;
        }
        byte[] buf = new byte[512];
        while (running) {
            try {
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                socket.receive(packet);
                String msg = new String(packet.getData(), 0, packet.getLength(), "UTF-8");
                if (!msg.startsWith(CastProtocol.BEACON_PREFIX + "|")) {
                    continue;
                }
                String[] parts = msg.split("\\|");
                if (parts.length < 5) {
                    continue;
                }
                String name = parts[1];
                int port = parse(parts[2], CastProtocol.DEFAULT_PORT);
                int w = parse(parts[3], 0);
                int h = parse(parts[4], 0);
                String ip = packet.getAddress().getHostAddress();
                if (listener != null) {
                    listener.onDevice(name, ip, port, w, h);
                }
            } catch (Exception e) {
                if (!running) {
                    break;
                }
            }
        }
        if (socket != null) {
            socket.close();
            socket = null;
        }
    }

    private static int parse(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    public void stop() {
        running = false;
        if (socket != null) {
            socket.close();
            socket = null;
        }
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
    }
}