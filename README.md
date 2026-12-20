# MAA 秒更

在 Android、Linux 和 Windows 上检查和更新 MAA 明日方舟与 MaaEnd 终末地。三端共用一个[发布页](https://github.com/duojiaxiangcai778/maa-fast-updater/releases/latest)。这是独立的社区工具，下载包不含游戏、个人设置或账号。

| 使用环境 | 下载文件 | 能更新什么 |
| --- | --- | --- |
| Android 9 及以上 | [MAA-fast-updater-1.3.0.apk](https://github.com/duojiaxiangcai778/maa-fast-updater/releases/download/v1.3.0/MAA-fast-updater-1.3.0.apk) | MaaMeow、MaaEnd 的 APK，以及获得 Root 后的 MaaMeow 资源 |
| Linux ARM64 或 x86-64 | [maa-fast-linux.pyz](https://github.com/duojiaxiangcai778/maa-fast-updater/releases/download/v1.3.2/maa-fast-linux.pyz) | Linux 原生包、原生 MAA 资源，或通过 Droidloom 管理 APK 与 MaaMeow 独立资源 |
| Windows x64 | [MaaPcHelper.exe](https://github.com/duojiaxiangcai778/maa-fast-updater/releases/download/v1.3.0/MaaPcHelper.exe) | 多份原生助手、记住路径、离线资源、本机同步和 MaaEnd 稳定版或测试版 |

## Linux

用普通用户运行 `python3 maa-fast-linux.pyz`。需要 Python 3.10 以上，图形界面还需 GTK 4 和 PyGObject。Fedora 可用 `sudo dnf install python3-gobject gtk4`。命令行无需图形库。

安装了 Droidloom 的平板默认显示安卓选项。它调用 `droidloomctl install` 更新相同签名的独立 APK。APK 中的资源随整包更新。Linux 1.3.1 可直接更新 MaaMeow 独立资源。先退出 MaaMeow，在「Droidloom 安卓」里点「更新资源」。通过 Linux 的 pkexec 授权一次后，更新器核对当前用户的 Droidloom 存储、安卓包名和 UID，降至该应用身份再处理官方 ZIP，按内置基线生成增量并原子替换。无需安卓 Root。仅支持标准数据目录、单用户 0 和 MAAPAK v1，不支持带删除标记的旧增量。资源未变时不写入。需要可用的 PolicyKit 图形授权代理。

选择 Linux 原生时，使用上游原生发布包。MAA 包含命令行程序、核心库和资源。MaaEnd 保留官方运行包结构。默认只管理 `~/.local/share/maa-fast-updater/` 下由本工具创建的副本，支持 XDG_DATA_HOME。不要在目标正在运行时更新。已有配置、用户目录和较新的独立资源会被保留。首次安装不覆盖同名的外部目录。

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

Linux 1.3.2 在 Denial 或装有 Droidloom 的桌面上默认使用 GTK 的 Cairo 渲染。再次启动时唤回已有窗口。启动、窗口显示和再次激活的简要记录位于 `~/.local/state/maa-fast-updater/startup.log`，遵循 XDG_STATE_HOME。日志不收集下载地址和账户信息。这是针对移动桌面的兼容性调整，仍需在目标平板验证。

## Android

打开后选择要更新的应用。可以关闭“优先使用已授权的静默安装”，通过系统安装器手动确认。

- **Root** 可用于更新本体及写入 MaaMeow 的独立增量资源。更新前请退出正在执行的自动化任务。
- **Shizuku** 需先启动服务，再在更新器设置里点“连接并授权 Shizuku”。授权后可通过短时用户服务提交已核验的安装包。通过 ADB 启动的 Shizuku 不拥有其他应用的私有目录权限。
- **无障碍安装提示** 可在系统设置中手动开启。只在用户发起安装后提示核对，不读取界面、不模拟点击、不代替权限确认。无需为安装提示申请 Shizuku。

首次安装核对发布摘要、包名和已知官方签名，更新还会核对现有签名与版本。若上游换签，请先核实，勿绕过验证。资源按 APK 内的 `assets/maa_base.pak` 生成 `maa_overlay.pak`，目前支持 MAAPAK v1。MaaEnd 的安卓资源随 APK 更新。

## Windows

运行 `MaaPcHelper.exe`，添加程序路径或拖入快捷方式。先用“检查更新”查看变更，关闭游戏任务后再更新。程序支持记住多个实例、离线安装资源与同版本同步。更多用法见 [Windows 说明](windows/README.md)。

## 从源码构建

- **Android** 使用根目录的 `src/`、`res/` 和 `AndroidManifest.xml`。设置 ANDROID_SDK_ROOT，准备平台 34、Build Tools 34.0.0 和 35.0.0、JDK 17 或 21。以自己的签名库 `maafast.jks` 和环境变量 `MAAFAST_KS_PASS` 运行 `./build.ps1`。构建脚本按摘要校验 Maven Central 的四个 Shizuku 13.1.5 依赖。自签包无法覆盖其他签名的已安装版本。
- **Linux** 运行 `python3 build-linux.py`。单文件输出为 `dist/maa-fast-linux.pyz`。测试用 `python3 -m unittest discover -s tests`。
- **Windows** 在 Windows x64 的 .NET Framework 4.x 环境运行 `windows\build.cmd`。测试用 `windows\tests\run.cmd`，会创建临时测试窗口。

## 来源与许可

本项目使用 [AGPL-3.0](LICENSE)。Android 资源格式实现依据 [MAA-Meow](https://github.com/Aliothmoon/MAA-Meow) 的 MAAPAK 结构，下载策略参考 [Ghost Downloader](https://github.com/XiaoYouChR/Ghost-Downloader-3)。Android 集成 [Shizuku API](https://github.com/RikkaApps/Shizuku-API)（Apache-2.0，见[依赖许可](docs/Shizuku-LICENSE)）。运行时下载的 [MAA](https://github.com/MaaAssistantArknights/MaaAssistantArknights)、[MaaResource](https://github.com/MaaAssistantArknights/MaaResource) 与 [MaaEnd](https://github.com/MaaEnd/MaaEnd) 各自适用上游许可证。
