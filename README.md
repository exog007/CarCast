# CarCast —— 手机投屏到安卓车机

一套自己实现的投屏方案：**iPhone / 安卓手机都能把画面投到 Android 7 以上的车机中控屏**，不依赖车机是否支持 Miracast，也不需要 root。

## 这里面有什么

```
CarCast/
├─ dist/                         ← 导出用的成品包（含 zip 整包）
│   ├─ CarCast-receiver.apk
│   ├─ CarCast-sender.apk
│   └─ CarCast-Android-v1.0.zip  ← 两个 apk 打成一个包，方便传手机
├─ out/                          ← 编译输出目录
├─ android/                      ← Android Studio 工程（protocol / receiver / sender 三个模块）
├─ ios/CarCastSender/            ← iPhone 端源码 + project.yml + build_ipa.sh
├─ tools/ProtocolSelfTest.java   ← 协议层自测，纯 JVM 可跑
├─ docs/PROTOCOL.md              ← 协议规格，想改协议或做别的平台客户端看这个
└─ build_apk.ps1                 ← 不开 Studio，一条命令出包
```

关于 **ipa**：iOS 包必须在 macOS 上出（Xcode + 苹果签名链，Windows 无法交叉编译）。两种方式：到 Mac 上执行 `ios/CarCastSender/build_ipa.sh`，或者推到 GitHub 用 Actions 的 macOS runner 编，见下。

## 用 GitHub Actions 出 ipa（不用自己有 Mac）

仓库里已经放好 `.github/workflows/build-ios.yml`：

1. 把这个目录推到 GitHub 仓库（`.github/` 是隐藏目录，别漏）：
   ```bash
   cd CarCast
   git init && git add . && git commit -m "CarCast v1.0"
   git branch -M main
   git remote add origin https://github.com/你的账号/CarCast.git
   git push -u origin main
   ```
2. 进仓库 **Actions** → 左侧 *Build iOS IPA* → **Run workflow**。
3. 跑完在这一次运行页面的底部 **Artifacts** 里下 `CarCast-unsigned-ipa`，解压就是 `CarCast-unsigned.ipa`。

出来的包是**未签名**的，苹果不可能装未签名应用，所以还要用自己的 Apple ID 重签一次：

- **Sideloadly**（Windows/Mac 都有，最省事）：手机连电脑，把 ipa 拖进去，填 Apple ID，Start。7 天有效期。
- **AltStore**：装 AltServer 到电脑，同一 Wi-Fi 下自动续签。
- **爱思助手**：工具箱 → IPA 签名 → 用 Apple ID 签。

想直接在 CI 里出已签名包，就在仓库 Settings → Secrets 里加这几个，然后 Run workflow 时勾上 `sign`：

| Secret | 内容 |
|---|---|
| `BUILD_CERTIFICATE_BASE64` | 导出的 `.p12` 证书，`base64 -i cert.p12 \| pbcopy` |
| `P12_PASSWORD` | p12 导出密码 |
| `KEYCHAIN_PASSWORD` | 随便一个临时密码 |
| `PROVISIONING_PROFILE_BASE64` | `.mobileprovision` 的 base64 |
| `APPLE_TEAM_ID` | 10 位 Team ID |

免费账号每月 2000 分钟额度，macOS runner 按 10 倍计费，等于约 200 分钟，一次构建 3~5 分钟，够你折腾几十次。

## 怎么用

1. 车机装 `CarCast-receiver.apk`，打开。屏幕左上角会显示 **本机 IP:27100**，中间提示"等待手机投屏"。
2. 手机和车机连**同一个 Wi-Fi**；车里没有 Wi-Fi 就用手机开热点，让车机连热点（这时车机 IP 通常是 `192.168.43.x`）。
3. 手机装对应版本：
   - **安卓**：装 `CarCast-sender.apk`，打开后会自动发现车机，点"开始投屏"，允许录屏权限。
   - **iPhone**：见 `ios/CarCastSender/SETUP.md`，用 Xcode 编译自签安装后，从控制中心「屏幕镜像/开始直播」发起。
4. 画面方向不对，按车机端左上角的「旋转」按钮，一次转 90°。

## 画质档位（480P / 720P / 1080P，15~60 帧）

**档位在车机端选**，手机端自动跟随，两端都是同一个包，不用为了画质重装：

- 车机（接收端）窗口顶部有两个下拉框：分辨率 `480P / 720P / 1080P / 原始`，帧率 `15 / 24 / 30 / 60`，选完会记在本机，下次打开还是这个值。
- 手机握手时，车机在 `HELLO_ACK` 里回 `maxdim`（最长边像素，0=不限）和 `fps`。手机按这个上限重算尺寸、必要时重新握手一次，再按新尺寸开编码器（码率也按分辨率重算，720P 约 3Mbps，1080P 约 6Mbps）。
- iOS 这么做是因为免费账号自签拿不到 App Group，广播扩展读不到 App 里填的档位；改由车机下发，一个 ipa 就能覆盖 480p30 / 720p30 / 720p60 / 1080p30 / 1080p60 全部组合。
- 安卓发送端自己也有档位选择；两边设置不同时，取更严的那个（谁小听谁）。

