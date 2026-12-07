import Foundation

/// 投屏协议的常量与包头拼装，接收端（安卓车机）实现的同一套协议。
enum CastPacket {

    static let magic: UInt16 = 0xCC13
    static let version: UInt8 = 1
    static let defaultPort: UInt16 = 27100
    static let discoveryPort: UInt16 = 27101
    static let beaconPrefix = "CARCAST2"

    enum Kind: UInt8 {
        case hello = 1
        case helloAck = 2
        case videoCsd = 3
        case videoFrame = 4
        case audioCsd = 5
        case audioFrame = 6
        case ping = 7
        case bye = 8
    }

    static let flagKeyFrame: UInt8 = 0x01
    static let flagConfig: UInt8 = 0x02

    /// 16 字节包头：[0-1]magic [2]version [3]type [4-7]ptsMs [8]flags [9]rotation [10-11]保留 [12-15]载荷长度
    static func header(kind: Kind, flags: UInt8 = 0, rotation: UInt8 = 0,
                       ptsMs: UInt32 = 0, payloadLength: Int) -> Data {
        var data = Data(capacity: 16)
        data.append(UInt8(magic >> 8))
        data.append(UInt8(magic & 0xFF))
        data.append(version)
        data.append(kind.rawValue)
        data.append(UInt8((ptsMs >> 24) & 0xFF))
        data.append(UInt8((ptsMs >> 16) & 0xFF))
        data.append(UInt8((ptsMs >> 8) & 0xFF))
        data.append(UInt8(ptsMs & 0xFF))
        data.append(flags)
        data.append(rotation & 0x03)
        data.append(0)
        data.append(0)
        let length = UInt32(max(0, payloadLength))
        data.append(UInt8((length >> 24) & 0xFF))
        data.append(UInt8((length >> 16) & 0xFF))
        data.append(UInt8((length >> 8) & 0xFF))
        data.append(UInt8(length & 0xFF))
        return data
    }

    static func packet(kind: Kind, flags: UInt8 = 0, rotation: UInt8 = 0,
                       ptsMs: UInt32 = 0, payload: Data) -> Data {
        var data = header(kind: kind, flags: flags, rotation: rotation,
                          ptsMs: ptsMs, payloadLength: payload.count)
        data.append(payload)
        return data
    }

    /// key=value;key=value 形式的握手负载
    static func helloPayload(name: String, width: Int, height: Int, dpi: Int,
                             rotation: UInt8, fps: Int, audio: Bool) -> Data {
        let safeName = name.replacingOccurrences(of: ";", with: " ")
            .replacingOccurrences(of: "|", with: " ")
        let text = "name=\(safeName);w=\(width);h=\(height);dpi=\(dpi);rot=\(rotation)"
            + ";fps=\(fps);audio=\(audio ? "aac" : "none");v=\(version)"
        return text.data(using: .utf8) ?? Data()
    }

    /// 视频配置包：[u16 spsLen][sps][u16 ppsLen][pps]
    static func videoCsdPayload(sps: Data, pps: Data) -> Data {
        var data = Data()
        data.append(UInt8((sps.count >> 8) & 0xFF))
        data.append(UInt8(sps.count & 0xFF))
        data.append(sps)
        data.append(UInt8((pps.count >> 8) & 0xFF))
        data.append(UInt8(pps.count & 0xFF))
        data.append(pps)
        return data
    }
}