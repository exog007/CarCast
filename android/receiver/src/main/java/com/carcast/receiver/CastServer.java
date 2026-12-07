package com.carcast.receiver;

import android.graphics.Point;
import android.view.Surface;

import com.carcast.proto.CastProtocol;
import com.carcast.proto.CodecUtil;
import com.carcast.proto.Packet;
import com.carcast.proto.PacketReader;
import com.carcast.proto.PacketWriter;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * 车机端接收服务：监听 TCP，解析投屏协议，驱动解码与音频输出。
 */
public final class CastServer {

    public interface Listener {
        void onStatus(String text);

        void onClientChanged(String name, String ip, boolean connected);

        void onVideoSize(int width, int height);

        void onPeerRotation(int quadrant);

        void onStat(String text);
    }

    private final int port;
    private final Listener listener;

    private volatile boolean running;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private Thread clientThread;
    private volatile Socket clientSocket;

    private volatile Surface surface;
    private VideoDecoder videoDecoder;
    private AudioPlayer audioPlayer;

    private Point screenSize = new Point(1920, 720);
    private volatile int currentRotation;

    public CastServer(Listener listener) {
        this.listener = listener;
        this.port = CastProtocol.DEFAULT_PORT;
    }

    public void setScreenSize(int w, int h) {
        if (w > 0 && h > 0) {
            screenSize = new Point(w, h);
        }
    }

    public void setSurface(Surface s) {
        this.surface = s;
        VideoDecoder d = videoDecoder;
        if (d != null) {
            d.setSurface(s);
        }
    }

    public void setRotationQuadrant(int q) {
        currentRotation = q;
        VideoDecoder d = videoDecoder;
        if (d != null) {
            d.setRotationQuadrant(q);
        }
    }

    public void setAudioMuted(boolean muted) {
        AudioPlayer p = audioPlayer;
        if (p != null) {
            p.setMuted(muted);
        }
    }

    private int dWidth;
    private int dHeight;

