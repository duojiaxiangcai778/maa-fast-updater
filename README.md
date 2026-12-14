# MAA 秒更（MAA Fast Updater）

安卓端一键更新器：把 **MAA 明日方舟（MaaMeow）** 和 **MaaEnd 终末地（MaaFwApp）** 的**本体 + 资源**更新，
从「App 内直连 GitHub 慢速下载」换成「并发探路 + 多线程分块下载 + root 静默安装」。

![界面](docs/screenshots/app.png)

- 包名：`com.jinjin.maafast`
- 当前版本：**1.2.1**（versionCode 5），安装包在仓库根 `MAA秒更-1.2.1.apk`
- 零依赖构建：只用 aapt2 / javac / d8 / apksigner，不需要 Gradle、AndroidX、Kotlin

## 它能解决什么

| 痛点 | 这里的做法 |
|---|---|
| GitHub 直连只有 0.02–0.04 MB/s | 11 个公共加速站并发探测，谁先给合格响应谁上 |
| 加速站快慢差 10 倍，固定顺序总吃最慢那条 | 再用 700 KB 采样测真实吞吐，按实测排序；下载中掉速自动换站 |
| 单线程跑不满带宽 | 大包按 Range 分 8 路并行，`RandomAccessFile` 按偏移直写（无需合并） |
| 装完 APK 后 MAA 仍提示「资源要更新」 | 自己生成 MAA 0.30+ 的增量资源包 `maa_overlay.pak` |
| 点安装器一遍遍确认 | root 静默安装（无 root 时回退系统安装器） |

实测（OnePlus 23046RP50C / Android 15 / KernelSU）：

| 场景 | 改前 | 改后 |
|---|---|---|
| 资源包 14.6 MB | 52.5 s（0.27 MB/s） | 8.5 s（1.8 MB/s），另一时段 14.7 s |
| 本体包 203.8 MB | 单流 1.45 MB/s（约 140 s） | **20.5 s（≈10.4 MB/s）** |

## 为什么「本体更新 ≠ 资源更新」

MAA 0.30+ 的资源由两层组成：

```
APK 内 assets/maa_base.pak        ← 基线（随 APK 发布，只读）
files/maa/ro/maa_overlay.pak      ← 增量层（App 私有目录，可写）
```

MAA 比的是**资源仓库最新版本** vs **本地 pak 里的版本戳**（`resource/version.json` 的 `last_updated`），
跟 APK 版本无关。所以只更新 APK，MAA 仍然会提示「资源要更新」。

本工具的做法与官方同构：下载 `MaaResource` 的 `main.zip`，只把与基线**不同**的文件打成
MAAPAK v1 delta 包写进 overlay，版本戳取 zip 里的 `last_updated`。实测 5,458 个文件里通常只有 1–2 个不同，
产物约 28 KB。

![MAA 侧资源版本](docs/screenshots/maa-resource.png)

## 关键技术点

- **MAAPAK v1 读写**：`PackFormat` / `PackWriter` / `PackIndexReader` 三个类实现了 header(96B)、
  字符串池、文件/目录/子项表、按扩展名的 stored/deflate 与 16KB/64B/8B 对齐。
- **App 内 su 的挂载命名空间**：在 KernelSU 上，从 App 里 `su -c` 看到的 `/data/data` 是被遮蔽的视图，
  `mkdir -p` 会新建一个 root 所有的影子目录，写完「成功」但目标 App 看不到。
  所有跨 App 的 root 文件操作都走 `nsenter -t 1 -m -- sh -c '…'` 进 init 命名空间。
- **写入判定不能用 `ls`**：目标不存在时 `ls` 的报错文本里也含文件名，会造成「假成功」；
  改用 `stat -c` 比对字节数，再读回比版本戳。
- **下载加速**：借鉴 [Ghost-Downloader-3](https://github.com/XiaoYouChR/Ghost-Downloader-3) 的思路——
  候选站点并发探测（只取 1 字节）、采样测吞吐后只对**实测快**的站点分块、
  每块独立重试换站、已完成块不重下、分片直写不合并。

## 构建

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
```

需要 Android SDK（build-tools 34/35、platform android-34）与 JDK 8+。

**签名密钥不在仓库里**：把 keystore 放到项目根 `maafast.jks`，并在
`maafast.keystore.properties`（已 gitignore）写 `pass=你的口令`，或设置环境变量 `MAAFAST_KS_PASS`。
用自己的密钥构建出来的包与本仓库的 APK 签名不同，无法覆盖升级——这是预期行为。

已知构建坑（脚本里已处理）：aapt2 对中文路径不稳 → 在 ASCII 目录构建；`build.ps1` 含中文需 UTF-8 BOM；
build-tools 34 的 d8 解析本工程类会 NPE → 用 35 的 d8.jar 直调；keytool 往 stderr 打提示会被当成致命错误。

## 使用

1. 安装 `MAA秒更-1.2.1.apk`；
2. 首次静默安装需要你在 KernelSU / SukiSU 里给本应用 root 授权（授权前会走系统安装器，需要点一次允许）；
3. 打开后卡片显示「已装 → 最新」与「资源 本地 → 线上」：
   - 本体落后：按钮是「一键更新到 x.x.x」（装完自动接着补资源）
   - 本体最新、资源落后：按钮是「更新资源」
   - 都最新：按钮是「打开应用」，长按可强制重装（修坏包）
4. 底部「全部更新」按顺序处理两个应用与 MAA 的资源。

## 限制

- **资源更新需要 root**：`maa_overlay.pak` 只能写进 MAA 的应用私有目录。
- 公共加速站单站吞吐在 3 MB/s 上下且波动大，速度上限取决于中转站，不是你的带宽。
- 只支持 MAAPAK v1；上游若改格式需要重新对齐。
- MaaEnd 的资源在 APK 的 `assets/pi.zip` 里，装完本体即完成，没有独立通道。

## 许可证与出处

本仓库以 **AGPL-3.0** 发布（见 `LICENSE`）。

- MAAPAK v1 的二进制布局与打包规则对齐 [Aliothmoon/MAA-Meow](https://github.com/Aliothmoon/MAA-Meow)
  （AGPL-3.0）的 `pack-format/PackFormat.kt` 与 `data/datasource/ResourcePackRepacker.kt`，
  `PackFormat.java` / `PackWriter.java` / `PackIndexReader.java` 是其实践的 Java 移植。
- 下载加速策略参考 [XiaoYouChR/Ghost-Downloader-3](https://github.com/XiaoYouChR/Ghost-Downloader-3)
  （GPL-3.0）的 `features/github_pack`，为思路借鉴与独立实现。

本项目是个人自用工具，与 MAA / MaaMeow / MaaEnd 官方无关；使用时请遵守相关游戏与社区的服务条款。
