import com.carcast.proto.CastProtocol;
import com.carcast.proto.CodecUtil;
import com.carcast.proto.Packet;
import com.carcast.proto.PacketReader;
import com.carcast.proto.PacketWriter;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * 协议层自测（纯 JVM 跑，不需要手机）：
 *   javac -d out tools/ProtocolSelfTest.java android/protocol/src/main/java/com/carcast/proto/*.java
 *   java -cp out ProtocolSelfTest
 */
public class ProtocolSelfTest {

    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        testPacketRoundTrip();
        testAvccToAnnexB();
        testAnnexBPassthrough();
        testCsdPackUnpack();
        testParamCodec();
        System.out.println("\n通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testPacketRoundTrip() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        PacketWriter writer = new PacketWriter(bos);
        byte[] payload = new byte[]{1, 2, 3, 4, 5};
        writer.write(CastProtocol.TYPE_VIDEO_FRAME, CastProtocol.FLAG_KEYFRAME, 1, 123456L, payload, 0, payload.length);

        PacketReader reader = new PacketReader(new ByteArrayInputStream(bos.toByteArray()));
        Packet p = reader.read();
        check("包类型", p.type == CastProtocol.TYPE_VIDEO_FRAME);
        check("关键帧标记", p.isKeyFrame());
        check("旋转", p.rotation == 1);
        check("时间戳", p.ptsMs == 123456L);
        check("载荷长度", p.length == 5 && p.payload[p.offset] == 1 && p.payload[p.offset + 4] == 5);
    }

    private static void testAvccToAnnexB() {
        // 两个 NAL：[00 00 00 02][AA BB] [00 00 00 03][CC DD EE]
        byte[] avcc = new byte[]{0, 0, 0, 2, (byte) 0xAA, (byte) 0xBB, 0, 0, 0, 3, (byte) 0xCC, (byte) 0xDD, (byte) 0xEE};
        List<byte[]> nals = CodecUtil.splitNals(avcc, 0, avcc.length);
        check("AVCC 拆出 2 个 NAL", nals.size() == 2);
        check("第 1 个 NAL 长度", nals.get(0).length == 2);
        check("第 2 个 NAL 长度", nals.get(1).length == 3);
        byte[] annex = CodecUtil.toAnnexB(avcc, 0, avcc.length);
        check("转 Annex-B 长度", annex.length == 13);
        check("Annex-B 起始码", annex[0] == 0 && annex[1] == 0 && annex[2] == 0 && annex[3] == 1);
    }

    private static void testAnnexBPassthrough() {
        byte[] annex = new byte[]{0, 0, 0, 1, 0x67, 0x42, 0, 0, 0, 1, 0x68, (byte) 0xCE};
        byte[] out = CodecUtil.toAnnexB(annex, 0, annex.length);
        check("Annex-B 原样返回", out.length == annex.length);
        List<byte[]> nals = CodecUtil.splitNals(annex, 0, annex.length);
        check("Annex-B 拆出 2 个 NAL", nals.size() == 2);
        byte[] stripped = CodecUtil.stripStartCode(annex);
        check("去起始码", stripped.length == 8 && stripped[0] == 0x67);
    }

    private static void testCsdPackUnpack() {
        byte[] sps = new byte[]{0x67, 0x42, 0x00, 0x1E};
        byte[] pps = new byte[]{0x68, (byte) 0xCE, 0x3C};
        byte[] packed = CodecUtil.packVideoCsd(sps, pps);
        check("CSD 包长度", packed.length == 4 + sps.length + pps.length);
        byte[][] out = CodecUtil.unpackVideoCsd(packed, 0, packed.length);
        check("解出 SPS", out != null && out[0].length == sps.length && out[0][0] == 0x67);
        check("解出 PPS", out != null && out[1].length == pps.length && out[1][0] == 0x68);
    }

    private static void testParamCodec() {
        String hello = CastProtocol.encodeParams(
                new String[]{"name", "w", "h", "audio"},
                new Object[]{"Xiaomi 14", 1080, 2400, "aac"});
        check("参数编码", hello.contains("name=Xiaomi 14"));
        check("参数读取字符串", "Xiaomi 14".equals(CastProtocol.param(hello, "name", "")));
        check("参数读取整数", CastProtocol.paramInt(hello, "h", 0) == 2400);
        check("参数缺省值", CastProtocol.paramInt(hello, "nope", 7) == 7);
        check("设备名过滤分隔符", CastProtocol.safeName("a|b;c").equals("a b c"));
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("[OK]   " + name);
        } else {
            failed++;
            System.out.println("[FAIL] " + name);
        }
    }
}