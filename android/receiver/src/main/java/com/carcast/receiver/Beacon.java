package com.carcast.receiver;

import com.carcast.proto.CastProtocol;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;

/**
 * 定时向局域网广播自己的存在，手机端 App 打开就能看到车机，不用手抄 IP。
 */
public final class Beacon {

    private volatile boolean running;
    private Thread thread;
    private final String deviceName;
    private volatile int width;
    private volatile int height;

    public Beacon(String deviceName, int width, int height) {
        this.deviceName = CastProtocol.safeName(deviceName);
        this.width = width;
        this.height = height;
    }

    public void setScreenSize(int w, int h) {
        if (w > 0 && h > 0) {
            this.width = w;
            this.height = h;
        }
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
        }, "carcast-beacon");
        thread.setDaemon(true);
        thread.start();
    }

    private void loop() {
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.setBroadcast(true);
            while (running) {
                String msg = CastProtocol.BEACON_PREFIX + "|" + deviceName + "|"
                        + CastProtocol.DEFAULT_PORT + "|" + width + "|" + height;
                byte[] data = msg.getBytes("UTF-8");
                for (InetAddress addr : NetUtil.getBroadcastAddresses()) {
                    try {
                        socket.send(new DatagramPacket(data, data.length, addr, CastProtocol.DISCOVERY_PORT));
                    } catch (Exception ignored) {
                    }
                }
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException e) {
                    break;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (socket != null) {
                socket.close();
            }
        }
    }

    public void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
    }
}