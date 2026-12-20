<div align="center">

# PolarStar 任务管理器

**Windows 桌面任务管理器** — 实时查看 CPU / 内存 / GPU / 磁盘 / 网络与进程、服务、启动项、用户

![PolarStar](src/main/resources/icon.png)

轻量 · 单文件源码 · 原生窗口边框 · 中英双语 · 可替换系统任务管理器

![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)
![Java](https://img.shields.io/badge/Java-8%2B-orange.svg)
![Platform](https://img.shields.io/badge/Platform-Windows%207%20SP1%2B%20x86%20%2F%20x64-blue.svg)
![Deps](https://img.shields.io/badge/deps-JNA%205.x-blue.svg)

</div>

---

## 界面与特性

**界面**

- 使用 Windows 原生窗口边框、圆角与系统阴影，支持原生拖动、缩放与窗口按钮
- 深色 / 浅色主题，内置 7 套配色方案并支持自定义主色
- 设置小窗、右键菜单使用系统原生亚克力模糊；系统不支持时自动回退为纯色
- 支持自定义背景图片：图片清晰铺满，叠一层薄纱让壁纸从界面透出，文字保持可读
- 页面切换带 45fps 过渡动画：主区域缓存静态快照，图表区擦除式显现，避免整页重绘掉帧
- 中英双语即时切换，支持字体族与字体平滑设置
- 完全响应式布局，窗口任意缩放都铺满

**监控能力**

- CPU：利用率、实时主频（含睿频）、物理核心 / 逻辑线程、每个逻辑处理器的负载柱条
- 内存：占用、可用容量、插槽与内存代际信息
- GPU：利用率与显存占用（NVIDIA / AMD / Intel 通用）
- 磁盘：各分区容量与占用率
- 网络：上下行速率
- 进程：PID、名称、CPU%、句柄数、内存，支持结束进程、设置优先级、打开文件位置、在线搜索等右键操作
- 服务、启动项、用户列表管理
- 侧栏实时概览：CPU / 内存 / 磁盘 / 网络迷你曲线

**替换系统任务管理器**

- **默认关闭**，必须在「设置 → 替换系统任务管理器」中手动确认开启
- 开启后，任务栏右键「任务管理器」、Ctrl+Alt+Del 安全界面、Ctrl+Shift+Esc 以及其它调用 `taskmgr.exe` 的入口都会启动 PolarStar 任务管理器
- 通过系统映像重定向（IFEO）实现，**安全模式下同样生效**；关闭后恢复系统自带任务管理器
- 开启 / 关闭需要管理员权限，程序会弹出 UAC 授权提示

**性能与稳定性**

- 性能计数器合并采集、整窗重绘合并节流，数据稳定时不触发多余重绘
- 进程快照通过 `NtQuerySystemInformation` 一次系统调用取全量，不反复启动 `tasklist` / `wmic`
- CPU 实时主频使用常驻 `typeperf` 采集，避免每次刷新启动外部进程
- 外部命令统一限时、合并输出流并登记销毁，退出后不残留孤儿进程
- JNA native 内存显式释放，长时间运行不泄漏

---

## 下载与安装

从 [Releases](https://github.com/OWNER/PolarStar/releases) 下载安装包，例如：

- `PolarStar_Setup_4.18.0.exe`（Windows 安装版，支持 Windows 7 SP1 / 8 / 10 / 11，32 位与 64 位）

> 安装包统一内置 32 位精简 JRE 8 + javaw 启动：32 位 Windows 可直接运行，64 位 Windows 通过 WoW64 运行同一套 32 位运行时。

也可以使用源码直接运行：

```bash
java -jar PerfMonitor.jar
```

> 运行时依赖 JNA，`PerfMonitor.jar` 已内置；直接运行需要本机安装 Java 8+。

---

## 从源码构建

### 环境要求

- 编译源码：JDK 8+（推荐 JDK 21）
- 生成安装包：JDK 8+（`javac` / `jar`）、[Inno Setup 7](https://jrsoftware.org/isdl.php)
- 安装包运行时：准备一份 32 位精简 JRE 8 到 `jre8-x86/`（`bin\javaw.exe` 存在即可；打包脚本会把它封进安装包）

### 编译

```bash
# 需要根目录存在 jna.jar
javac --release 8 -encoding UTF-8 -cp jna.jar -d out PerfMonitor.java
```

或使用脚本：

```bash
build.bat
```

### 打包 Windows 安装包

```bash
package.bat
```

流程：编译 jar → Inno Setup 封装安装包（打入 `jre8-x86/` 32 位精简 JRE 8 与 `PerfMonitor.jar`）。
版本号唯一来源为根目录 `VERSION.txt`，打包成功后自动递增，产物在 `安装包/` 目录。

---

## 项目结构

```
PolarStar/
├── src/main/java/PerfMonitor.java   # 全部源码（单文件，约 11170 行）
├── src/main/resources/icon.png      # 程序图标
├── icon.ico                         # 打包用图标
├── pom.xml                          # Maven 构建配置
├── build.bat / build.sh             # 编译脚本
├── package.bat                      # 一键生成 Windows 安装包
├── setup.iss                        # Inno Setup 安装包脚本
├── run.bat                          # 启动脚本
├── VERSION.txt                      # 版本号唯一来源
├── version_def.iss                  # 自动生成，供 setup.iss 引用
├── jre8-x86/                        # 32 位精简 JRE 8（安装包内置运行时，不随源码提交）
├── assets/                          # README 用图片
├── docs/screenshots/                # 界面截图
└── LICENSE
```

---

## 实现说明

### 进程快照

通过 `NtQuerySystemInformation(SystemProcessInformation)` 一次拿到全部进程的 PID、名称、CPU 时间、内存、线程数与句柄数，按进程位数分别解析 x86 / x64 的 UNICODE 结构体布局。

### CPU 实时主频

`Processor Frequency` 计数器是固定基准值，不反映睿频。实际频率按与任务管理器一致的算法换算：

```
实际频率 = 基准频率 × % Processor Performance ÷ 100
```

### 原生窗口与亚克力

主窗口使用系统原生边框与 DWM 圆角 / 阴影；设置小窗与右键菜单通过 `SetWindowCompositionAttribute` 申请系统原生模糊，失败时回退为纯色圆角面板。所有弹窗圆角由 `gdi32.CreateRoundRectRgn` 设置窗口区域裁剪，避免模糊层从圆角外露出。

### 动画与性能

- 页面切换使用 45fps 定时器，按真实时间换算收敛进度，避免掉帧导致速度不均
- 过渡期间新页面缓存为静态快照，每帧只做贴图、透明度和擦除裁切
- 历史曲线与柱状图保持直接绘制，不做逐点插值，避免曲线抖动

---

## 常见问题

<details>
<summary><b>启动后侧栏硬件信息是空的？</b></summary>

硬件信息在后台线程读取注册表，通常 1～2 秒内显示。长时间空白可能是读取被系统权限或安全软件拦截。

</details>

<details>
<summary><b>GPU 数据显示为 0 或「--」？</b></summary>

依赖 Windows 的 `\GPU Engine(*)\Utilization Percentage` 性能计数器（Windows 10 1709 起提供）。Windows 7 / 8 没有该计数器，程序会改用 `D3DKMTQueryStatistics` 读取 GPU 节点运行时间换算占用率，并尝试用 `nvidia-smi` 补齐 NVIDIA 显卡的数据；虚拟机虚拟显卡（如 VMware SVGA 3D）可能不提供这些统计数据，此时显示「--」。

GPU 温度会依次尝试 D3DKMT（Win8+ 通用）、NVIDIA `nvidia-smi`、AMD ADL（`atiadlxx.dll`，Win7 起可用）与 Intel IGCL（`ControlLib.dll`，需较新的 Intel 驱动）。Windows 7 上的 Intel 核显通常没有公开温度接口，可能仍显示「--」，检测到 Intel 核显时 GPU 页副标题会提示「核显温度可能显示 --」；风扇 / 功耗同样只在支持的驱动与系统上显示。

</details>

<details>
<summary><b>Windows 7 下有哪些功能差异？</b></summary>

- 安装包统一使用内置 32 位 JRE 8 启动（同时兼容 32 / 64 位 Windows 7 及以上系统）
- 主题跟随系统在 Win7 上默认浅色（Win7 没有深色应用模式开关）
- 原生亚克力与深色标题栏是 Win10 1803+ 能力，Win7 自动回退纯色圆角面板与系统原生标题栏
- 启动项禁用采用「备份到 HKCU\Software\PolarStar\StartupBackup 后从 Run 删除」的兼容实现
- GPU 占用率会尝试通过 `D3DKMTQueryStatistics` 读取（VMware 等虚拟显卡可能仍不支持，显示 `--`）
- CPU 利用率、主频、内存、磁盘活动、网络速率、进程 / 服务 / 用户列表均正常工作
- 启动诊断日志位于 `%TEMP%\PolarStar-startup.log`，可查看 GPU 备用采集是否成功

</details>

<details>
<summary><b>自定义背景图片怎么设置？</b></summary>

左下角「设置 → 背景设置」选择图片即可，图片会清晰铺满并叠一层薄纱；浅色与深色主题分别使用白色 / 黑色薄纱。选择文件使用 Windows 原生文件对话框。

</details>

<details>
<summary><b>替换任务管理器后如何恢复？</b></summary>

该功能默认关闭，需要在「设置 → 替换系统任务管理器」中手动确认开启。开启后再次进入设置点击并确认关闭，即可删除系统重定向项，恢复系统自带任务管理器。

</details>

<details>
<summary><b>需要管理员权限吗？</b></summary>

日常监控不需要管理员权限。仅开启 / 关闭「替换系统任务管理器」时需要管理员授权。

</details>

---

## 贡献

欢迎提交 Issue 和 Pull Request：

- 报告 Bug 请附上系统版本、Java 版本与复现步骤
- 功能建议、性能采集、界面交互与配色方案均欢迎参与
- 欢迎补充翻译与文档

---

## 致谢

- [JNA (Java Native Access)](https://github.com/java-native-access/jna) — Windows 原生 API 桥接
- [Inno Setup](https://jrsoftware.org/) — Windows 安装包制作
- [Adoptium](https://adoptium.net/) — JDK 发行

---

## 许可证

[MIT License](LICENSE)

运行时依赖 JNA，JNA 采用 Apache License 2.0 与 LGPL v2.1 双许可。
