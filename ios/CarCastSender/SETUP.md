# iPhone 端怎么编译 / 怎么出 ipa（需要在 Mac 上做）

这台开发机是 Windows，没有 Xcode，所以 **iOS 端只交付了源码，没有 ipa**。苹果的签名链和 UIKit SDK 只能在 macOS 上跑，没有交叉编译这条路。

## 最快路径：一条命令出 ipa

```bash
brew install xcodegen            # 只装一次
cd ios/CarCastSender
chmod +x build_ipa.sh
DEVELOPMENT_TEAM=你的10位TeamID ./build_ipa.sh
```

跑完在 `build/ipa/CarCastSender.ipa`。脚本内部做了三件事：`xcodegen generate` 生成工程 → `xcodebuild archive` → `xcodebuild -exportArchive`；如果免费账号不支持导出流程，会自动退化成把 `.app` 打进 `Payload/` 手搓一个 ipa（可直接用 Sideloadly / AltStore / 爱思助手侧载）。

工程描述在 `project.yml`，两个 target 的 bundle id、Info.plist、扩展嵌入关系都已经配好，不用手动建 target。Team ID 在 developer.apple.com → Membership 里看。

**下面是从零手搭的完整步骤**，脚本不好使或者想改 bundle id / 加 App Group 时照这个来。

源码在 `ios/CarCastSender/`：

| 文件 | 归属 target |
|---|---|
| `CarCastSender/AppDelegate.swift` | 主 App |
| `CarCastSender/MainViewController.swift` | 主 App |
| `CarCastSender/CastConfig.swift` | 主 App **+ 扩展** |
| `CarCastSender/CastPacket.swift` | 主 App **+ 扩展** |
| `CarCastSender/ReceiverDiscovery.swift` | 主 App **+ 扩展** |
| `CarCastSender/Info.plist` | 主 App |
| `BroadcastExtension/SampleHandler.swift` | 扩展 |
| `BroadcastExtension/Streamer.swift` | 扩展 |
| `BroadcastExtension/H264Encoder.swift` | 扩展 |
| `BroadcastExtension/Info.plist` | 扩展 |

## 一、建主 App

1. Xcode → New Project → **iOS / App**。
2. Product Name 填 `CarCastSender`，Interface 选 **Storyboard**，Language **Swift**。
3. Bundle Identifier 自己起一个，例如 `com.你的名字.carcast`。**记下来**，后面扩展要用。
4. 删掉模板自带的 `ViewController.swift` 和 `Main.storyboard`。
5. 把 `CarCastSender/` 下 5 个 `.swift` 拖进工程，勾选 *Copy items if needed*。
6. 用本仓库的 `CarCastSender/Info.plist` **替换**模板那份（重点是把 `UIApplicationSceneManifest` 去掉，否则 `@main AppDelegate` 的 window 不生效）。
7. Build Settings 搜 `Main storyboard`，把 *UIKit Main Storyboard File Base Name* 清空。

## 二、建广播扩展

1. File → New → Target → **Broadcast Upload Extension**，名字填 `BroadcastExtension`，**不要**勾 Include UI Extension。
2. Xcode 会生成一个 `SampleHandler.swift`，**删掉**，换成仓库里 `BroadcastExtension/` 下的三个文件。
3. 把 `CastPacket.swift`、`CastConfig.swift`、`ReceiverDiscovery.swift` 三个文件的 *Target Membership*（右侧 File Inspector）**同时勾上主 App 和扩展**。
4. 扩展的 Bundle Identifier 必须正好是 **主 App 的 bundle id + `.BroadcastExtension`**（例如 `com.你的名字.carcast.BroadcastExtension`），`MainViewController` 里靠这个字符串调起系统面板。
5. 用仓库里的 `BroadcastExtension/Info.plist` 覆盖扩展那份。里面关键项是：
   - `NSExtensionPointIdentifier` = `com.apple.broadcast-services-upload`
   - `NSExtensionPrincipalClass` = `$(PRODUCT_MODULE_NAME).SampleHandler`
   - `RPBroadcastProcessMode` = `RPBroadcastProcessModeSampleBuffer`

   如果启动直播时报 "The request was denied by service delegate"，八成是 principal class 没替换成功，去扩展 target 的 Build Settings 搜 `Substitute Variables` 确认是 YES。

## 三、签名

1. 主 App 和扩展两个 target 都选同一个 Team（个人免费账号也行）。
2. 真机连上，选真机运行。首次会提示"不受信任的开发者"，去 设置 → 通用 → VPN 与设备管理 里信任一下。
3. 免费账号签的包 **7 天过期**，过期后重新运行一次即可。想长期用就上开发者账号或者用企业签。

## 四、填车机地址（关键一步）

扩展和主 App 是两个进程，共享配置要靠 **App Group**，而免费签名一般开不了。所以给了三条路，从省事到麻烦：

1. **自动发现（推荐先试）**：扩展启动时会自己听 1.2 秒车机的 UDP 广播，同一 Wi-Fi 下通常直接就找到了，什么都不用填。
2. **App 里填**：打开 CarCast App，填车机 IP 并回车保存。只写了 `UserDefaults.standard`，扩展读不到——除非你按第 3 条开了 App Group。
3. **改代码兜底（最稳）**：把 `CastConfig.swift` 里的
   ```swift
   static let defaultHost = "192.168.43.1"
   ```
   改成车机屏幕上显示的那个 IP，重新编译。这个值扩展一定读得到。

开了 App Group（需付费账号，Identifier 里加 `group.com.carcast.sender`，两个 target 的 Signing & Capabilities 都勾上）之后，第 2 条也能生效。

## 五、用起来

1. 车机端先打开 CarCast 车机端，确认左上角有 IP。
2. 手机和车机连同一 Wi-Fi。
3. 手机：控制中心 → 屏幕镜像（或"直播"按钮）→ 选 **CarCast 投屏** → 开始直播。
4. 车机端 1~2 秒内出画。方向不对就按车机端「旋转」。

## 已知情况

- **只投画面，没有声音**。ReplayKit 的 App Audio 已经在 `processSampleBuffer` 里过滤掉了，要加的话在 `SampleHandler` 里接 `.audioApp` 分支，用 `AudioConverter` 转 AAC，再按 `docs/PROTOCOL.md` 的 5/6 号包发出去即可，接收端已经支持。
- **这套 Swift 代码没有在本机编译验证过**（没有 Mac）。逻辑与 Android 端协议一一对应，已在 `docs/PROTOCOL.md` 对齐；如果编译报错，基本是 Xcode 版本 API 差异，报错贴出来就能改。
- ReplayKit 广播在部分 App（受版权保护的视频播放）会黑屏，这是系统限制，绕不过。