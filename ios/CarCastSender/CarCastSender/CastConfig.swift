import Foundation

/// 两端共用的配置。
///
/// 车机 IP 有三种来源，优先级从高到低：
/// 1. App 里填写并存进 App Group（需要开启 App Group 能力，自签可能不支持）
/// 2. 广播自动发现（同一 Wi-Fi 下开到 1.5 秒）
/// 3. 这里的兜底值 —— 最省事的做法：直接把下面改成车机屏幕上显示的 IP
enum CastConfig {

    static let defaultHost = "192.168.43.1"
    static let defaultPort = CastPacket.defaultPort

    /// App 与广播扩展共享的 App Group ID，没开启就保持原样
    static let appGroupId = "group.com.carcast.sender"

    static var groupDefaults: UserDefaults? {
        UserDefaults(suiteName: appGroupId)
    }

    static func saveHost(_ host: String, port: Int) {
        UserDefaults.standard.set(host, forKey: "host")
        UserDefaults.standard.set(port, forKey: "port")
        groupDefaults?.set(host, forKey: "host")
        groupDefaults?.set(port, forKey: "port")
    }

    static func loadHost() -> (host: String, port: Int) {
        if let group = groupDefaults, let host = group.string(forKey: "host"), !host.isEmpty {
            let port = group.integer(forKey: "port")
            return (host, port > 0 ? port : Int(defaultPort))
        }
        if let host = UserDefaults.standard.string(forKey: "host"), !host.isEmpty {
            let port = UserDefaults.standard.integer(forKey: "port")
            return (host, port > 0 ? port : Int(defaultPort))
        }
        return (defaultHost, Int(defaultPort))
    }
}