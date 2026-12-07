# CarCast 投屏协议 v1

一条 TCP 连接，单向推流（手机 → 车机），全大端序。默认端口 **27100**，局域网发现用 UDP **27101**。

设计取向：极简、低延迟、解码侧无脑。不做 RTMP/RTSP/WebRTC 那一套握手，省掉协议栈开销。

## 1. 数据包格式

每个包 = **16 字节固定头 + 变长载荷**。

| 偏移 | 长度 | 字段 | 说明 |
|---|---|---|---|
| 0 | 2 | magic | 固定 `0xCC13` |
| 2 | 1 | version | 当前 `1` |
| 3 | 1 | type | 见下表 |
| 4 | 4 | ptsMs | 该帧的呈现时间戳（毫秒），配置包填 0 |
| 8 | 1 | flags | bit0=关键帧，bit1=配置包 |
| 9 | 1 | rotation | 画面旋转，0/1/2/3 分别代表 0°/90°/180°/270° |
| 10 | 2 | reserved | 保留 |
| 12 | 4 | payloadLength | 载荷字节数，上限 8MB |

载荷长度非法或 magic 不对，接收端直接断链——这是防"连错端口乱发数据"的保护。

## 2. 包类型

| type | 名称 | 方向 | 载荷 |
|---|---|---|---|
| 1 | HELLO | 手机→车机 | `key=value;` 文本，见下 |
| 2 | HELLO_ACK | 车机→手机 | `ok=1;w=1920;h=720;port=27100;v=1` |
| 3 | VIDEO_CSD | 手机→车机 | `[u16 spsLen][sps][u16 ppsLen][pps]` |
| 4 | VIDEO_FRAME | 手机→车机 | 一个 H.264 access unit，**Annex-B** |
| 5 | AUDIO_CSD | 手机→车机 | AAC AudioSpecificConfig 原始字节 |
| 6 | AUDIO_FRAME | 手机→车机 | 一个 AAC 帧 |
| 7 | PING | 双向 | 空 |
| 8 | BYE | 双向 | 空，表示主动结束 |

### HELLO 字段

```
name=Pixel 8;w=1080;h=2400;dpi=420;rot=0;fps=30;audio=aac;v=1
```

- `w/h`：编码分辨率（已按 16 对齐），车机用它初始化解码器
- `rot`：当前握持方向的旋转象限
- `audio`：`aac` 或 `none`

接收端必须**先回 HELLO_ACK 再收帧**，手机端以此判断连接是否真的可用。

## 3. 视频码流约定

- 编码：H.264，baseline/main，无 B 帧（实时优先）。
- 传输格式：**Annex-B**，每个 NAL 前加 `00 00 00 01` 起始码。
  安卓编码器有的输出 AVCC（4 字节长度前缀），发送端负责转成 Annex-B。
- **每个 IDR 帧前必须重复 SPS/PPS**。这样接收端任何时候接上都能解，也不用等下一个配置包。
- 关键帧间隔 ≤ 1 秒（30 帧），用来做丢帧后的自愈。

接收端解码器用 HELLO 的 `w/h` 建 `MediaFormat`，把 `csd-0`/`csd-1` 设成 SPS/PPS（不带起始码），然后逐帧喂 Annex-B 的 access unit。

## 4. 音频

- AAC-LC，44.1kHz 立体声，128kbps。
- `AUDIO_CSD` 载荷就是 `AudioSpecificConfig`（一般 2 字节），接收端据此算采样率和声道数，也可以等解码器输出格式变更事件再建 `AudioTrack`。
- 安卓手机在 Android 10+ 用 `AudioPlaybackCaptureConfiguration` 抓系统播放的声音；更低版本抓不到内录，会自动降级为只投画面。

## 5. 局域网发现

车机每 1.5 秒向所有网卡的广播地址发一个 UDP 包到 **27101**：

```
CARCAST2|<设备名>|<端口>|<屏宽>|<屏高>
```

手机端绑定 27101 收包，按来源 IP 回填地址即可。设备名里的 `|` 和 `;` 会被替换成空格。

## 6. 连接时序

```
手机                                车机
 |---- TCP connect :27100 ---------->|
 |---- HELLO ----------------------->|
 |<----------------------- HELLO_ACK |
 |---- VIDEO_CSD ------------------->|  建解码器
 |---- VIDEO_FRAME (IDR) ----------->|  出画
 |---- VIDEO_FRAME ----------------->|
 |---- ...                           |
 |---- BYE ------------------------->|  正常结束
```

车机只接受一路投屏，新连接会顶掉旧连接。

## 7. 想换协议 / 加平台

改动点只有三处：包头（16 字节）、HELLO 文本、Annex-B 约定。做 Windows / Mac 接收端的话，`MediaCodec` 换成 `VideoToolbox`(mac) 或 `FFmpeg`/`MF`(Windows) 即可，包格式不用动。
`tools/ProtocolSelfTest.java` 里已经覆盖了拆包、AVCC↔Annex-B、CSD 打包解包，改完协议先跑它。