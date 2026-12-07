package com.carcast.wintest;

import com.carcast.proto.CastProtocol;
import com.carcast.proto.CodecUtil;
import com.carcast.proto.Packet;
import com.carcast.proto.PacketReader;
import com.carcast.proto.PacketWriter;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * 假手机端：读一个 Annex-B 的 .h264 文件，按 CarCast 协议推给接收端。
 * 用来在没有真机的情况下验证接收端 / Windows 测试端是否工作。
 *
 * 用法：java -cp CarCast-WinTest.jar com.carcast.wintest.MockSender <file.h264> [host] [port] [w] [h]
 */
public final class MockSender {

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("用法: MockSender <file.h264> [host] [port] [w] [h]");
            return;
        }
        String file = args[0];
        String host = args.length > 1 ? args[1] : "127.0.0.1";
        int port = args.length > 2 ? Integer.parseInt(args[2]) : CastProtocol.DEFAULT_PORT;
        int width = args.length > 3 ? Integer.parseInt(args[3]) : 720;
        int height = args.length > 4 ? Integer.parseInt(args[4]) : 1280;

        byte[] data = Files.readAllBytes(Paths.get(file));
        List<byte[]> nals = splitAnnexB(data);
        byte[] sps = null;
        byte[] pps = null;
        for (byte[] nal : nals) {
            int type = nal[0] & 0x1F;
            if (type == 7) {
                sps = nal;
            } else if (type == 8) {
                pps = nal;
            }
        }
        System.out.println("NAL 总数=" + nals.size() + " SPS=" + (sps == null ? "无" : sps.length)
                + " PPS=" + (pps == null ? "无" : pps.length));
        if (sps == null || pps == null) {
            System.out.println("文件里没有 SPS/PPS，无法推流");
            return;
        }

        Socket socket = new Socket(host, port);
        socket.setTcpNoDelay(true);
        System.out.println("已连接 " + host + ":" + port);

        InputStream in = socket.getInputStream();
        PacketReader reader = new PacketReader(in);
        PacketWriter writer = new PacketWriter(socket.getOutputStream());

        String hello = CastProtocol.encodeParams(
                new String[]{"name", "w", "h", "rot", "fps", "codec"},
                new Object[]{"MockPhone", width, height, 0, 30, CastProtocol.CODEC_VIDEO});
        writer.writeText(CastProtocol.TYPE_HELLO, hello);

        socket.setSoTimeout(5000);
        try {
            Packet ack = reader.read();
            if (ack.type == CastProtocol.TYPE_HELLO_ACK) {
                System.out.println("收到 HELLO_ACK: " + ack.text());
            } else {
                System.out.println("意外的应答包 type=" + ack.type);
            }
        } catch (Exception e) {
            System.out.println("没等到 HELLO_ACK: " + e);
        }

        writer.write(CastProtocol.TYPE_VIDEO_CSD, CastProtocol.FLAG_CONFIG, 0, 0,
                CodecUtil.packVideoCsd(sps, pps), 0, CodecUtil.packVideoCsd(sps, pps).length);
        System.out.println("已发送视频参数");

        // 按 access unit 分组：遇 VCL NAL 收尾一帧
        List<byte[]> pending = new ArrayList<byte[]>();
        int sent = 0;
        long pts = 0;
        for (byte[] nal : nals) {
            int type = nal[0] & 0x1F;
            boolean vcl = type == 1 || type == 5;
            pending.add(nal);
            if (!vcl) {
                continue;
            }
            byte[] au = CodecUtil.joinNals(pending);
            pending.clear();
            int flags = (type == 5) ? CastProtocol.FLAG_KEYFRAME : 0;
            writer.write(CastProtocol.TYPE_VIDEO_FRAME, flags, 0, pts, au, 0, au.length);
            sent++;
            pts += 33;
            Thread.sleep(33L);
        }
        writer.writeText(CastProtocol.TYPE_BYE, "bye");
        socket.close();
        System.out.println("推送完成，共 " + sent + " 帧");
    }

    private static List<byte[]> splitAnnexB(byte[] d) {
        List<byte[]> out = new ArrayList<byte[]>();
        List<Integer> starts = new ArrayList<Integer>();
        for (int i = 0; i + 3 < d.length; i++) {
            if (d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1) {
                starts.add(i);
                i += 2;
            } else if (i + 4 < d.length && d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 0 && d[i + 3] == 1) {
                starts.add(i);
                i += 3;
            }
        }
        for (int k = 0; k < starts.size(); k++) {
            int sc = starts.get(k);
            int len = (d[sc + 2] == 1) ? 3 : 4;
            int from = sc + len;
            int to = (k + 1 < starts.size()) ? starts.get(k + 1) : d.length;
            if (to > from) {
                out.add(CodecUtil.copyOf(d, from, to - from));
            }
        }
        return out;
    }

    private MockSender() {
    }
}