    public void start() {
        if (running) {
            return;
        }
        running = true;
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "carcast-accept");
        acceptThread.start();
    }

    private void acceptLoop() {
        try {
            serverSocket = new ServerSocket();
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new InetSocketAddress(port));
            status("监听端口 " + port + "，等待手机连接…");
        } catch (IOException e) {
            status("端口 " + port + " 绑定失败: " + e.getMessage());
            running = false;
            return;
        }
        while (running) {
            try {
                Socket s = serverSocket.accept();
                s.setTcpNoDelay(true);
                s.setReceiveBufferSize(1024 * 1024);
                // 只允许一路投屏，新连接顶掉旧连接
                closeClient();
                clientSocket = s;
                clientThread = new Thread(new ClientSession(s), "carcast-client");
                clientThread.start();
            } catch (IOException e) {
                if (running) {
                    try {
                        Thread.sleep(300);
                    } catch (InterruptedException ignored) {
                    }
                }
            }
        }
    }

    private final class ClientSession implements Runnable {

        private final Socket socket;
        private String peerName = "手机";
        private String peerIp = "";

        ClientSession(Socket socket) {
            this.socket = socket;
        }

        @Override
        public void run() {
            peerIp = socket.getInetAddress() == null ? "" : socket.getInetAddress().getHostAddress();
            VideoDecoder decoder = new VideoDecoder(new VideoDecoder.Listener() {
                @Override
                public void onVideoSize(int width, int height) {
                    if (listener != null) {
                        listener.onVideoSize(width, height);
                    }
                }

                @Override
                public void onDecoderMessage(String msg) {
                    status(msg);
                }
            });
            decoder.setSurface(surface);
            videoDecoder = decoder;
            AudioPlayer player = new AudioPlayer();
            audioPlayer = player;

            try {
                InputStream in = socket.getInputStream();
                OutputStream out = socket.getOutputStream();
                PacketReader reader = new PacketReader(in);
                PacketWriter writer = new PacketWriter(out);

                status("已连接 " + peerIp + "，等待握手…");

                while (running && !socket.isClosed()) {
                    Packet p = reader.read();
                    switch (p.type) {
                        case CastProtocol.TYPE_HELLO: {
                            String payload = p.text();
                            peerName = CastProtocol.safeName(CastProtocol.param(payload, "name", "手机"));
                            int w = CastProtocol.paramInt(payload, "w", 0);
                            int h = CastProtocol.paramInt(payload, "h", 0);
                            int rot = CastProtocol.paramInt(payload, "rot", 0);
                            dWidth = w;
                            dHeight = h;
                            decoder.setDeclaredSize(w, h, rot);
                            String ack = CastProtocol.encodeParams(
                                    new String[]{"ok", "w", "h", "port", "v", "maxdim", "fps"},
                                    new Object[]{1, screenSize.x, screenSize.y, port,
                                            CastProtocol.VERSION, maxDim, maxFps});
                            writer.writeText(CastProtocol.TYPE_HELLO_ACK, ack);
                            if (listener != null) {
                                listener.onClientChanged(peerName, peerIp, true);
                                listener.onPeerRotation(rot);
                            }
                            status("投屏中：" + peerName + " " + w + "x" + h);
                            break;
                        }
                        case CastProtocol.TYPE_VIDEO_CSD: {
                            byte[][] csd = CodecUtil.unpackVideoCsd(p.payload, p.offset, p.length);
                            if (csd != null && csd[0] != null) {
                                decoder.setCodecConfig(csd[0], csd[1]);
                            }
                            break;
                        }
                        case CastProtocol.TYPE_VIDEO_FRAME: {
                            if (p.rotation != currentRotation && listener != null && autoRotate) {
                                listener.onPeerRotation(p.rotation);
                            }
                            decoder.decode(p.payload, p.offset, p.length, p.ptsMs);
                            break;
                        }
                        case CastProtocol.TYPE_AUDIO_CSD: {
                            if (audioEnabled) {
                                player.setConfig(CodecUtil.copyOf(p.payload, p.offset, p.length));
                            }
                            break;
                        }
                        case CastProtocol.TYPE_AUDIO_FRAME: {
                            if (audioEnabled) {
                                player.feed(p.payload, p.offset, p.length, p.ptsMs);
                            }
                            break;
                        }
                        case CastProtocol.TYPE_PING: {
                            writer.write(CastProtocol.TYPE_PING, 0, 0, 0, null, 0, 0);
                            break;
                        }
                        case CastProtocol.TYPE_BYE: {
                            status("对方结束投屏");
                            throw new IOException("bye");
                        }
                        default:
                            break;
                    }
                }
            } catch (Exception e) {
                // 正常断开不刷错误
                if (running && clientSocket == socket) {
                    status("连接断开: " + e.getMessage());
                }
            } finally {
                if (listener != null) {
                    listener.onClientChanged(peerName, peerIp, false);
                }
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
                decoder.release();
                player.release();
                if (videoDecoder == decoder) {
                    videoDecoder = null;
                }
                if (audioPlayer == player) {
                    audioPlayer = null;
                }
            }
        }
    }

    private volatile boolean audioEnabled = true;
    private volatile boolean autoRotate = true;

    /** 本机愿意解的最大分辨率（最长边，0=不限）和帧率，握手时下发给发送端 */
    private volatile int maxDim = 1280;
    private volatile int maxFps = 30;

    public void setQuality(int maxDim, int maxFps) {
        this.maxDim = maxDim;
        this.maxFps = maxFps;
    }

    public void setAudioEnabled(boolean enabled) {
        audioEnabled = enabled;
    }

    public void setAutoRotate(boolean enabled) {
        autoRotate = enabled;
    }

    private void closeClient() {
        Socket s = clientSocket;
        clientSocket = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    public void stop() {
        running = false;
        closeClient();
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        VideoDecoder d = videoDecoder;
        if (d != null) {
            d.release();
        }
        AudioPlayer p = audioPlayer;
        if (p != null) {
            p.release();
        }
    }

    private void status(String text) {
        if (listener != null) {
            listener.onStatus(text);
        }
    }
}