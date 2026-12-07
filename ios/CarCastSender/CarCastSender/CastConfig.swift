import Foundation

/// 两端共用的配置。
///
/// 车机 IP 有三种来源，优先级从高到低：
/// 1. App 里填写并存进 App Group（需要开启 App Group 能力，自签可能不支持）
/// 2. 广播自动发现（同一 Wi-Fi 下开到 1.5 秒）
/// 3. 这里的兜底值 —— 最省事的做法：直接把下面改成车机屏幕上显示的 IP
enum CastConfig {

    /// 兜底地址。自签安装时 App Group 不可用（免费账号不支持），
    /// 扩展读不到 App 里填的地址，最终就用这个值。
    /// 想换成自己的车机/电脑 IP：改这一行重新出包，
    /// 或在 GitHub Actions 里手动触发并填 host 参数（工作流会自动替换这一行）。
    static let defaultHost = "192.168.100.38"

    /// 默认分辨率上限（最长边像素，0 表示不压缩用原始分辨率）和帧率。
    /// 0 表示听车机的：车机在握手回包里下发 maxdim / fps，手机按它自适应。
    static let defaultMaxDim = 0
    static let defaultFps = 30

    /// 本地设置和车机下发的上限，取更严的那个；0 表示不限
    static func effectiveMaxDim(local: Int, remote: Int) -> Int {
        if local <= 0 {
            return remote
        }
        if remote <= 0 {
            return local
        }
        return min(local, remote)
    }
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

    static func saveQuality(maxDim: Int, fps: Int) {
        UserDefaults.standard.set(maxDim, forKey: "maxDim")
        UserDefaults.standard.set(fps, forKey: "fps")
        groupDefaults?.set(maxDim, forKey: "maxDim")
        groupDefaults?.set(fps, forKey: "fps")
    }

    /// 扩展进程里只有开了 App Group 才读得到用户选的档位，否则用出包时写死的值
    static func loadQuality() -> (maxDim: Int, fps: Int) {
        if let group = groupDefaults, group.object(forKey: "maxDim") != nil {
            let fps = group.integer(forKey: "fps")
            return (group.integer(forKey: "maxDim"), fps > 0 ? fps : defaultFps)
        }
        if UserDefaults.standard.object(forKey: "maxDim") != nil {
            let fps = UserDefaults.standard.integer(forKey: "fps")
            return (UserDefaults.standard.integer(forKey: "maxDim"), fps > 0 ? fps : defaultFps)
        }
        return (defaultMaxDim, defaultFps)
    }
}