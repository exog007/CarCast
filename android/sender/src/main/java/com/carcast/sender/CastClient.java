package com.carcast.sender;

import com.carcast.proto.CastProtocol;
import com.carcast.proto.Packet;
import com.carcast.proto.PacketReader;
import com.carcast.proto.PacketWriter;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * 发送端到车机的 TCP 连接。所有写操作串行化，视频/音频两条线程共用。
 */
public final class CastClient {

    public interface Listener {
        void onDisconnected(String reason);

        void onInfo(String msg);
    }

    private final Listener listener;
    private Socket socket;
    private PacketWriter writer;
    private volatile boolean open;
    private Thread watchdog;
    private int rotationQuadrant;

    /** 车机在握手回包里下发的画质上限，0 表示不限 */
    private volatile int remoteMaxDim;
    private volatile int remoteMaxFps;

    public int getRemoteMaxDim() {
        return remoteMaxDim;
    }

    public int getRemoteMaxFps() {
        return remoteMaxFps;
    }

    public CastClient(Listener listener) {
        this.listener = listener;
    }

    public boolean isOpen() {
        return open;
    }

    /**
     * 连接并完成握手。
     *
     * @return 车机返回的屏幕宽度，-1 表示失败
     */
    public int connect(String host, int port, String deviceName, int width, int height,
                       int dpi, int rotation, int fps, boolean audio) {
        try {
            socket = new Socket();
            socket.setTcpNoDelay(true);
            socket.setSendBufferSize(1024 * 1024);
            socket.connect(new InetSocketAddress(host, port), 6000);
            // 握手阶段给个超时，车机接了但不回 ACK 时不至于一直挂着
            socket.setSoTimeout(8000);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            writer = new PacketWriter(out);
            PacketReader reader = new PacketReader(in);

            sendHello(deviceName, width, height, dpi, rotation, fps, audio);

            Packet ack = reader.read();
            if (ack.type != CastProtocol.TYPE_HELLO_ACK) {
                close();
                return -1;
            }
            String payload = ack.text();
            if (CastProtocol.paramInt(payload, "ok", 0) != 1) {
                close();
                return -1;
            }
            open = true;
            // 车机告诉我们的画质上限，超出就按它缩小，不然车机解不动
            remoteMaxDim = CastProtocol.paramInt(payload, "maxdim", 0);
            remoteMaxFps = CastProtocol.paramInt(payload, "fps", 0);
            // 握手完成后进入长连接，读阻塞不能带超时
            socket.setSoTimeout(0);
            startWatchdog(reader);
            if (listener != null) {
                listener.onInfo("已连接车机，屏幕 " + CastProtocol.paramInt(payload, "w", 0)
                        + "x" + CastProtocol.paramInt(payload, "h", 0));
            }
            return CastProtocol.paramInt(payload, "w", 0);
        } catch (Exception e) {
            close();
            if (listener != null) {
                listener.onDisconnected("连接失败: " + e.getMessage());
            }
            return -1;
        }
    }

    /**
     * 重新握手：单应用投屏切换、屏幕旋转导致采集尺寸变化时调用。
     * TCP 连接不断，只告诉车机新尺寸，让它重建解码器。
     */
    public void sendHello(String deviceName, int width, int height, int dpi,
                          int rotation, int fps, boolean audio) {
        rotationQuadrant = ((rotation / 90) % 4 + 4) % 4;
        String hello = CastProtocol.encodeParams(
                new String[]{"name", "w", "h", "dpi", "rot", "fps", "audio", "v"},
                new Object[]{CastProtocol.safeName(deviceName), width, height, dpi,
                        rotationQuadrant, fps, audio ? CastProtocol.CODEC_AUDIO : "none",
                        CastProtocol.VERSION});
        try {
            if (writer != null) {
                writer.writeText(CastProtocol.TYPE_HELLO, hello);
            }
        } catch (IOException e) {
            open = false;
            if (listener != null) {
                listener.onDisconnected("重新握手失败: " + e.getMessage());
            }
        }
    }

    public void setRotationQuadrant(int quadrant) {
        this.rotationQuadrant = ((quadrant % 4) + 4) % 4;
    }

    private void startWatchdog(final PacketReader reader) {
        watchdog = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (open) {
                        Packet p = reader.read();
                        if (p.type == CastProtocol.TYPE_PING) {
                            continue;
                        }
                    }
                } catch (Exception ignored) {
                }
                if (open) {
                    open = false;
                    if (listener != null) {
                        listener.onDisconnected("车机端已断开");
                    }
                }
            }
        }, "carcast-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    public void sendVideoConfig(byte[] csd) {
        send(CastProtocol.TYPE_VIDEO_CSD, CastProtocol.FLAG_CONFIG, 0, 0, csd, 0, csd.length);
    }

    public void sendVideoFrame(byte[] data, int offset, int length, long ptsMs, boolean key) {
        send(CastProtocol.TYPE_VIDEO_FRAME, key ? CastProtocol.FLAG_KEYFRAME : 0, rotationQuadrant,
                ptsMs, data, offset, length);
    }

    public void sendAudioConfig(byte[] asc) {
        send(CastProtocol.TYPE_AUDIO_CSD, CastProtocol.FLAG_CONFIG, 0, 0, asc, 0, asc.length);
    }

    public void sendAudioFrame(byte[] data, int offset, int length, long ptsMs) {
        send(CastProtocol.TYPE_AUDIO_FRAME, 0, 0, ptsMs, data, offset, length);
    }

    private void send(int type, int flags, int rotation, long pts, byte[] data, int off, int len) {
        if (!open || writer == null) {
            return;
        }
        try {
            writer.write(type, flags, rotation, pts, data, off, len);
        } catch (IOException e) {
            open = false;
            if (listener != null) {
                listener.onDisconnected("发送失败: " + e.getMessage());
            }
        }
    }

    public void close() {
        open = false;
        try {
            if (writer != null && socket != null && !socket.isClosed()) {
                writer.write(CastProtocol.TYPE_BYE, 0, 0, 0, null, 0, 0);
            }
        } catch (Exception ignored) {
        }
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            socket = null;
        }
    }
}