## 先在 Windows 上测试（不用上车机）

`dist\CarCast-WinTest.zip` 是专门用来验证链路的：

1. 解压后双击 `CarCast-WinTest.bat`，窗口里会显示本机 IP
2. 点「开始监听」
3. 手机端地址填这个 IP 开始投屏，画面直接出现在窗口左边，右侧是日志和实时 fps / 码率

画面由 ffmpeg 解码后内嵌显示。没有 ffmpeg 就跑一下 `setup_ffmpeg.ps1`（走清华镜像，几秒下完），或者手动指定 ffmpeg.exe。

## 挂后台 / 只投一个 App

**投屏期间可以随便切 App**。投屏跑在前台服务里，按 Home、锁屏外切来切去都不会断，车机画面跟着手机当前画面走，不会停留在 CarCast 自己的界面上。

**只投某一个 App**（手机同时还能干别的）：这是系统能力，Android 14（API 34）及以上才有。点"开始投屏"后，系统弹窗里选 **「单个应用」** 而不是「整个屏幕」，再挑一个 App 就行。

- 被选中的 App 切到后台后，投出去的内容会停住或变黑（系统行为，不同机型略有差异），不会泄露你之后的操作。
- 切换成别的 App 继续投，需要重新开始一次投屏。
- 采集区域尺寸变化时（选单应用、切目标 App、手机旋转），发送端会自动重新握手并按新尺寸重建编码器，车机端同步重建解码器，不会出现拉伸变形。

Android 7~13 没有单应用采集接口，只能整屏镜像——想只投一个 App 只能上 14+。

## 已实现的能力

- **H.264 硬编硬解**，走设备编解码器，CPU 占用低，延迟大概 100~200ms 量级（取决于车机芯片和 Wi-Fi）。
- **局域网自动发现**：车机每 1.5 秒广播一次，手机端打开就能看到，不用手抄 IP。
- **自适应比例 + 四向旋转**：竖屏手机投到横屏车机，自动按比例居中，也可以手动转。
- **声音**：安卓手机在 Android 10 及以上可以把手机正在播的声音一起送过去（系统内录）；车机端可一键静音。
- **断线自恢复**：接收端每秒一个 IDR，丢帧后 1 秒内自动恢复画面。
- **单文件体积 30 KB 出头**，不用任何第三方库，也不用 AndroidX。

## 已知限制（先说清楚，别踩坑）

- **iOS 端只有源码，没有编译好的 ipa**：这台机器是 Windows，没有 Xcode。代码是完整的，需要在 Mac 上按 `SETUP.md` 建两个 target 编一次。
- **iOS 端目前只投画面，不投声音**：协议里已经预留 AAC 通道（`docs/PROTOCOL.md` 的 5/6 号包），加音频只是把 `AudioConverter` 接到同一套包格式上。
- **车机必须是 Android 7+ 且允许装第三方 APK**，部分车厂系统锁了安装权限，那就得先想办法开 ADB。
- **没在真车上跑过**：编解码链路、协议、UI 都通过了编译和逻辑自测，但真正的延迟、兼容性表现取决于你的车机芯片。第一个版本建议先拿一台安卓手机当接收端验一遍。
- 投屏过程中**手机旋转屏幕会导致画面方向变化**，需要重新按车机端「旋转」校正，或者把手机横过来固定住再用。

## 自己改代码

改完 Android 端重新出包（需要 JDK 17+ 和 Android SDK，脚本会自动找 `ANDROID_HOME`）：

```powershell
cd CarCast
.\build_apk.ps1                 # 两个都编
.\build_apk.ps1 -Module sender  # 只编发送端
```

产物在 `out/`。签名密钥第一次运行会自动生成在 `keystore/carcast.jks`（口令 `carcast123`），要上架或长期发版请换成自己的。

用 Android Studio 打开 `android/` 目录也可以，三个模块的 Gradle 配置都在，`local.properties` 里的 `sdk.dir` 记得改成你本机路径。

> 首次用 `gradlew` 会去 `services.gradle.org` 下 128MB 的 Gradle 发行包，国内很慢。把 `android/gradle/wrapper/gradle-wrapper.properties` 里的 `distributionUrl` 换成镜像即可：`https\://mirrors.cloud.tencent.com/gradle/gradle-8.7-bin.zip`。或者干脆不用 wrapper，本机装个 Gradle 8.7 直接 `gradle :sender:assembleDebug`。

跑协议自测：

```powershell
javac -encoding UTF-8 -d build\selftest tools\ProtocolSelfTest.java android\protocol\src\main\java\com\carcast\proto\*.java
java -cp build\selftest ProtocolSelfTest
```

## 架构一句话版

手机端 `MediaProjection / ReplayKit` 抓屏 → 硬件编码成 H.264 → 私有 TCP 协议（16 字节包头 + Annex-B 码流）推到车机 → 车机 `MediaCodec` 硬解 → `TextureView` 全屏显示。协议细节见 `docs/PROTOCOL.md`。