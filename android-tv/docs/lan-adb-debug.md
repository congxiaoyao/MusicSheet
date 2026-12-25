# 局域网安装/调试 TV 端（VPN 开着的时候）

记录时间：2026-12-26。机器：开发笔记本；电视：MiTV-MFTR0（Android 14），当前局域网 IP `192.168.31.224:5555`（DHCP 可能变）。

## 为什么会连不上电视

开着 Cisco VPN 时有两层拦截，只改路由是不够的：

1. 路由：VPN 在 `cscotun0` 上抢了 `192.168.31.0/24`，本机到电视的流量进了隧道。
2. 防火墙：`nftables` 的 `ip filter ciscovpn` 链把非白名单的局域网流量直接 drop（INPUT/OUTPUT 都会跳进去）。

验证方法：

```bash
ip route get 192.168.31.224        # 看是不是走了 cscotun0
sudo nft list chain ip filter INPUT | head
sudo nft list chain ip filter OUTPUT | head
```

## 临时放行（不需要关 VPN，也不需要 ESP32）

把局域网路由抢回物理网卡，并只按需放行电视相关端口：

```bash
# 1) 192.168.31.0/24 走 wlo1 而不是 VPN 隧道
sudo ip route replace 192.168.31.0/24 dev wlo1 src 192.168.31.171 table 100
sudo ip rule add to 192.168.31.0/24 table 100 priority 100

# 2) 电视能访问本机 Node 服务（4173）
sudo nft insert rule ip filter INPUT ip saddr 192.168.31.224 ip daddr 192.168.31.171 tcp dport 4173 accept

# 3) 本机能直连电视 ADB（5555）
sudo nft insert rule ip filter OUTPUT ip daddr 192.168.31.224 tcp dport 5555 accept
```

只放行这两个端口即可；不要整段放行 `192.168.31.0/24`（除非只是临时抓包）。

## 启动服务 & 安装最新版

TV 端默认服务器地址就是 `src/main/java/com/musicsheet/tv/data/settings/ServerConfig.kt` 里的 `http://192.168.31.171:4173`。

```bash
# 电脑：启动 MusicSheet Node 服务（电视打开曲子需要它一直运行）
cd /home/cong/AgentProjects/MusicSheet
node server/index.mjs

# 电视：连接 ADB（首次连接需在电视上点“允许 USB 调试”）
adb connect 192.168.31.224:5555
adb devices -l

# 构建 release（离线环境没有 lint jar，需要跳过 lintVital 任务）
cd android-tv
./gradlew :app:assembleRelease --offline \
  -x lintVitalAnalyzeRelease -x lintVitalReportRelease -x lintVitalRelease

# 安装并启动（release 用 ~/.android/debug.keystore 签名，与 debug 包签名一致，可直接 -r 覆盖）
adb -s 192.168.31.224:5555 install -r app/build/outputs/apk/release/app-release.apk
adb -s 192.168.31.224:5555 shell am force-stop com.musicsheet.tv
adb -s 192.168.31.224:5555 shell am start -n com.musicsheet.tv/.MainActivity
```

检查崩溃：

```bash
adb -s 192.168.31.224:5555 logcat -d -b crash -v threadtime | tail -80
adb -s 192.168.31.224:5555 exec-out screencap -p > /tmp/tv.png
```

## 用完恢复 VPN 原先的隔离

```bash
# 按 handle 删除（先用 -a 看 handle 号）
sudo nft -a list chain ip filter INPUT
sudo nft -a list chain ip filter OUTPUT
sudo nft delete rule ip filter INPUT handle <INPUT accept 的 handle>
sudo nft delete rule ip filter OUTPUT handle <OUTPUT accept 的 handle>

sudo ip rule del to 192.168.31.0/24 table 100 priority 100
sudo ip route flush table 100
```

不删除的话：VPN 开着时电视能访问本机 4173、电脑能连电视 ADB，其他局域网流量仍被 VPN 规则拦截。

## ESP32-S2 中转（备选，一般不需要）

如果只是想知道电视 IP / 触发 ADB 授权，且不想动本机防火墙，可以用 `../xdo-hid` 项目那块 LOLIN S2 Mini 做 `USB CDC 串口 ↔ TCP` 透传（临时固件 + 本机 `127.0.0.1:15555` TCP 代理 + `adb connect 127.0.0.1:15555`）。实测能识别电视并完成授权，但 ADB 传大 APK 速度/稳定性不够（2MB 随机数据会卡住），所以最终安装还是走直连。ESP32 实验后已刷回原 `xdohid` 键盘固件。

## TV 音频时钟（2026-12-26 修复）

- `SynthEngine` 原来用 `System.nanoTime()` 墙钟推进 beat，但音频要经过 AudioTrack 缓冲/电视音频管线；MiTV 实测首次播放时“听到的声音”比墙钟晚约 0.65s，暂停后继续约 0.2s。视觉（播放头/方块/键盘）会明显跑在前面。
- 现在 `SynthEngine.renderTimeSec()` 用于 PCM 调度；`SynthEngine.audibleTimeSec()` 用 `AudioTrack.getTimestamp()`（帧位置 + 呈现时间外推；不支持时退回 `playbackHeadPosition`）给 UI 的 `Player.getCurrentBeat()` 做时钟。
- 同步修复了 `SynthRender` 线程崩溃：`stop()` 与后台 `AudioTrack.write(WRITE_BLOCKING)` 竞态导致 `IllegalStateException: Unable to retrieve AudioTrack pointer for write()`。现改为 `WRITE_NON_BLOCKING` + 会话代次 + `stop()` 先 join 渲染线程再释放 AudioTrack。
