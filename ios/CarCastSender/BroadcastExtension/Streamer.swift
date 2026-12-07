import Foundation
import Network

/// 到车机的 TCP 长连接，负责把协议包按序发出去。
final class Streamer {

    private let connection: NWConnection
    private let queue = DispatchQueue(label: "carcast.streamer")
    private var isReady = false

    /// 车机在握手回包里下发的画质上限，0 表示不限
    private(set) var remoteMaxDim = 0
    private(set) var remoteMaxFps = 0

    init(host: String, port: UInt16) {
        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
        if let tcp = params.defaultProtocolStack.transportProtocol as? NWProtocolTCP.Options {
            tcp.noDelay = true
        }
        let endpointPort = NWEndpoint.Port(rawValue: port) ?? NWEndpoint.Port(rawValue: CastPacket.defaultPort)!
        connection = NWConnection(host: NWEndpoint.Host(host), port: endpointPort, using: params)
    }

    /// 建立连接并发送握手包，成功返回 true
    func connectAndHello(name: String, width: Int, height: Int, dpi: Int,
                         rotation: UInt8, fps: Int, audio: Bool,
                         timeout: TimeInterval = 3.0) -> Bool {
        let semaphore = DispatchSemaphore(value: 0)
        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .ready:
                self?.isReady = true
                semaphore.signal()
            case .failed, .cancelled:
                semaphore.signal()
            default:
                break
            }
        }
        connection.start(queue: queue)
        if semaphore.wait(timeout: .now() + timeout) != .success {
            connection.cancel()
            return false
        }
        if !isReady {
            return false
        }
        let payload = CastPacket.helloPayload(name: name, width: width, height: height,
                                              dpi: dpi, rotation: rotation, fps: fps, audio: audio)
        send(CastPacket.packet(kind: .hello, payload: payload))
        return true
    }

    /// 尺寸变了重新握手（车机收到重复 HELLO 会重建解码器）
    func sendHello(name: String, width: Int, height: Int, dpi: Int,
                   rotation: UInt8, fps: Int, audio: Bool) {
        let payload = CastPacket.helloPayload(name: name, width: width, height: height,
                                              dpi: dpi, rotation: rotation, fps: fps, audio: audio)
        send(CastPacket.packet(kind: .hello, payload: payload))
    }

    /// 等车机的握手回包，读出它要求的画质上限。读不到就当不限。
    func readHelloAck(timeout: TimeInterval = 2.0) {
        guard let packet = readPacket(timeout: timeout), packet.kind == CastPacket.Kind.helloAck.rawValue else {
            return
        }
        let text = String(decoding: packet.payload, as: UTF8.self)
        for pair in text.split(separator: ";") {
            let kv = pair.split(separator: "=")
            guard kv.count == 2 else { continue }
            let value = Int(kv[1]) ?? 0
            if kv[0] == "maxdim" {
                remoteMaxDim = value
            } else if kv[0] == "fps" {
                remoteMaxFps = value
            }
        }
    }

    private func readPacket(timeout: TimeInterval) -> (kind: UInt8, payload: Data)? {
        let semaphore = DispatchSemaphore(value: 0)
        var buffer = Data()
        var result: (kind: UInt8, payload: Data)?

        func pump() {
            connection.receive(minimumIncompleteLength: 1, maximumLength: 262144) { data, _, isComplete, error in
                if let data = data {
                    buffer.append(data)
                }
                if buffer.count >= 16 {
                    let length = (Int(buffer[12]) << 24) | (Int(buffer[13]) << 16)
                        | (Int(buffer[14]) << 8) | Int(buffer[15])
                    if length >= 0, buffer.count >= 16 + length {
                        result = (buffer[3], buffer.subdata(in: 16..<(16 + length)))
                        semaphore.signal()
                        return
                    }
                }
                if error != nil || isComplete {
                    semaphore.signal()
                    return
                }
                pump()
            }
        }

        pump()
        _ = semaphore.wait(timeout: .now() + timeout)
        return result
    }

    func send(_ data: Data) {
        if !isReady {
            return
        }
        connection.send(content: data, completion: .contentProcessed { _ in })
    }

    func sendVideoCsd(sps: Data, pps: Data) {
        let payload = CastPacket.videoCsdPayload(sps: sps, pps: pps)
        send(CastPacket.packet(kind: .videoCsd, flags: CastPacket.flagConfig, payload: payload))
    }

    func sendVideoFrame(_ payload: Data, ptsMs: UInt32, keyFrame: Bool, rotation: UInt8) {
        send(CastPacket.packet(kind: .videoFrame,
                               flags: keyFrame ? CastPacket.flagKeyFrame : 0,
                               rotation: rotation, ptsMs: ptsMs, payload: payload))
    }

    func close() {
        isReady = false
        connection.send(content: CastPacket.packet(kind: .bye, payload: Data()),
                        completion: .contentProcessed { _ in
                            self.connection.cancel()
                        })
    }
}