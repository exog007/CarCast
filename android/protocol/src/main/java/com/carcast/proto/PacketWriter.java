package com.carcast.proto;

import java.io.IOException;
import java.io.OutputStream;

/**
 * 把一个投屏数据包写进 OutputStream。
 * 包头 16 字节，大端序：
 * [0-1] magic  [2] version  [3] type  [4-7] ptsMs
 * [8] flags    [9] rotation(0..3)  [10-11] reserved  [12-15] payloadLen
 */
public final class PacketWriter {

    private final OutputStream out;
    private final byte[] header = new byte[CastProtocol.HEADER_SIZE];

    public PacketWriter(OutputStream out) {
        this.out = out;
    }

    public synchronized void write(int type, int flags, int rotation, long ptsMs,
                                   byte[] data, int off, int len) throws IOException {
        if (len < 0 || len > CastProtocol.MAX_PAYLOAD) {
            throw new IOException("payload too large: " + len);
        }
        header[0] = (byte) (CastProtocol.MAGIC >> 8);
        header[1] = (byte) CastProtocol.MAGIC;
        header[2] = (byte) CastProtocol.VERSION;
        header[3] = (byte) type;
        putInt(header, 4, (int) ptsMs);
        header[8] = (byte) flags;
        header[9] = (byte) (rotation & 0x03);
        header[10] = 0;
        header[11] = 0;
        putInt(header, 12, len);

        out.write(header);
        if (len > 0) {
            out.write(data, off, len);
        }
        // 视频帧不逐帧 flush 会攒包，这里统一 flush 保证低延迟
        out.flush();
    }

    public void writeText(int type, String text) throws IOException {
        byte[] b = text == null ? new byte[0] : text.getBytes("UTF-8");
        write(type, 0, 0, 0, b, 0, b.length);
    }

    private static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }
}