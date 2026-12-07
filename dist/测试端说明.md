# CarCast Windows 测试接收端

不上车机也能验证投屏链路：手机照常投，画面直接显示在这台电脑上。

## 三个文件

| 文件 | 说明 |
|---|---|
| `CarCast-WinTest.jar` | 主程序（Java 17+） |
| `CarCast-WinTest.bat` | 双击启动 |
| `setup_ffmpeg.ps1` | 可选，一键下载 ffmpeg（走清华镜像，几秒钟） |

## 怎么跑

1. 双击 `CarCast-WinTest.bat`，窗口里会显示本机 IP，例如 `192.168.1.7`
2. 点「开始监听」
3. 手机上打开 CarCast 发送端，地址填这个 IP，开始投屏
4. 左边就是实时画面，底部显示分辨率、累计帧、实时帧率和码率

画面由 ffmpeg 解码后内嵌显示，不需要额外播放器窗口。

## 找不到 ffmpeg 怎么办

程序会依次找：当前目录 `ffmpeg\bin\ffmpeg.exe` → `C:\AndroidDev\ffmpeg\bin\ffmpeg.exe` → PATH。
都没有就在界面点「选 ffmpeg/ffplay」手动指定，或者右键 `setup_ffmpeg.ps1` → 用 PowerShell 运行。

实在没有 ffmpeg 也不会崩：它会把裸 H.264 码流存成 `carcast-raw.h264`，你还是能从日志确认协议通了。

## 命令行用法（做自动化测试用）

```powershell
# 无界面，纯日志
java -jar CarCast-WinTest.jar --headless --port 27100

# 无界面 + 用 ffmpeg 解到 null，校验码流合法性（解码告警会写到 carcast-decode.log）
java -jar CarCast-WinTest.jar --verify --port 27100
```

## 假手机（不需要真机，验证接收端本身）

```powershell
# 用 ffmpeg 造一段 720x1280 竖屏测试视频
ffmpeg -f lavfi -i "testsrc2=size=720x1280:rate=30:duration=4" -c:v libx264 -profile:v baseline -pix_fmt yuv420p -g 30 test720.h264

# 另开一个窗口，把码流按协议推给接收端
java -cp CarCast-WinTest.jar com.carcast.wintest.MockSender test720.h264 127.0.0.1 27100 720 1280
```

预期结果：接收端日志出现 `握手成功：MockPhone 720x1280`、`收到视频参数`，统计里 120 帧、约 30fps。

## 已知限制

- 只显示视频，音频不播（测试用，音频链路看车机端）
- 接收端不处理旋转（竖屏手机画面就是竖的），车机端会按 rot 摆正