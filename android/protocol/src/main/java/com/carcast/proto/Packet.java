package com.carcast.proto;

/** 一个已读出的投屏数据包。 */
public final class Packet {

    public int type;
    public int flags;
    public int rotation;
    public long ptsMs;
    public byte[] payload;
    public int offset;
    public int length;

    public boolean isKeyFrame() {
        return (flags & CastProtocol.FLAG_KEYFRAME) != 0;
    }

    public String text() {
        try {
            return new String(payload, offset, length, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    public void reset() {
        payload = null;
        offset = 0;
        length = 0;
        type = 0;
        flags = 0;
        rotation = 0;
        ptsMs = 0;
    }
}