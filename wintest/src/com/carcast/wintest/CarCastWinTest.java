package com.carcast.wintest;

import com.carcast.proto.CastProtocol;
import com.carcast.proto.CodecUtil;
import com.carcast.proto.Packet;
import com.carcast.proto.PacketReader;
import com.carcast.proto.PacketWriter;

import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * CarCast Windows 测试接收端。
 *
 * 用途：不依赖车机，直接在电脑上看手机投过来的画面，确认协议、编码、分辨率是否正常。
 * 解码交给 ffplay / ffmpeg（H.264 参考实现，兼容性最好），本程序只负责收包、拆包、喂流。
 *
 * 用法：
 *   java -jar CarCast-WinTest.jar                      图形界面
 *   java -jar CarCast-WinTest.jar --headless           无界面，控制台打日志（给脚本用）
 *   java -jar CarCast-WinTest.jar --verify             无界面 + 用 ffmpeg 解到 null，用来验证码流合法性
 *   可选：--port 27100  --ffplay "C:\ffmpeg\bin\ffplay.exe"
 */
public final class CarCastWinTest {

    public static void main(String[] args) {
        final Options opts = Options.parse(args);

        if (opts.headless || opts.verify) {
            runHeadless(opts);
            return;
        }

        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                new MainWindow(opts).setVisible(true);
            }
        });
    }

    // ---------------------------------------------------------------- 无界面模式

    private static void runHeadless(final Options opts) {
        final Receiver receiver = new Receiver(opts, new Receiver.Callback() {
            @Override
            public void log(String msg) {
                System.out.println("[" + now() + "] " + msg);
            }

            @Override
            public void stats(Stats s) {
                if (s.frames == 0) {
                    return;
                }
                System.out.println("STATS w=" + s.width + " h=" + s.height
                        + " frames=" + s.frames + " fps=" + s.fps
                        + " kbps=" + s.kbps + " bytes=" + s.bytes);
            }

            @Override
            public void peer(String name, String ip, boolean connected) {
                System.out.println((connected ? "CONNECTED " : "DISCONNECTED ") + name + " " + ip);
            }
        }, null);

        try {
            receiver.start();
            System.out.println("LISTENING " + opts.port + " mode=" + opts.mode());
            // 有客户端就等它断开，没有客户端最多等 60 秒
            receiver.awaitFirstDisconnect(60);
            Thread.sleep(1200L);
        } catch (Exception e) {
            System.out.println("ERROR " + e);
        } finally {
            receiver.stop();
            System.out.println("SUMMARY frames=" + receiver.frameCount()
                    + " bytes=" + receiver.byteCount());
            Player p = receiver.currentPlayer();
            if (p != null) {
                String tail = p.diagnosticTail();
                if (tail != null) {
                    System.out.println("--- 解码器输出 ---");
                    System.out.println(tail);
                }
            }
            System.out.println("DONE");
        }
        System.exit(0);
    }

    // ---------------------------------------------------------------- 静态工具

    static String now() {
        return new SimpleDateFormat("HH:mm:ss").format(new Date());
    }

    /**
     * 列出本机真正可用的局域网 IPv4。
     * 过滤掉 VPN / 虚拟机 / 蓝牙 / 未拿到地址的 169.254.*，否则手机上填了这些地址必然连不上。
     */
    static List<String> localIpv4() {
        List<String> out = new ArrayList<String>();
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface nif = ifs.nextElement();
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                String name = nif.getDisplayName() != null ? nif.getDisplayName() : nif.getName();
                String lower = name.toLowerCase();
                if (lower.contains("radmin") || lower.contains("vpn") || lower.contains("virtual")
                        || lower.contains("vmware") || lower.contains("virtualbox") || lower.contains("hyper-v")
                        || lower.contains("vethernet") || lower.contains("wsl") || lower.contains("tailscale")
                        || lower.contains("zerotier") || lower.contains("bluetooth") || name.contains("蓝牙")
                        || lower.startsWith("tap") || lower.startsWith("tun")) {
                    continue;
                }
                boolean wifi = lower.contains("wlan") || lower.contains("wi-fi")
                        || lower.contains("wireless") || name.contains("无线");
                boolean wired = name.contains("以太网") || lower.contains("ethernet");
                String tag = wifi ? " [Wi-Fi]" : (wired ? " [有线]" : "");
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) {
                        continue;
                    }
                    String ip = a.getHostAddress();
                    if (ip.startsWith("169.254.")) {
                        continue;
                    }
                    out.add(ip + " (" + name + ")" + tag);
                }
            }
        } catch (Exception ignored) {
        }
        if (out.isEmpty()) {
            out.add("未发现可用局域网地址（检查网线/Wi-Fi 是否真的连上了路由）");
        }
        return out;
    }

    // ---------------------------------------------------------------- 参数

    static final class Options {
        int port = CastProtocol.DEFAULT_PORT;
        boolean headless;
        boolean verify;
        String ffplay;
        String ffmpeg;

        /** 本机愿意解的最大分辨率（最长边，0=不限）和帧率，握手时告诉发送端 */
        int maxDim = 1280;
        int maxFps = 30;

        static Options parse(String[] args) {
            Options o = new Options();
            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                if ("--headless".equals(a)) {
                    o.headless = true;
                } else if ("--verify".equals(a)) {
                    o.verify = true;
                } else if ("--port".equals(a) && i + 1 < args.length) {
                    o.port = Integer.parseInt(args[++i]);
                } else if ("--ffplay".equals(a) && i + 1 < args.length) {
                    o.ffplay = args[++i];
                } else if ("--ffmpeg".equals(a) && i + 1 < args.length) {
                    o.ffmpeg = args[++i];
                } else if ("--maxdim".equals(a) && i + 1 < args.length) {
                    o.maxDim = Integer.parseInt(args[++i]);
                } else if ("--maxfps".equals(a) && i + 1 < args.length) {
                    o.maxFps = Integer.parseInt(args[++i]);
                }
            }
            return o;
        }

        String mode() {
            if (verify) {
                return "verify";
            }
            return headless ? "headless" : "gui";
        }
    }

    // ---------------------------------------------------------------- 统计

    static final class Stats {
        int width;
        int height;
        long frames;
        long bytes;
        double fps;
        double kbps;
    }

    // ---------------------------------------------------------------- 播放器抽象

    interface Player {
        void start(int width, int height) throws IOException;

        void frame(byte[] data, int off, int len, boolean key, byte[] sps, byte[] pps) throws IOException;

        void stop();

        String diagnosticTail();
    }

    /** 用 ffplay 弹窗显示 */
    static final class FfplayPlayer implements Player {
        private final String exe;
        private Process process;
        private OutputStream stdin;
        private int width;

        FfplayPlayer(String exe) {
            this.exe = exe;
        }

        @Override
        public void start(int w, int h) throws IOException {
            stop();
            int maxDim = 720;
            double scale = Math.min(1.0, maxDim / (double) Math.max(w, h));
            int winW = Math.max(240, (int) (w * scale));
            int winH = Math.max(240, (int) (h * scale));

            List<String> cmd = new ArrayList<String>();
            cmd.add(exe);
            Collections.addAll(cmd, "-hide_banner", "-loglevel", "error",
                    "-fflags", "nobuffer", "-flags", "low_delay", "-framedrop",
                    "-probesize", "32", "-analyzeduration", "0",
                    "-f", "h264", "-i", "pipe:0",
                    "-window_title", "CarCast 测试画面 " + w + "x" + h,
                    "-x", String.valueOf(winW), "-y", String.valueOf(winH));
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            process = pb.start();
            stdin = new BufferedOutputStream(process.getOutputStream(), 512 * 1024);
            width = w;
        }

        @Override
        public void frame(byte[] data, int off, int len, boolean key, byte[] sps, byte[] pps) throws IOException {
            if (stdin == null) {
                return;
            }
            try {
                if (key && sps != null && pps != null) {
                    stdin.write(new byte[]{0, 0, 0, 1});
                    stdin.write(sps);
                    stdin.write(new byte[]{0, 0, 0, 1});
                    stdin.write(pps);
                }
                stdin.write(data, off, len);
                stdin.flush();
            } catch (IOException e) {
                // ffplay 关了就别再喂，避免刷屏
                stop();
            }
        }

        @Override
        public void stop() {
            try {
                if (stdin != null) {
                    stdin.close();
                }
            } catch (Exception ignored) {
            }
            if (process != null) {
                process.destroy();
                process = null;
            }
            stdin = null;
        }

        @Override
        public String diagnosticTail() {
            return null;
        }
    }

    /** 用 ffmpeg 解到 null，验证码流合法性（不弹窗，适合自动化测试） */
    static final class VerifyPlayer implements Player {
        private final String exe;
        private final Path logFile;
        private Process process;
        private OutputStream stdin;

        VerifyPlayer(String exe, Path logFile) {
            this.exe = exe;
            this.logFile = logFile;
        }

        @Override
        public void start(int w, int h) throws IOException {
            stop();
            List<String> cmd = new ArrayList<String>();
            cmd.add(exe);
            Collections.addAll(cmd, "-hide_banner", "-loglevel", "warning",
                    "-f", "h264", "-i", "pipe:0",
                    "-f", "null", "-");
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
            process = pb.start();
            stdin = new BufferedOutputStream(process.getOutputStream(), 512 * 1024);
        }

        @Override
        public void frame(byte[] data, int off, int len, boolean key, byte[] sps, byte[] pps) throws IOException {
            if (stdin == null) {
                return;
            }
            try {
                if (key && sps != null && pps != null) {
                    stdin.write(new byte[]{0, 0, 0, 1});
                    stdin.write(sps);
                    stdin.write(new byte[]{0, 0, 0, 1});
                    stdin.write(pps);
                }
                stdin.write(data, off, len);
                stdin.flush();
            } catch (IOException e) {
                stop();
            }
        }

        @Override
        public void stop() {
            try {
                if (stdin != null) {
                    stdin.close();
                }
            } catch (Exception ignored) {
            }
            if (process != null) {
                try {
                    process.waitFor(5, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
                process = null;
            }
            stdin = null;
        }

        @Override
        public String diagnosticTail() {
            try {
                if (!Files.exists(logFile)) {
                    return "(无输出)";
                }
                String s = new String(Files.readAllBytes(logFile), StandardCharsets.UTF_8);
                if (s.length() > 3000) {
                    s = s.substring(s.length() - 3000);
                }
                return s.trim();
            } catch (Exception e) {
                return "(读取解码日志失败: " + e + ")";
            }
        }
    }

    /** 没有 ffmpeg 时退化成把裸码流存盘 */
    static final class DumpPlayer implements Player {
        private final Path out;
        private OutputStream os;

        DumpPlayer(Path out) {
            this.out = out;
        }

        @Override
        public void start(int w, int h) throws IOException {
            stop();
            os = new BufferedOutputStream(Files.newOutputStream(out), 512 * 1024);
        }

        @Override
        public void frame(byte[] data, int off, int len, boolean key, byte[] sps, byte[] pps) throws IOException {
            if (os == null) {
                return;
            }
            os.write(data, off, len);
        }

        @Override
        public void stop() {
            try {
                if (os != null) {
                    os.flush();
                    os.close();
                }
            } catch (Exception ignored) {
            }
            os = null;
        }

        @Override
        public String diagnosticTail() {
            return "已把裸 H.264 码流写入 " + out + "，可用 ffplay/播放器打开";
        }
    }

    /** 解码出来的画面回调给界面 */
    interface FrameSink {
        void onVideoFrame(java.awt.image.BufferedImage img);
    }

    /** 用 ffmpeg 解码成 bgr24 裸帧，直接画在窗口里，不需要额外的播放器窗口 */
    static final class EmbeddedPlayer implements Player {
        private final String exe;
        private final FrameSink sink;
        private Process process;
        private OutputStream stdin;
        private volatile boolean alive;
        private volatile int outW;
        private volatile int outH;

        EmbeddedPlayer(String exe, FrameSink sink) {
            this.exe = exe;
            this.sink = sink;
        }

        @Override
        public void start(int w, int h) throws IOException {
            stop();
            // 解码分辨率不必等于投屏分辨率，缩小到 640 以内既省 CPU 又够看清
            double scale = Math.min(1.0, 640.0 / Math.max(w, h));
            outW = Math.max(2, ((int) (w * scale)) & ~1);
            outH = Math.max(2, ((int) (h * scale)) & ~1);

            List<String> cmd = new ArrayList<String>();
            cmd.add(exe);
            Collections.addAll(cmd, "-hide_banner", "-loglevel", "error",
                    "-probesize", "32", "-analyzeduration", "0",
                    "-f", "h264", "-i", "pipe:0",
                    "-vf", "scale=" + outW + ":" + outH,
                    "-pix_fmt", "bgr24", "-f", "rawvideo", "pipe:1");
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            process = pb.start();
            stdin = new BufferedOutputStream(process.getOutputStream(), 512 * 1024);
            alive = true;

            final InputStream frames = new BufferedInputStream(process.getInputStream(), 1024 * 1024);
            final int frameSize = outW * outH * 3;
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    byte[] buf = new byte[frameSize];
                    try {
                        while (alive) {
                            int off = 0;
                            while (off < frameSize) {
                                int n = frames.read(buf, off, frameSize - off);
                                if (n < 0) {
                                    return;
                                }
                                off += n;
                            }
                            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(
                                    outW, outH, java.awt.image.BufferedImage.TYPE_3BYTE_BGR);
                            byte[] target = ((java.awt.image.DataBufferByte)
                                    img.getRaster().getDataBuffer()).getData();
                            System.arraycopy(buf, 0, target, 0, frameSize);
                            if (sink != null) {
                                sink.onVideoFrame(img);
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
            }, "carcast-decoder");
            reader.setDaemon(true);
            reader.start();
        }

        @Override
        public void frame(byte[] data, int off, int len, boolean key, byte[] sps, byte[] pps) throws IOException {
            if (stdin == null) {
                return;
            }
            try {
                if (key && sps != null && pps != null) {
                    stdin.write(new byte[]{0, 0, 0, 1});
                    stdin.write(sps);
                    stdin.write(new byte[]{0, 0, 0, 1});
                    stdin.write(pps);
                }
                stdin.write(data, off, len);
                stdin.flush();
            } catch (IOException e) {
                stop();
            }
        }

        @Override
        public void stop() {
            alive = false;
            try {
                if (stdin != null) {
                    stdin.close();
                }
            } catch (Exception ignored) {
            }
            if (process != null) {
                process.destroy();
                process = null;
            }
            stdin = null;
        }

        @Override
        public String diagnosticTail() {
            return null;
        }
    }

    /** 画画面的面板 */
    static final class VideoPanel extends JPanel {
        private volatile java.awt.image.BufferedImage image;

        VideoPanel() {
            setBackground(java.awt.Color.BLACK);
            setPreferredSize(new Dimension(420, 560));
        }

        void setImage(java.awt.image.BufferedImage img) {
            image = img;
            repaint();
        }

        void clear() {
            image = null;
            repaint();
        }

        @Override
        protected void paintComponent(java.awt.Graphics g) {
            super.paintComponent(g);
            java.awt.image.BufferedImage img = image;
            int pw = getWidth();
            int ph = getHeight();
            if (img == null) {
                g.setColor(java.awt.Color.GRAY);
                g.drawString("等待手机投屏…", 16, 26);
                return;
            }
            double s = Math.min(pw / (double) img.getWidth(), ph / (double) img.getHeight());
            int dw = Math.max(1, (int) (img.getWidth() * s));
            int dh = Math.max(1, (int) (img.getHeight() * s));
            g.drawImage(img, (pw - dw) / 2, (ph - dh) / 2, dw, dh, null);
        }
    }

    // ---------------------------------------------------------------- 接收端核心

    /**
     * 定时往局域网广播自己的存在，和安卓接收端同一套格式：
     * CARCAST2|名字|端口|宽|高
     * 手机端（尤其是 iOS 扩展拿不到共享配置时）靠这个自动找到电脑。
     */
    static final class Beacon {
        private final int port;
        private final int width;
        private final int height;
        private volatile boolean running;
        private Thread thread;

        Beacon(int port, int width, int height) {
            this.port = port;
            this.width = width;
            this.height = height;
        }

        void start() {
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
                String msg = CastProtocol.BEACON_PREFIX + "|CarCast WinTest|" + port
                        + "|" + width + "|" + height;
                byte[] data = msg.getBytes(StandardCharsets.UTF_8);
                while (running) {
                    for (InetAddress addr : broadcastAddresses()) {
                        try {
                            socket.send(new DatagramPacket(data, data.length, addr,
                                    CastProtocol.DISCOVERY_PORT));
                        } catch (Exception ignored) {
                        }
                    }
                    try {
                        Thread.sleep(1500L);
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

        void stop() {
            running = false;
            if (thread != null) {
                thread.interrupt();
                thread = null;
            }
        }

        private static List<InetAddress> broadcastAddresses() {
            List<InetAddress> out = new ArrayList<InetAddress>();
            try {
                out.add(InetAddress.getByName("255.255.255.255"));
            } catch (Exception ignored) {
            }
            try {
                Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
                while (ifs != null && ifs.hasMoreElements()) {
                    NetworkInterface nif = ifs.nextElement();
                    if (!nif.isUp() || nif.isLoopback()) {
                        continue;
                    }
                    for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                        InetAddress b = ia.getBroadcast();
                        if (b != null && b instanceof Inet4Address) {
                            out.add(b);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            return out;
        }
    }

    static final class Receiver {

        interface Callback {
            void log(String msg);

            void stats(Stats s);

            void peer(String name, String ip, boolean connected);
        }

        private final Options opts;
        private final Callback cb;
        private final FrameSink sink;
        private final AtomicLong frames = new AtomicLong();
        private final AtomicLong bytes = new AtomicLong();
        private final CountDownLatch firstDisconnect = new CountDownLatch(1);

        private volatile boolean running;
        private ServerSocket server;
        private Beacon beacon;
        private volatile Socket client;
        private volatile Player player;
        private volatile int playerWidth;
        private volatile int playerHeight;
        private volatile byte[] sps;
        private volatile byte[] pps;
        private volatile int width;
        private volatile int height;
        private long lastFrames;
        private long lastBytes;

        Receiver(Options opts, Callback cb, FrameSink sink) {
            this.opts = opts;
            this.cb = cb;
            this.sink = sink;
        }

        void start() throws IOException {
            running = true;
            server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new java.net.InetSocketAddress(opts.port));
            Thread accept = new Thread(new Runnable() {
                @Override
                public void run() {
                    acceptLoop();
                }
            }, "carcast-accept");
            accept.setDaemon(true);
            accept.start();

            Thread stats = new Thread(new Runnable() {
                @Override
                public void run() {
                    statsLoop();
                }
            }, "carcast-stats");
            stats.setDaemon(true);
            stats.start();

            cb.log("已开始监听端口 " + opts.port + "，模式 " + opts.mode());
            for (String ip : localIpv4()) {
                cb.log("手机端请填：" + ip);
            }
            beacon = new Beacon(opts.port, 1920, 1080);
            beacon.start();
            cb.log("已在局域网广播（端口 " + CastProtocol.DISCOVERY_PORT + "），手机端可自动发现");
        }

        void stop() {
            running = false;
            if (beacon != null) {
                beacon.stop();
                beacon = null;
            }
            closeQuietly(client);
            Player p = player;
            if (p != null) {
                p.stop();
            }
            try {
                if (server != null) {
                    server.close();
                }
            } catch (Exception ignored) {
            }
        }

        long frameCount() {
            return frames.get();
        }

        long byteCount() {
            return bytes.get();
        }

        Player currentPlayer() {
            return player;
        }

        void awaitFirstDisconnect(int seconds) throws InterruptedException {
            firstDisconnect.await(seconds, TimeUnit.SECONDS);
        }

        private void acceptLoop() {
            while (running) {
                Socket s;
                try {
                    s = server.accept();
                } catch (IOException e) {
                    if (running) {
                        cb.log("accept 失败：" + e.getMessage());
                    }
                    return;
                }
                Socket old = client;
                if (old != null && !old.isClosed()) {
                    cb.log("新连接到达，断开旧连接");
                    closeQuietly(old);
                }
                client = s;
                final Socket socket = s;
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        handle(socket);
                    }
                }, "carcast-client");
                t.setDaemon(true);
                t.start();
            }
        }

        private void handle(Socket socket) {
            String ip = socket.getInetAddress() == null ? "?" : socket.getInetAddress().getHostAddress();
            try {
                socket.setTcpNoDelay(true);
                InputStream in = new BufferedInputStream(socket.getInputStream(), 512 * 1024);
                PacketReader reader = new PacketReader(in);
                PacketWriter writer = new PacketWriter(socket.getOutputStream());
                cb.log("客户端接入 " + ip);

                while (running && !socket.isClosed()) {
                    Packet p;
                    try {
                        p = reader.read();
                    } catch (EOFException e) {
                        break;
                    } catch (IOException e) {
                        cb.log("读取中断：" + e.getMessage());
                        break;
                    }
                    switch (p.type) {
                        case CastProtocol.TYPE_HELLO: {
                            String payload = p.text();
                            String name = CastProtocol.safeName(CastProtocol.param(payload, "name", "手机"));
                            width = CastProtocol.paramInt(payload, "w", 0);
                            height = CastProtocol.paramInt(payload, "h", 0);
                            int rot = CastProtocol.paramInt(payload, "rot", 0);
                            int fps = CastProtocol.paramInt(payload, "fps", 0);
                            String ack = CastProtocol.encodeParams(
                                    new String[]{"ok", "w", "h", "port", "v", "maxdim", "fps"},
                                    new Object[]{1, 1280, 720, opts.port, CastProtocol.VERSION,
                                            opts.maxDim, opts.maxFps});
                            writer.writeText(CastProtocol.TYPE_HELLO_ACK, ack);
                            cb.peer(name, ip, true);
                            cb.log("握手成功：" + name + " " + width + "x" + height
                                    + " rot=" + rot + (fps > 0 ? " fps=" + fps : ""));
                            ensurePlayer();
                            break;
                        }
                        case CastProtocol.TYPE_VIDEO_CSD: {
                            byte[][] csd = CodecUtil.unpackVideoCsd(p.payload, p.offset, p.length);
                            if (csd != null && csd[0] != null && csd[1] != null) {
                                sps = csd[0];
                                pps = csd[1];
                                cb.log("收到视频参数：SPS " + sps.length + " 字节 / PPS " + pps.length + " 字节");
                            }
                            ensurePlayer();
                            break;
                        }
                        case CastProtocol.TYPE_VIDEO_FRAME: {
                            ensurePlayer();
                            boolean key = (p.flags & CastProtocol.FLAG_KEYFRAME) != 0;
                            Player pl = player;
                            if (pl != null) {
                                pl.frame(p.payload, p.offset, p.length, key, sps, pps);
                            }
                            frames.incrementAndGet();
                            bytes.addAndGet(p.length);
                            break;
                        }
                        case CastProtocol.TYPE_PING: {
                            writer.writeText(CastProtocol.TYPE_PING, "pong");
                            break;
                        }
                        case CastProtocol.TYPE_BYE: {
                            cb.log("对端主动结束");
                            break;
                        }
                        default:
                            break;
                    }
                }
            } catch (Exception e) {
                cb.log("连接异常：" + e);
            } finally {
                closeQuietly(socket);
                if (client == socket) {
                    client = null;
                }
                cb.peer("", ip, false);
                cb.log("客户端断开 " + ip);
                firstDisconnect.countDown();
            }
        }

        private void ensurePlayer() {
            int w = width > 0 ? width : 720;
            int h = height > 0 ? height : 1280;
            Player p = player;
            if (p != null && (playerWidth == w && playerHeight == h)) {
                return;
            }
            if (p != null) {
                p.stop();
            }
            Player next;
            String ffmpeg = resolveFfmpeg();
            if (opts.verify) {
                if (ffmpeg != null) {
                    next = new VerifyPlayer(ffmpeg, Paths.get("carcast-decode.log"));
                } else {
                    next = new DumpPlayer(Paths.get("carcast-raw.h264"));
                    cb.log("找不到 ffmpeg，无法做解码校验，改为存盘");
                }
            } else if (ffmpeg != null && sink != null) {
                next = new EmbeddedPlayer(ffmpeg, sink);
                cb.log("使用内嵌解码（" + ffmpeg + "）");
            } else {
                String ffplay = resolveFfplay();
                if (ffplay != null) {
                    next = new FfplayPlayer(ffplay);
                    cb.log("使用 ffplay 外部窗口：" + ffplay);
                } else {
                    next = new DumpPlayer(Paths.get("carcast-raw.h264"));
                    cb.log("没找到 ffmpeg / ffplay，改为把裸码流存到 carcast-raw.h264");
                }
            }
            try {
                next.start(w, h);
                player = next;
                playerWidth = w;
                playerHeight = h;
            } catch (IOException e) {
                cb.log("启动播放器失败：" + e.getMessage());
            }
        }

        private String resolveFfplay() {
            if (opts.ffplay != null && new File(opts.ffplay).isFile()) {
                return opts.ffplay;
            }
            String env = System.getenv("CARCAST_FFPLAY");
            if (env != null && new File(env).isFile()) {
                return env;
            }
            String[] candidates = {
                    "ffmpeg\\bin\\ffplay.exe",
                    "C:\\AndroidDev\\ffmpeg\\bin\\ffplay.exe",
                    "C:\\ffmpeg\\bin\\ffplay.exe",
                    "C:\\Program Files\\ffmpeg\\bin\\ffplay.exe"
            };
            for (String c : candidates) {
                if (new File(c).isFile()) {
                    return c;
                }
            }
            // PATH 里找
            String path = System.getenv("PATH");
            if (path != null) {
                for (String dir : path.split(";")) {
                    File f = new File(dir, "ffplay.exe");
                    if (f.isFile()) {
                        return f.getAbsolutePath();
                    }
                }
            }
            return null;
        }

        private String resolveFfmpeg() {
            if (opts.ffmpeg != null && new File(opts.ffmpeg).isFile()) {
                return opts.ffmpeg;
            }
            String path = System.getenv("PATH");
            if (path != null) {
                for (String dir : path.split(";")) {
                    File f = new File(dir, "ffmpeg.exe");
                    if (f.isFile()) {
                        return f.getAbsolutePath();
                    }
                }
            }
            String[] candidates = {
                    "ffmpeg\\bin\\ffmpeg.exe",
                    "C:\\AndroidDev\\ffmpeg\\bin\\ffmpeg.exe",
                    "C:\\ffmpeg\\bin\\ffmpeg.exe",
                    "C:\\Program Files\\ffmpeg\\bin\\ffmpeg.exe"
            };
            for (String c : candidates) {
                File f = new File(c);
                if (f.isFile()) {
                    return f.getAbsolutePath();
                }
            }
            return null;
        }

        private void statsLoop() {
            while (running) {
                try {
                    Thread.sleep(1000L);
                } catch (InterruptedException e) {
                    return;
                }
                long f = frames.get();
                long b = bytes.get();
                Stats s = new Stats();
                s.width = width;
                s.height = height;
                s.frames = f;
                s.bytes = b;
                s.fps = f - lastFrames;
                s.kbps = (b - lastBytes) * 8.0 / 1000.0;
                lastFrames = f;
                lastBytes = b;
                cb.stats(s);
            }
        }
    }

    static void closeQuietly(Socket s) {
        try {
            if (s != null) {
                s.close();
            }
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- 图形界面

    static final class MainWindow extends JFrame {
        private final Options opts;
        private final JLabel statusLabel = new JLabel("未开始");
        private final JLabel ipLabel = new JLabel();
        private final JTextArea logArea = new JTextArea();
        private final JTextField portField = new JTextField(String.valueOf(CastProtocol.DEFAULT_PORT), 6);
        private final JButton startBtn = new JButton("开始监听");
        private final JButton stopBtn = new JButton("停止");
        private final JButton chooseBtn = new JButton("选 ffmpeg/ffplay");
        private final VideoPanel videoPanel = new VideoPanel();
        private final javax.swing.JComboBox<String> resBox =
                new javax.swing.JComboBox<String>(new String[]{"480P", "720P", "1080P", "原始"});
        private final javax.swing.JComboBox<String> fpsBox =
                new javax.swing.JComboBox<String>(new String[]{"15", "24", "30", "60"});
        private static final int[] RES_VALUES = {854, 1280, 1920, 0};
        private static final int[] FPS_VALUES = {15, 24, 30, 60};
        private Receiver receiver;

        MainWindow(final Options opts) {
            super("CarCast 测试接收端 (Windows)");
            this.opts = opts;
            setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
            setSize(1100, 640);
            setLocationRelativeTo(null);

            JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
            top.add(new JLabel("端口"));
            top.add(portField);
            top.add(startBtn);
            top.add(stopBtn);
            top.add(chooseBtn);
            top.add(new JLabel("|"));
            top.add(ipLabel);
            top.add(new JLabel("   要求手机推"));
            top.add(resBox);
            top.add(fpsBox);
            resBox.setSelectedItem("720P");
            fpsBox.setSelectedItem("30");

            logArea.setEditable(false);
            logArea.setFont(new Font("Consolas", Font.PLAIN, 13));

            JLabel hint = new JLabel(" 手机端填本机 IP 投屏；左侧直接显示画面，右侧是日志与实时码率");
            hint.setBorder(new EmptyBorder(4, 6, 2, 6));
            statusLabel.setBorder(new EmptyBorder(2, 8, 6, 8));

            JPanel south = new JPanel();
            south.setLayout(new javax.swing.BoxLayout(south, javax.swing.BoxLayout.Y_AXIS));
            statusLabel.setAlignmentX(0f);
            hint.setAlignmentX(0f);
            south.add(statusLabel);
            south.add(hint);

            javax.swing.JSplitPane split = new javax.swing.JSplitPane(
                    javax.swing.JSplitPane.HORIZONTAL_SPLIT,
                    videoPanel,
                    new JScrollPane(logArea));
            split.setResizeWeight(0.45);
            split.setDividerLocation(460);

            setLayout(new BorderLayout());
            add(top, BorderLayout.NORTH);
            add(split, BorderLayout.CENTER);
            add(south, BorderLayout.SOUTH);

            ipLabel.setText("本机 IP：" + String.join(" / ", localIpv4()));
            stopBtn.setEnabled(false);

            startBtn.addActionListener(e -> startReceiver());
            stopBtn.addActionListener(e -> stopReceiver());
            chooseBtn.addActionListener(e -> chooseFfplay());

            addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    stopReceiver();
                }
            });
        }

        private void chooseFfplay() {
            JFileChooser fc = new JFileChooser();
            fc.setDialogTitle("选择 ffmpeg.exe（推荐）或 ffplay.exe");
            if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                String path = fc.getSelectedFile().getAbsolutePath();
                if (path.toLowerCase().contains("ffmpeg")) {
                    opts.ffmpeg = path;
                } else {
                    opts.ffplay = path;
                }
                append("已指定：" + path + "（重新点开始监听生效）");
            }
        }

        private void startReceiver() {
            try {
                opts.port = Integer.parseInt(portField.getText().trim());
            } catch (Exception e) {
                append("端口不合法");
                return;
            }
            opts.maxDim = RES_VALUES[Math.max(0, resBox.getSelectedIndex())];
            opts.maxFps = FPS_VALUES[Math.max(0, fpsBox.getSelectedIndex())];
            append("已要求手机端推 " + resBox.getSelectedItem() + " / "
                    + fpsBox.getSelectedItem() + " 帧");
            receiver = new Receiver(opts, new Receiver.Callback() {
                @Override
                public void log(String msg) {
                    SwingUtilities.invokeLater(() -> append(msg));
                }

                @Override
                public void stats(Stats s) {
                    SwingUtilities.invokeLater(() -> statusLabel.setText(
                            "分辨率 " + s.width + "x" + s.height
                                    + "   累计帧 " + s.frames
                                    + "   实时 " + (int) s.fps + " fps"
                                    + "   " + (int) s.kbps + " kbps"));
                }

                @Override
                public void peer(String name, String ip, boolean connected) {
                    SwingUtilities.invokeLater(() -> setTitle(connected
                            ? "CarCast 测试接收端 — 投屏中：" + name + " (" + ip + ")"
                            : "CarCast 测试接收端 (Windows)"));
                }
            }, videoPanel::setImage);
            try {
                receiver.start();
                startBtn.setEnabled(false);
                stopBtn.setEnabled(true);
            } catch (Exception e) {
                append("启动失败：" + e.getMessage() + "（端口可能被占用）");
            }
        }

        private void stopReceiver() {
            if (receiver != null) {
                receiver.stop();
                receiver = null;
            }
            startBtn.setEnabled(true);
            stopBtn.setEnabled(false);
            statusLabel.setText("已停止");
            videoPanel.clear();
            append("已停止监听");
        }

        private void append(String msg) {
            logArea.append("[" + now() + "] " + msg + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        }
    }
}