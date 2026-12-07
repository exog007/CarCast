import Foundation

/// 听车机的 UDP 广播，自动找到同一 Wi-Fi 下的接收端。
enum ReceiverDiscovery {

    struct Result {
        let host: String
        let port: UInt16
    }

    /// 阻塞查找，超时返回 nil。只在后台线程调用。
    static func find(timeoutMs: Int32 = 1500) -> Result? {
        let fd = socket(AF_INET, SOCK_DGRAM, 0)
        if fd < 0 {
            return nil
        }
        defer { close(fd) }

        var yes: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &yes, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(fd, SOL_SOCKET, SO_BROADCAST, &yes, socklen_t(MemoryLayout<Int32>.size))

        var timeout = timeval(tv_sec: Int(timeoutMs / 1000),
                              tv_usec: Int32((timeoutMs % 1000) * 1000))
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))

        var local = sockaddr_in()
        local.sin_family = sa_family_t(AF_INET)
        local.sin_port = CastPacket.discoveryPort.bigEndian
        local.sin_addr.s_addr = INADDR_ANY

        let bindOK = withUnsafePointer(to: &local) { ptr -> Bool in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sockPtr in
                bind(fd, sockPtr, socklen_t(MemoryLayout<sockaddr_in>.size)) == 0
            }
        }
        if !bindOK {
            return nil
        }

        var buffer = [UInt8](repeating: 0, count: 512)
        var from = sockaddr_in()
        var fromLength = socklen_t(MemoryLayout<sockaddr_in>.size)

        let received = withUnsafeMutablePointer(to: &from) { fromPtr -> Int in
            fromPtr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sockPtr -> Int in
                buffer.withUnsafeMutableBytes { raw -> Int in
                    guard let base = raw.baseAddress else { return -1 }
                    return recvfrom(fd, base, raw.count, 0, sockPtr, &fromLength)
                }
            }
        }
        if received <= 0 {
            return nil
        }

        let text = String(decoding: buffer[0..<received], as: UTF8.self)
        let parts = text.split(separator: "|", omittingEmptySubsequences: false)
        if parts.count < 5 || parts[0] != Substring(CastPacket.beaconPrefix) {
            return nil
        }
        let port = UInt16(parts[2]) ?? CastPacket.defaultPort
        var address = from.sin_addr
        guard let cString = inet_ntoa(address) else {
            return nil
        }
        address = from.sin_addr
        let host = String(cString: cString)
        if host.isEmpty || host == "0.0.0.0" {
            return nil
        }
        return Result(host: host, port: port)
    }
}