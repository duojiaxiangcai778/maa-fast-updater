# MAA 秒更

在 Android、Linux 和 Windows 上检查和更新 MAA 明日方舟与 MaaEnd 终末地。三端共用一个[发布页](https://github.com/duojiaxiangcai778/maa-fast-updater/releases/latest)。这是独立的社区工具，下载包不含游戏、个人设置或账号。

| 使用环境 | 下载文件 | 能更新什么 |
| --- | --- | --- |
| Android 9 及以上 | [MAA-fast-updater-1.4.3.apk](https://github.com/duojiaxiangcai778/maa-fast-updater/releases/download/v1.4.5/MAA-fast-updater-1.4.3.apk) | MaaMeow、MaaEnd 的 APK，以及获得 Root 后的 MaaMeow 资源 |
| Linux ARM64 或 x86-64 | [maa-fast-linux.pyz](https://github.com/duojiaxiangcai778/maa-fast-updater/releases/download/v1.4.5/maa-fast-linux.pyz) | Linux 原生包、原生 MAA 资源，或通过 Droidloom 管理 APK 与 MaaMeow 独立资源 |
| Windows x64 | [MaaPcHelper.exe](https://github.com/duojiaxiangcai778/maa-fast-updater/releases/download/v1.4.5/MaaPcHelper.exe) | 逐行启动、并发测速、记住路径、离线资源、本机同步和 MaaEnd 稳定版或测试版 |

## Linux

Linux 1.4.1 支持直接覆盖安装。在平板上选择「安卓助手」，点目标卡片的「更新应用」即可。Droidloom 会保留应用数据，安装时安卓可能重启目标进程。无需先关闭助手，也不会卸载应用或重置整个安卓环境。仅检查版本时不会安装。

「全部更新」只更新当前环境里已识别为安装且有新版的应用。未安装的应用可在对应卡片单独安装。Droidloom 中的应用是最新版本时，点「打开应用」可启动该应用。更新资源仍有独立入口。命令行不依赖 GTK，界面没有增加浏览器或 WebGL 依赖。

1.3.4 的更新任务共用一个带归属标记的暂存目录，持有独占锁后才会使用。正常完成或取消时释放，意外中断留下的普通暂存会在下次更新前清理。若发现 `previous` 恢复材料、未知目录或目录链接，则保留现场并暂停更新。旧版遗留的任意目录不会按名称批量删除。Droidloom 资源写入采用固定暂存文件，正式增量仍以原子替换方式更新。

用普通用户运行 `python3 maa-fast-linux.pyz`。需要 Python 3.10 以上，图形界面还需 GTK 4 和 PyGObject。Fedora 可用 `sudo dnf install python3-gobject gtk4`。命令行无需图形库。

装有 Droidloom 的平板默认显示安卓选项。MaaEnd 资源随 APK 更新。MaaMeow 可在程序运行时单独点「更新资源」，按系统提示完成本次 Linux 管理员授权。秒更核对 Droidloom 存储、包名和 UID 后，以应用身份生成并校验增量，再原子替换。已打开的资源仍可读取，新资源下次加载时生效。应用同时修改资源时保留它刚写入的版本。仅支持标准数据目录、安卓用户 0 和 MAAPAK v1，不支持带删除标记的旧增量。

秒更从 GitHub 官方 API 或官方发布页核实版本、架构、文件大小和 SHA-256。API 限流时，先核对官方标签与内置清单，必要时从该标签的官方文件列表核对摘要。无法确认来源或摘要时不安装。已有 ADB 连接且能唯一识别 Droidloom 时可读取本机版本。同版跳过在线下载，已知的数字版本不会降级。

下载前会读取环境代理或桌面手动 HTTP 代理。公开的正式安装包达到 1 MiB 时，系统代理、官方直连及 11 个 HTTPS 加速站在同一轮采样。每路最多 512 KiB，共用 4.5 秒窗口。按实际吞吐选线，最快线路支持分段时，8 MiB 及以上的包最多同时下载 6 个 4 MiB 分块。已完成的块直接写入对应位置，慢线或失败块单独重试。界面显示线路、进度和速度。关闭下载中的窗口后，已发起的任务在后台继续。

加速站只获取公开安装包的原始发布 URL，可以看到请求方 IP 和包名。版本查询及无固定摘要的资源 ZIP 只从 GitHub 官方地址获取。独立资源同时测试可用的系统代理和官方直连，不混合不同快照。安装包摘要不符时丢弃错误副本，重新通过官方来源获取并校验。

「Linux 原生」只管理 `~/.local/share/maa-fast-updater/` 下由本工具创建的副本，支持 XDG_DATA_HOME。先展开并核验新版，再切换整个目录。正在运行的进程可继续读取已打开的文件，下次启动使用新版。保留已知配置、用户目录和更新的独立资源。不会覆盖同名的外部目录。

```sh
python3 maa-fast-linux.pyz check maa
python3 maa-fast-linux.pyz install maa
python3 maa-fast-linux.pyz resources maa
python3 maa-fast-linux.pyz install end
python3 maa-fast-linux.pyz install meow
python3 maa-fast-linux.pyz resources meow
python3 maa-fast-linux.pyz install end-apk
python3 maa-fast-linux.pyz status
```

离线安装示例为 `python3 maa-fast-linux.pyz install meow --offline MaaMeow-v0.30.2-arm64-v8a.apk`。只接受内置清单记录的版本、原始文件名、架构、长度和 SHA-256。在线本体更新按 GitHub 官方 Release 摘要复核。资源通过官方 MaaResource 的 HTTPS 地址获取，在暂存目录校验和合并，拒绝版本回退与目录穿越。

## 启动诊断

Linux 1.3.2 在 Denial 或装有 Droidloom 的桌面上默认使用 GTK 的 Cairo 渲染。再次启动时唤回已有窗口。启动、窗口显示和再次激活的简要记录位于 `~/.local/state/maa-fast-updater/startup.log`，遵循 XDG_STATE_HOME。日志不收集下载地址和账户信息。Linux 1.3.3 使用独立的 com.jinjin.MaaFastLinux 窗口标识，避免与安卓秒更混淆。

## Android

1.4.3 在 GitHub API 限流、响应慢或不可用时，通过官方发布页查询正式版本，核对对应架构和 SHA-256。重复刷新时只采用最新一轮结果。

1.4.2 修复部分安卓设备更新 MaaEnd 或 MaaMeow 时出现的 `Unknown option -`。Root 和 Shizuku 静默安装都改为只传入 APK 字节数，由系统从标准输入读取。失败时优先显示安装器返回的原因。覆盖安装新版助手后，点对应应用的更新按钮即可。原安装包仍在缓存且通过校验时会直接复用，无需重新下载。

1.4.1 在应用私有缓存中为 MaaMeow 和 MaaEnd 各保留一份已校验的 APK。启动时按包名、签名和安卓版本号整理旧缓存。下载或校验失败时保留原有可用包，系统安装器仍可读取刚校验的文件。资源检查和更新结束会清理临时 ZIP、增量副本及分片，资源日志最多 256 KiB。不会清理手机的下载目录、聊天附件、正式资源或用户设置。

1.4.0 沿用「打开应用」，使用与 Windows 版一致的浅蓝卡片和状态标记。本体和资源下载同时测试系统代理、官方直连与 HTTPS 加速站。每条线路最多采样 512 KiB，共用 4.5 秒测速窗口，按实测速度排序，同速时优先系统代理。支持分段的大包可单独重试失败块；整包回退沿用本轮排名。VPN 的接管范围由 Android 系统和 VPN 配置决定。

打开后选择要更新的应用。可以关闭“优先使用已授权的静默安装”，通过系统安装器手动确认。

- **Root** 可用于更新本体及写入 MaaMeow 的独立增量资源。更新前请退出正在执行的自动化任务。
- **Shizuku** 需先启动服务，再在更新器设置里点“连接并授权 Shizuku”。授权后可通过短时用户服务提交已核验的安装包。通过 ADB 启动的 Shizuku 不拥有其他应用的私有目录权限。
- **无障碍安装提示** 可在系统设置中手动开启。只在用户发起安装后提示核对，不读取界面、不模拟点击、不代替权限确认。无需为安装提示申请 Shizuku。

首次安装核对发布摘要、包名和已知官方签名，更新还会核对现有签名与版本。若上游换签，请先核实，勿绕过验证。资源按 APK 内的 `assets/maa_base.pak` 生成 `maa_overlay.pak`，目前支持 MAAPAK v1。MaaEnd 的安卓资源随 APK 更新。

## Windows

Windows 2.5.1 在 `%LOCALAPPDATA%\MaaPcHelper\Backups` 为各安装实例分别保留最近一次成功变更前的差异 ZIP。安装目录旁不再生成带时间戳的备份。无变化时原包不动，失败时尝试回退，未恢复完整的材料会单独保留。两个产品各保留一个可识别的最新整包，另保留一份离线资源。可运行 `MaaPcHelper.exe --clean-cache` 仅清理助手自己的缓存。

Windows 2.5.0 可在每行直接启动对应实例。下载时同时测试系统代理、官方直连及可用加速站，优先使用实测最快的线路。运行 `MaaPcHelper.exe`，添加程序路径或拖入快捷方式。先用“检查更新”查看变更，关闭游戏任务后再更新。程序支持记住多个实例、离线安装资源与同版本同步。更多用法见 [Windows 说明](windows/README.md)。

## 从源码构建

Linux 回归测试使用 `python3 -m unittest discover -s tests`。测试不访问外网。覆盖并发选线、断块重试、官方摘要、覆盖安装、资源并发写入和暂存回退。文件锁、打开的资源句柄与目录交换需要在 Linux 上验证。

安装回归测试位于 `tests/AndroidInstallTest.java`。按下方相同的类路径运行 `com.jinjin.maafast.AndroidInstallTest`，无需传参或连接手机。检查 Root 文件重定向、Shizuku 用户范围、输入长度和安装结果判定，覆盖单独的横杠导致的解析异常。

`tests/AndroidCacheTest.java` 可用同一类路径运行 `com.jinjin.maafast.AndroidCacheTest`，传入一个尚不存在的测试目录。覆盖版本轮换、下载失败、校验失败、资源清理、日志上限及并发访问。

安卓下载回归测试位于 <code>tests/AndroidDownloadTest.java</code>。编译后在独立 JVM 运行 <code>com.jinjin.maafast.AndroidDownloadTest</code>，类路径包含测试类、构建生成的 classes.jar 与 Android 34 的 android.jar，参数为一个尚不存在的测试文件路径。测试使用模拟 HTTPS 响应，验证同时采样、代理失败、直连补块和最终文件内容。

- **Android** 使用根目录的 `src/`、`res/` 和 `AndroidManifest.xml`。设置 ANDROID_SDK_ROOT，准备平台 34、Build Tools 34.0.0 和 35.0.0、JDK 17 或 21。以自己的签名库 `maafast.jks` 和环境变量 `MAAFAST_KS_PASS` 运行 `./build.ps1`。构建脚本按摘要校验 Maven Central 的四个 Shizuku 13.1.5 依赖。自签包无法覆盖其他签名的已安装版本。
- **Linux** 运行 `python3 build-linux.py`。单文件输出为 `dist/maa-fast-linux.pyz`。测试用 `python3 -m unittest discover -s tests`。
- **Windows** 在 Windows x64 的 .NET Framework 4.x 环境运行 `windows\build.cmd`。测试用 `windows\tests\run.cmd`，会创建临时测试窗口。

## 来源与许可

本项目使用 [AGPL-3.0](LICENSE)。Android 资源格式实现依据 [MAA-Meow](https://github.com/Aliothmoon/MAA-Meow) 的 MAAPAK 结构，下载策略参考 [Ghost Downloader](https://github.com/XiaoYouChR/Ghost-Downloader-3)。Android 集成 [Shizuku API](https://github.com/RikkaApps/Shizuku-API)（Apache-2.0，见[依赖许可](docs/Shizuku-LICENSE)）。运行时下载的 [MAA](https://github.com/MaaAssistantArknights/MaaAssistantArknights)、[MaaResource](https://github.com/MaaAssistantArknights/MaaResource) 与 [MaaEnd](https://github.com/MaaEnd/MaaEnd) 各自适用上游许可证。
