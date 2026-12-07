import Foundation
import Network

/// 到车机的 TCP 长连接，负责把协议包按序发出去。
final class Streamer {

    private let connection: NWConnection
    private let queue = DispatchQueue(label: "carcast.streamer")
    private var isReady = false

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