import Foundation
import UIKit

/// 局域网连通性自检。
///
/// iOS 14 起访问局域网要先拿到"本地网络"权限，而且这个弹窗只能由 App 自己触发，
/// 广播扩展是独立进程，弹不出来。所以在 App 里点一下「测试连接」，
/// 既能把权限弹窗顶出来，也能直接告诉用户到底是哪一步不通。
enum LanProbe {

    /// 非阻塞 connect + poll，返回一句人话结论。会阻塞，必须在后台线程调用。
    static func tcpTest(host: String, port: UInt16, timeoutMs: Int32 = 3000) -> String {
        var addr = sockaddr_in()
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = port.bigEndian
        guard inet_pton(AF_INET, host, &addr.sin_addr) == 1 else {
            return "地址格式不对：\(host)"
        }

        let fd = socket(AF_INET, SOCK_STREAM, 0)
        if fd < 0 {
            return "创建 socket 失败"
        }
        defer { close(fd) }

        let flags = fcntl(fd, F_GETFL, 0)
        _ = fcntl(fd, F_SETFL, flags | O_NONBLOCK)

        let rc = withUnsafePointer(to: &addr) { ptr -> Int32 in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sock in
                connect(fd, sock, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        if rc == 0 {
            return "连接成功，车机在线"
        }
        if errno != EINPROGRESS {
            return "连接失败：\(String(cString: strerror(errno)))"
        }

        var pfd = pollfd(fd: fd, events: Int16(POLLOUT), revents: 0)
        let ready = poll(&pfd, 1, timeoutMs)
        if ready == 0 {
            return "超时：\(host):\(port) 没响应（IP 不对，或不在同一网络）"
        }
        if ready < 0 {
            return "网络层错误（可能是本地网络权限没给）"
        }

        var err: Int32 = 0
        var len = socklen_t(MemoryLayout<Int32>.size)
        getsockopt(fd, SOL_SOCKET, SO_ERROR, &err, &len)
        if err != 0 {
            if err == ECONNREFUSED {
                return "能到电脑，但端口 \(port) 被拒绝（接收端没在监听）"
            }
            if err == EHOSTUNREACH || err == ENETUNREACH {
                return "不可达：\(host) 不在当前局域网（或本地网络权限没给）"
            }
            return "连接失败：\(String(cString: strerror(err)))"
        }
        return "连接成功"
    }

    /// 发一个 UDP 广播，纯粹为了让系统弹出"允许访问本地网络"。
    static func pokeLocalNetwork(completion: (() -> Void)? = nil) {
        DispatchQueue.global(qos: .utility).async {
            let fd = socket(AF_INET, SOCK_DGRAM, 0)
            if fd >= 0 {
                var yes: Int32 = 1
                setsockopt(fd, SOL_SOCKET, SO_BROADCAST, &yes,
                           socklen_t(MemoryLayout<Int32>.size))
                var addr = sockaddr_in()
                addr.sin_family = sa_family_t(AF_INET)
                addr.sin_port = UInt16(27101).bigEndian
                inet_pton(AF_INET, "255.255.255.255", &addr.sin_addr)
                let payload = Array("CARCAST2|probe|27100|0|0".utf8)
                _ = withUnsafePointer(to: &addr) { ptr -> Int in
                    ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sock in
                        payload.withUnsafeBytes { raw -> Int in
                            guard let base = raw.baseAddress else { return -1 }
                            return sendto(fd, base, payload.count, 0, sock,
                                          socklen_t(MemoryLayout<sockaddr_in>.size))
                        }
                    }
                }
                close(fd)
            }
            if let completion = completion {
                DispatchQueue.main.async(execute: completion)
            }
        }
    }
}