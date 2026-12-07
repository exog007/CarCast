package com.carcast.proto;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

/**
 * 从 InputStream 逐包读取。线程不安全，每个连接一个实例、单线程读。
 * 内部复用缓冲区，避免每帧分配。
 */
public final class PacketReader {

    private final InputStream in;
    private final byte[] header = new byte[CastProtocol.HEADER_SIZE];
    private byte[] buffer = new byte[256 * 1024];

    public PacketReader(InputStream in) {
        this.in = in;
    }

    /**
     * 读一个包。
     *
     * @return 读到的包（复用同一 Packet 实例，处理完立刻用，不要缓存引用）
     * @throws EOFException 对端正常关闭
     */
    public Packet read() throws IOException {
        readFully(header, CastProtocol.HEADER_SIZE);
        int magic = ((header[0] & 0xFF) << 8) | (header[1] & 0xFF);
        if (magic != CastProtocol.MAGIC) {
            throw new IOException("bad magic: 0x" + Integer.toHexString(magic));
        }
        int version = header[2] & 0xFF;
        if (version != CastProtocol.VERSION) {
            throw new IOException("unsupported version: " + version);
        }
        Packet p = new Packet();
        p.type = header[3] & 0xFF;
        p.ptsMs = ((long) (header[4] & 0xFF) << 24) | ((header[5] & 0xFF) << 16)
                | ((header[6] & 0xFF) << 8) | (header[7] & 0xFF);
        p.flags = header[8] & 0xFF;
        p.rotation = header[9] & 0x03;
        int len = ((header[12] & 0xFF) << 24) | ((header[13] & 0xFF) << 16)
                | ((header[14] & 0xFF) << 8) | (header[15] & 0xFF);
        if (len < 0 || len > CastProtocol.MAX_PAYLOAD) {
            throw new IOException("bad payload length: " + len);
        }
        if (len > buffer.length) {
            buffer = new byte[Math.max(len, buffer.length * 2)];
        }
        if (len > 0) {
            readFully(buffer, len);
        }
        p.payload = buffer;
        p.offset = 0;
        p.length = len;
        return p;
    }

    private void readFully(byte[] dst, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int n = in.read(dst, off, len - off);
            if (n < 0) {
                throw new EOFException("peer closed");
            }
            off += n;
        }
    }
}