package com.carcast.proto;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * H.264 码流小工具：Annex-B（00 00 00 01 起始码）与 AVCC（4 字节长度前缀）互转、
 * CSD 打包解包。MediaCodec 编码器输出的格式因芯片而异，统一转成 Annex-B 再传输，
 * 解码侧兼容性最好。
 */
public final class CodecUtil {

    private static final byte[] START_CODE = {0, 0, 0, 1};

    private CodecUtil() {
    }

    /** 把一段码流切成 NAL 列表，自动识别 Annex-B / AVCC。返回的 NAL 不含起始码。 */
    public static List<byte[]> splitNals(byte[] data, int off, int len) {
        List<byte[]> out = new ArrayList<byte[]>();
        if (data == null || len <= 0) {
            return out;
        }
        int end = off + len;
        if (isAnnexB(data, off)) {
            int pos = off;
            while (pos < end) {
                // 找下一个起始码
                int sc = findStartCode(data, pos, end);
                if (sc < 0) {
                    break;
                }
                int nalStart = sc + startCodeLen(data, sc);
                int next = findStartCode(data, nalStart, end);
                int nalEnd = next < 0 ? end : next;
                if (nalEnd > nalStart) {
                    out.add(copyOf(data, nalStart, nalEnd - nalStart));
                }
                pos = nalEnd;
            }
        } else {
            int pos = off;
            while (pos + 4 <= end) {
                int n = ((data[pos] & 0xFF) << 24) | ((data[pos + 1] & 0xFF) << 16)
                        | ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
                pos += 4;
                if (n <= 0 || pos + n > end) {
                    break;
                }
                out.add(copyOf(data, pos, n));
                pos += n;
            }
        }
        return out;
    }

    /** 统一转成 Annex-B 形式 */
    public static byte[] toAnnexB(byte[] data, int off, int len) {
        if (data == null || len <= 0) {
            return new byte[0];
        }
        if (isAnnexB(data, off)) {
            return copyOf(data, off, len);
        }
        List<byte[]> nals = splitNals(data, off, len);
        return joinNals(nals);
    }

    /** 用起始码把多个 NAL 拼成 Annex-B */
    public static byte[] joinNals(List<byte[]> nals) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        for (byte[] nal : nals) {
            bos.write(START_CODE, 0, START_CODE.length);
            bos.write(nal, 0, nal.length);
        }
        return bos.toByteArray();
    }

    /** 去掉 NAL 前的起始码（配 MediaCodec 的 csd 用） */
    public static byte[] stripStartCode(byte[] nal) {
        if (nal == null) {
            return null;
        }
        int i = 0;
        while (i < nal.length - 2) {
            if (nal[i] == 0 && nal[i + 1] == 0 && nal[i + 2] == 1) {
                return copyOf(nal, i + 3, nal.length - i - 3);
            }
            if (i + 3 < nal.length && nal[i] == 0 && nal[i + 1] == 0 && nal[i + 2] == 0 && nal[i + 3] == 1) {
                return copyOf(nal, i + 4, nal.length - i - 4);
            }
            if (nal[i] != 0) {
                break;
            }
            i++;
        }
        return nal;
    }

    /** 视频配置包： [u16 spsLen][sps][u16 ppsLen][pps] */
    public static byte[] packVideoCsd(byte[] sps, byte[] pps) {
        byte[] s = stripStartCode(sps);
        byte[] p = stripStartCode(pps);
        int sLen = s == null ? 0 : s.length;
        int pLen = p == null ? 0 : p.length;
        byte[] out = new byte[4 + sLen + pLen];
        out[0] = (byte) (sLen >> 8);
        out[1] = (byte) sLen;
        if (sLen > 0) {
            System.arraycopy(s, 0, out, 2, sLen);
        }
        out[2 + sLen] = (byte) (pLen >> 8);
        out[3 + sLen] = (byte) pLen;
        if (pLen > 0) {
            System.arraycopy(p, 0, out, 4 + sLen, pLen);
        }
        return out;
    }

    /** 解出 [sps, pps] */
    public static byte[][] unpackVideoCsd(byte[] payload, int off, int len) {
        if (payload == null || len < 4) {
            return null;
        }
        int sLen = ((payload[off] & 0xFF) << 8) | (payload[off + 1] & 0xFF);
        byte[] sps = null;
        byte[] pps = null;
        if (sLen > 0 && off + 2 + sLen + 2 <= off + len) {
            sps = copyOf(payload, off + 2, sLen);
            int pOff = off + 2 + sLen;
            int pLen = ((payload[pOff] & 0xFF) << 8) | (payload[pOff + 1] & 0xFF);
            if (pLen > 0 && pOff + 2 + pLen <= off + len) {
                pps = copyOf(payload, pOff + 2, pLen);
            }
        }
        return new byte[][]{sps, pps};
    }

    public static byte[] copyOf(byte[] src, int off, int len) {
        byte[] out = new byte[len];
        System.arraycopy(src, off, out, 0, len);
        return out;
    }

    private static boolean isAnnexB(byte[] d, int off) {
        if (off + 3 <= d.length && d[off] == 0 && d[off + 1] == 0 && d[off + 2] == 1) {
            return true;
        }
        return off + 4 <= d.length && d[off] == 0 && d[off + 1] == 0 && d[off + 2] == 0 && d[off + 3] == 1;
    }

    private static int startCodeLen(byte[] d, int pos) {
        return (d[pos + 2] == 1) ? 3 : 4;
    }

    private static int findStartCode(byte[] d, int from, int end) {
        for (int i = from; i + 3 <= end; i++) {
            if (d[i] == 0 && d[i + 1] == 0) {
                if (d[i + 2] == 1) {
                    return i;
                }
                if (i + 3 < end && d[i + 2] == 0 && d[i + 3] == 1) {
                    return i;
                }
            }
        }
        return -1;
    }
}