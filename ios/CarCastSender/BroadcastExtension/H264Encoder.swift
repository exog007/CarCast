import Foundation
import VideoToolbox
import CoreMedia
import CoreVideo
import CoreImage

/// VideoToolbox 硬编 H.264，输出统一转成 Annex-B 后按协议推给车机。
final class H264Encoder {

    private static let startCode = Data([0x00, 0x00, 0x00, 0x01])

    private var session: VTCompressionSession?
    private let streamer: Streamer
    private let width: Int32
    private let height: Int32

    private var sps: Data?
    private var pps: Data?
    private var frameCount: Int64 = 0
    private var lastPtsMs: UInt32 = 0

    /// 系统送来的画面往往比目标尺寸大（iPhone 普遍 1170x2532），
    /// 这里先缩到目标尺寸再编码，不然编码器尺寸对不上直接失败。
    /// 用 CoreImage 而不是 VTPixelTransferSession：后者在广播扩展里要 iOS 16 才允许调用。
    private let ciContext = CIContext(options: [CIContextOption.cacheIntermediates: false])
    private var scalePool: CVPixelBufferPool?

    /// 0=不转 1=90° 2=180° 3=270°
    var rotation: UInt8 = 0

    init?(width: Int32, height: Int32, bitrate: Int, fps: Int, streamer: Streamer) {
        guard width > 16, height > 16 else {
            return nil
        }
        self.width = width
        self.height = height
        self.streamer = streamer

        var compressionSession: VTCompressionSession?
        let status = VTCompressionSessionCreate(allocator: kCFAllocatorDefault,
                                                width: width,
                                                height: height,
                                                codecType: kCMVideoCodecType_H264,
                                                encoderSpecification: nil,
                                                imageBufferAttributes: nil,
                                                compressedDataAllocator: nil,
                                                outputCallback: nil,
                                                refcon: nil,
                                                compressionSessionOut: &compressionSession)
        guard status == noErr, let session = compressionSession else {
            return nil
        }
        self.session = session

        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_RealTime, value: kCFBooleanTrue)
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_ProfileLevel,
                             value: kVTProfileLevel_H264_Main_AutoLevel)
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_AllowFrameReordering,
                             value: kCFBooleanFalse)
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_AverageBitRate,
                             value: NSNumber(value: bitrate))
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_MaxKeyFrameInterval,
                             value: NSNumber(value: fps))
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_ExpectedFrameRate,
                             value: NSNumber(value: fps))
        VTCompressionSessionPrepareToEncodeFrames(session)
    }

    func encode(_ sampleBuffer: CMSampleBuffer) {
        guard let session = session,
              let source = CMSampleBufferGetImageBuffer(sampleBuffer) else {
            return
        }
        guard let pixelBuffer = fitToTarget(source) else {
            return
        }
        let pts = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
        let ptsMs = UInt32(max(0, CMTimeGetSeconds(pts) * 1000.0))
        lastPtsMs = ptsMs

        var properties: CFDictionary?
        if frameCount % 60 == 0 {
            properties = [kVTEncodeFrameOptionKey_ForceKeyFrame: true] as CFDictionary
        }
        frameCount += 1

        VTCompressionSessionEncodeFrame(session,
                                        imageBuffer: pixelBuffer,
                                        presentationTimeStamp: pts,
                                        duration: .invalid,
                                        frameProperties: properties,
                                        infoFlagsOut: nil) { [weak self] status, flags, buffer in
            guard status == noErr, let buffer = buffer else { return }
            self?.handleEncodedFrame(buffer, flags: flags)
        }
    }

    /// 尺寸一致就原样返回，不一致就缩放到目标尺寸
    private func fitToTarget(_ source: CVPixelBuffer) -> CVPixelBuffer? {
        if CVPixelBufferGetWidth(source) == Int(width)
            && CVPixelBufferGetHeight(source) == Int(height) {
            return source
        }
        if scalePool == nil {
            let attrs: [String: Any] = [
                kCVPixelBufferPixelFormatTypeKey as String: CVPixelBufferGetPixelFormatType(source),
                kCVPixelBufferWidthKey as String: Int(width),
                kCVPixelBufferHeightKey as String: Int(height),
                kCVPixelBufferIOSurfacePropertiesKey as String: [String: Any]()
            ]
            var created: CVPixelBufferPool?
            CVPixelBufferPoolCreate(kCFAllocatorDefault, nil, attrs as CFDictionary, &created)
            scalePool = created
        }
        guard let pool = scalePool else {
            return nil
        }
        var destination: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, pool, &destination)
        guard let output = destination else {
            return nil
        }
        let image = CIImage(cvPixelBuffer: source)
        let extent = image.extent
        if extent.width <= 0 || extent.height <= 0 {
            return nil
        }
        let ratio = CGFloat(width) / extent.width
        let scaled = image.transformed(by: CGAffineTransform(scaleX: ratio, y: ratio))
        let target = CGRect(x: 0, y: 0, width: CGFloat(width), height: CGFloat(height))
        ciContext.render(scaled, to: output, bounds: target,
                         colorSpace: CGColorSpaceCreateDeviceRGB())
        return output
    }

    private func handleEncodedFrame(_ buffer: CMSampleBuffer, flags: VTEncodeInfoFlags) {
        if flags.contains(.frameDropped) {
            return
        }
        guard let format = CMSampleBufferGetFormatDescription(buffer),
              let dataBuffer = CMSampleBufferGetDataBuffer(buffer) else {
            return
        }

        let attachments = CMSampleBufferGetSampleAttachmentsArray(buffer, createIfNecessary: false) as? [[CFString: Any]]
        let notSync = attachments?.first?[kCMSampleAttachmentKey_NotSync] as? Bool ?? false
        let keyFrame = !notSync

        if keyFrame {
            updateParameterSets(from: format)
        }

        var totalLength = 0
        var dataPointer: UnsafeMutablePointer<Int8>?
        let status = CMBlockBufferGetDataPointer(dataBuffer, atOffset: 0, lengthAtOffsetOut: nil,
                                                 totalLengthOut: &totalLength,
                                                 dataPointerOut: &dataPointer)
        guard status == noErr, let pointer = dataPointer, totalLength > 0 else {
            return
        }

        let annex = Self.annexB(fromAVCC: pointer, length: totalLength)
        var payload = Data()
        if keyFrame, let sps = sps, let pps = pps {
            payload.append(Self.startCode)
            payload.append(sps)
            payload.append(Self.startCode)
            payload.append(pps)
        }
        payload.append(annex)
        streamer.sendVideoFrame(payload, ptsMs: lastPtsMs, keyFrame: keyFrame, rotation: rotation)
    }

    private func updateParameterSets(from format: CMFormatDescription) {
        var count = 0
        var nalLength: Int32 = 0
        var spsPointer: UnsafePointer<UInt8>?
        var spsSize = 0
        var ppsPointer: UnsafePointer<UInt8>?
        var ppsSize = 0

        let spsStatus = CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format,
                                                                          parameterSetIndex: 0,
                                                                          parameterSetPointerOut: &spsPointer,
                                                                          parameterSetSizeOut: &spsSize,
                                                                          parameterSetCountOut: &count,
                                                                          nalUnitHeaderLengthOut: &nalLength)
        guard spsStatus == noErr, let spsPtr = spsPointer, spsSize > 0 else {
            return
        }
        let spsData = Data(bytes: spsPtr, count: spsSize)

        var ppsData: Data?
        if count > 1 {
            let ppsStatus = CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format,
                                                                              parameterSetIndex: 1,
                                                                              parameterSetPointerOut: &ppsPointer,
                                                                              parameterSetSizeOut: &ppsSize,
                                                                              parameterSetCountOut: &count,
                                                                              nalUnitHeaderLengthOut: &nalLength)
            if ppsStatus == noErr, let ppsPtr = ppsPointer, ppsSize > 0 {
                ppsData = Data(bytes: ppsPtr, count: ppsSize)
            }
        }
        guard let ppsFinal = ppsData else {
            return
        }
        // 参数集没变就不要再发：接收端每收到一次 CSD 都会重建解码器，每秒两次必然卡
        if let oldSps = sps, let oldPps = pps, oldSps == spsData, oldPps == ppsFinal {
            return
        }
        sps = spsData
        pps = ppsFinal
        streamer.sendVideoCsd(sps: spsData, pps: ppsFinal)
    }

    /// AVCC（4 字节长度前缀）转 Annex-B（00 00 00 01 起始码）
    private static func annexB(fromAVCC pointer: UnsafeMutablePointer<Int8>, length: Int) -> Data {
        var output = Data(capacity: length + 16)
        let bytes = UnsafeRawPointer(pointer).assumingMemoryBound(to: UInt8.self)
        var offset = 0
        while offset + 4 <= length {
            let lengthOfNal = (Int(bytes[offset]) << 24) | (Int(bytes[offset + 1]) << 16)
                | (Int(bytes[offset + 2]) << 8) | Int(bytes[offset + 3])
            offset += 4
            if lengthOfNal <= 0 || offset + lengthOfNal > length {
                break
            }
            output.append(startCode)
            output.append(bytes.advanced(by: offset), count: lengthOfNal)
            offset += lengthOfNal
        }
        return output
    }

    func invalidate() {
        if let session = session {
            VTCompressionSessionCompleteFrames(session, untilPresentationTimeStamp: .invalid)
            VTCompressionSessionInvalidate(session)
        }
        session = nil
        scalePool = nil
    }
}