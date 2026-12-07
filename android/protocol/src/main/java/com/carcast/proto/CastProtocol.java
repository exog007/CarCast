package com.carcast.proto;

/**
 * CarCast 私有投屏协议常量。
 * 纯 Java 实现，不依赖 Android，供接收端 / 发送端共用。
 */
public final class CastProtocol {

    private CastProtocol() {
    }

    /** 包头魔数 ('CC' 0x13) */
    public static final int MAGIC = 0xCC13;
    public static final int VERSION = 1;

    /** 视频/音频数据端口 */
    public static final int DEFAULT_PORT = 27100;
    /** 局域网发现广播端口 */
    public static final int DISCOVERY_PORT = 27101;
    /** 广播包前缀，后接 deviceName|port|width|height */
    public static final String BEACON_PREFIX = "CARCAST2";

    // ---- 包类型 ----
    public static final int TYPE_HELLO = 1;        // 发送端 -> 接收端 握手
    public static final int TYPE_HELLO_ACK = 2;    // 接收端 -> 发送端 应答
    public static final int TYPE_VIDEO_CSD = 3;    // SPS/PPS
    public static final int TYPE_VIDEO_FRAME = 4;  // 一个 H.264 access unit (Annex-B)
    public static final int TYPE_AUDIO_CSD = 5;    // AAC AudioSpecificConfig
    public static final int TYPE_AUDIO_FRAME = 6;  // 一个 AAC 帧
    public static final int TYPE_PING = 7;
    public static final int TYPE_BYE = 8;

    /** 包固定头长度 */
    public static final int HEADER_SIZE = 16;

    // ---- flags ----
    public static final int FLAG_KEYFRAME = 0x01;
    public static final int FLAG_CONFIG = 0x02;

    /** 单个包最大载荷，防止异常长度导致 OOM */
    public static final int MAX_PAYLOAD = 8 * 1024 * 1024;

    public static final String CODEC_VIDEO = "h264";
    public static final String CODEC_AUDIO = "aac";

    /** 简单的 key=value;key=value 负载编解码，避免引入 JSON 依赖 */
    public static String encodeParams(String[] keys, Object[] values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < keys.length; i++) {
            if (i > 0) {
                sb.append(';');
            }
            sb.append(keys[i]).append('=').append(values[i] == null ? "" : String.valueOf(values[i]));
        }
        return sb.toString();
    }

    public static String param(String payload, String key, String def) {
        if (payload == null) {
            return def;
        }
        String[] parts = payload.split(";");
        for (String p : parts) {
            int eq = p.indexOf('=');
            if (eq > 0 && p.substring(0, eq).trim().equals(key)) {
                return p.substring(eq + 1).trim();
            }
        }
        return def;
    }

    public static int paramInt(String payload, String key, int def) {
        try {
            return Integer.parseInt(param(payload, key, String.valueOf(def)));
        } catch (Exception e) {
            return def;
        }
    }

    /** 设备名里不允许出现分隔符 */
    public static String safeName(String name) {
        if (name == null) {
            return "Android";
        }
        return name.replace(';', ' ').replace('|', ' ').trim();
    }
}