import ReplayKit
import CoreMedia
import CoreGraphics
import ImageIO
import UIKit

/// 广播上传扩展入口。用户从控制中心点"开始直播"后，系统会把整屏画面送到这里。
final class SampleHandler: RPBroadcastSampleHandler {

    private let lock = NSLock()
    private var streamer: Streamer?
    private var encoder: H264Encoder?
    private var connecting = false
    private var targetFps = 30
    private var lastKeptFrame: CFAbsoluteTime = 0

    override func broadcastStarted(withSetupInfo setupInfo: [String: NSObject]?) {
        // 真正的连接在拿到第一帧、知道分辨率后再建立
        NSLog("[CarCast] broadcast started")
    }

    override func broadcastFinished() {
        lock.lock()
        let s = streamer
        let e = encoder
        streamer = nil
        encoder = nil
        lock.unlock()
        e?.invalidate()
        s?.close()
        NSLog("[CarCast] broadcast finished")
    }

    override func processSampleBuffer(_ sampleBuffer: CMSampleBuffer,
                                      with sampleBufferType: RPSampleBufferType) {
        guard sampleBufferType == .video else {
            // 音频暂未上送，协议里已经预留了 AAC 通道
            return
        }

        // 系统固定按 60 帧上送，用户选了低帧率就在这里丢帧，省编码器和车机的力气
        let interval = 1.0 / Double(max(1, targetFps))
        let now = CFAbsoluteTimeGetCurrent()
        if lastKeptFrame > 0, now - lastKeptFrame < interval * 0.9 {
            return
        }
        lastKeptFrame = now

        let rotation = Self.rotationQuadrant(from: sampleBuffer)

        var startSize: CGSize?
        lock.lock()
        if encoder == nil && !connecting {
            connecting = true
            startSize = Self.pixelSize(of: sampleBuffer)
        }
        let current = encoder
        lock.unlock()

        if let size = startSize {
            DispatchQueue.global(qos: .userInitiated).async { [weak self] in
                self?.setup(size: size)
            }
        }

        if let encoder = current {
            encoder.rotation = rotation
            encoder.encode(sampleBuffer)
        }
    }

    private func setup(size: CGSize) {
        let quality = CastConfig.loadQuality()
        let maxDim = quality.maxDim
        targetFps = max(1, quality.fps)

        // 按用户选的档位等比缩到最长边不超过 maxDim，再向下取整到偶数
        var rawWidth = size.width.rounded()
        var rawHeight = size.height.rounded()
        if maxDim > 0 {
            let longest = max(rawWidth, rawHeight)
            if longest > CGFloat(maxDim) {
                let scale = CGFloat(maxDim) / longest
                rawWidth = (rawWidth * scale).rounded()
                rawHeight = (rawHeight * scale).rounded()
            }
        }
        var width = Int32(max(16, (rawWidth / 2).rounded(.down) * 2))
        var height = Int32(max(16, (rawHeight / 2).rounded(.down) * 2))

        var host = CastConfig.loadHost().host
        var port = UInt16(CastConfig.loadHost().port)
        if let found = ReceiverDiscovery.find(timeoutMs: 1200) {
            host = found.host
            port = found.port
        }

        let streamer = Streamer(host: host, port: port)
        let helloOK = streamer.connectAndHello(name: UIDevice.current.name,
                                               width: Int(width), height: Int(height),
                                               dpi: 160, rotation: 0, fps: targetFps, audio: false)
        if !helloOK {
            NSLog("[CarCast] connect failed: %@:%d", host, Int(port))
            lock.lock()
            connecting = false
            lock.unlock()
            return
        }

        // 车机在回包里会说自己能解多大的画面，按它的来（自签版本就是靠这个拿到画质档位）
        streamer.readHelloAck()
        let limit = CastConfig.effectiveMaxDim(local: maxDim, remote: streamer.remoteMaxDim)
        if streamer.remoteMaxFps > 0, streamer.remoteMaxFps < targetFps {
            targetFps = streamer.remoteMaxFps
        }
        if let capped = Self.scaled(size: CGSize(width: CGFloat(width), height: CGFloat(height)), limit: limit),
           capped.0 != width || capped.1 != height {
            width = capped.0
            height = capped.1
            streamer.sendHello(name: UIDevice.current.name,
                               width: Int(width), height: Int(height),
                               dpi: 160, rotation: 0, fps: targetFps, audio: false)
            NSLog("[CarCast] 车机要求最大 %d，改为 %dx%d @%dfps", limit, width, height, targetFps)
        }

        // 码率按分辨率估算，720P 约 3Mbps，1080P 约 6Mbps；高帧率再加一半，封顶 8Mbps
        let pixels = Double(width) * Double(height)
        let fpsFactor = targetFps >= 45 ? 1.5 : 1.0
        let bitrate = Int(min(8_000_000, max(1_200_000, pixels * 3.2 * fpsFactor)))

        guard let encoder = H264Encoder(width: width, height: height,
                                        bitrate: bitrate, fps: targetFps, streamer: streamer) else {
            lock.lock()
            connecting = false
            lock.unlock()
            return
        }

        lock.lock()
        self.streamer = streamer
        self.encoder = encoder
        self.connecting = false
        lock.unlock()
        NSLog("[CarCast] streaming to %@:%d at %dx%d", host, Int(port), width, height)
    }

    /// 按最长边上限算目标尺寸，返回 nil 表示不用缩
    private static func scaled(size: CGSize, limit: Int) -> (Int32, Int32)? {
        guard limit > 0 else {
            return nil
        }
        let longest = max(size.width, size.height)
        if longest <= CGFloat(limit) {
            return nil
        }
        let scale = CGFloat(limit) / longest
        let w = Int32(max(16, ((size.width * scale) / 2).rounded(.down) * 2))
        let h = Int32(max(16, ((size.height * scale) / 2).rounded(.down) * 2))
        return (w, h)
    }

    private static func pixelSize(of sampleBuffer: CMSampleBuffer) -> CGSize {
        guard let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else {
            return CGSize(width: 720, height: 1280)
        }
        return CGSize(width: CVPixelBufferGetWidth(pixelBuffer),
                      height: CVPixelBufferGetHeight(pixelBuffer))
    }

    /// ReplayKit 送来的画面始终是设备物理方向，靠旋转标记让车机摆正
    private static func rotationQuadrant(from sampleBuffer: CMSampleBuffer) -> UInt8 {
        // ReplayKit 的旋转标记 key，直接写字面量，避免不同 SDK 版本导入名不一致
        let orientationKey = "RPVideoSampleOrientationKey"
        guard let attachments = CMSampleBufferGetSampleAttachmentsArray(sampleBuffer,
                                                                       createIfNecessary: false) as? [[AnyHashable: Any]] else {
            return 0
        }
        var rawValue: UInt32 = 0
        for dict in attachments {
            if let number = dict[orientationKey] as? NSNumber {
                rawValue = number.uint32Value
                break
            }
        }
        guard let orientation = CGImagePropertyOrientation(rawValue: rawValue) else {
            return 0
        }
        switch orientation {
        case .up, .upMirrored:
            return 0
        case .left, .leftMirrored:
            return 1
        case .down, .downMirrored:
            return 2
        case .right, .rightMirrored:
            return 3
        @unknown default:
            return 0
        }
    }
}