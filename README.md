<div align="center">

# PolarStar

**Windows 桌面性能监视器** — 实时 CPU / 内存 / GPU / 磁盘 / 网络指标与进程列表

![PolarStar](src/main/resources/icon.png)

轻量 · 无需安装 · 单文件运行 · 深浅主题 · 中英双语

![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)

![Java](https://img.shields.io/badge/Java-8%2B-orange.svg)

![Platform](https://img.shields.io/badge/Platform-Windows%20x64-blue.svg)

![Code](https://img.shields.io/badge/code-~3200%20lines-lightgrey.svg)

![Deps](https://img.shields.io/badge/deps-JNA%205.x-blue.svg)

</div>

---

## 📸 界面预览

> 界面为纯 Swing 自绘，无任何 UI 框架依赖。

<div align="center">

|                      深色主题                            |                                                                                                                       浅色主题                      |
| :--------------------------------------------: | :--------------------------------------------: |
| <img width="962" height="572" alt="QQ_2026-12-19_12-20-49" src="https://github.com/user-attachments/assets/14d506ff-5f30-4209-abb6-af11be88e979" />|  <img width="962" height="572" alt="QQ_2026-12-19_12-25-26" src="https://github.com/user-attachments/assets/9851eb34-7a27-491c-b321-c9731cdf0297" />
 |
 

</div>

---

## ✨ 特性

<table><tr><td style="vertical-align:top"><p></p></td></tr></table>

**📊 实时指标**

- CPU 利用率、**实时主频**（含睿频）、物理核心 / 逻辑线程
- 内存占用、可用容量、插槽信息、内存代际（DDR3/4/5）
- GPU 利用率与显存占用（NVIDIA / AMD / Intel 通用）
- 各磁盘分区占用率
- 网络上下行速率
- 全系统进程列表：PID · 名称 · CPU% · 句柄数 · 内存

**🎨 界面**

- 深色 / 浅色主题，**7 套配色方案**，支持自定义主色
- 中英双语即时切换
- 卡片悬停反馈、数值平滑过渡动画
- 完全响应式布局，窗口任意缩放都铺满无留白

</td>  
<td width="50%" valign="top">

**⚙️ 技术特性**

- **单次系统调用**取全量进程快照（`NtQuerySystemInformation`）
- **AMD / Intel 双兼容**：注册表多键名候选 + 实时主频算法
- **无孤儿进程**：外部命令统一登记，退出时销毁
- **OpenGL 渲染管线**：深色标题栏真正生效，窗口移动无白块残留
- **原生内存显式释放**，长时间运行不泄漏
- 收敛式动画：数据稳定后自动停止重绘，**不占 CPU**
- 硬件信息 JNA 直读注册表，启动即刻显示

**📦 兼容性**

- Windows 10 / 11（x64）
- JDK 8+ 即可运行
- 无需管理员权限
- 提供原生 exe 安装包与便携绿色版

</td>  
</tr>  
</table>

---

## 🚀 快速开始

### 方式一：直接运行（推荐）

1. 下载 [Releases](https://github.com/OWNER/PolarStar/releases) 中的 `PolarStar_Setup_1.0.0.exe` 安装  
   —— 或下载 `PolarStar.jar` 便携版
2. 确保已安装 [Java 8+](https://adoptium.net/)
3. 运行：

```bash
java -jar PolarStar.jar
```

### 方式二：自行构建

**Maven（推荐）**

```bash
git clone https://github.com/OWNER/PolarStar.git
cd PolarStar
mvn clean package
java -jar target/PolarStar.jar
```

**免 Maven**

从 [JNA Releases](https://github.com/java-native-access/jna/releases) 下载  
`jna.jar` 与 `jna-platform.jar` 放入 `lib/` 目录，然后：

```bash
# Windows
build.bat

# Linux / macOS
chmod +x build.sh && ./build.sh
```

### 打包 Windows 原生安装包

```bash
package.bat
```

依次完成：编译 jar → `jlink` 生成精简运行时 → `jpackage` 生成原生 exe → Inno Setup 封装。  
需要 **JDK 21+** 与 [Inno Setup 7](https://jrsoftware.org/isdl.php)。

#### 版本号自动递增

版本号唯一来源是根目录的 **`VERSION.txt`**，打包脚本会自动读取并递增：

| 步骤                  | VERSION.txt | 产出的安装包                      |
| ------------------- | ----------- | --------------------------- |
| 初始                  | `1.1.0`     | —                           |
| 第 1 次 `package.bat` | `1.1.0`     | `PolarStar_Setup_1.1.0.exe` |
| 第 2 次 `package.bat` | `1.2.0`     | `PolarStar_Setup_1.2.0.exe` |
| 第 3 次 `package.bat` | `1.3.0`     | `PolarStar_Setup_1.3.0.exe` |

- 递增发生在**打包成功之后**，失败不会消耗版本号
- 递增规则：次版本号 +1，满 10 进位到主版本号（`1.9.0` → `1.10.0`）
- `version_def.iss` 是脚本自动生成的中间文件，供 Inno Setup 的 `#include` 引用

---

## 📁 项目结构

```
PolarStar/
├── src/main/java/PerfMonitor.java   # 全部源码（单文件，约 3200 行）
├── src/main/resources/icon.png      # 程序图标
├── icon.ico                         # 打包用图标
├── pom.xml                          # Maven 构建
├── build.bat / build.sh             # 免 Maven 编译
├── package.bat                      # 一键生成 Windows 安装包（版本号自动 +0.1）
├── run.bat                          # 启动脚本
├── setup.iss                        # Inno Setup 安装包脚本
├── VERSION.txt                      # 版本号唯一来源
├── version_def.iss                  # 自动生成：供 setup.iss 的 #include 引用
├── docs/screenshots/                # 界面截图
└── LICENSE
```

---

## 🧩 实现要点

### 进程快照：一次系统调用取全量

传统做法需反复调用 `tasklist` / `wmic`，慢且容易残留进程。  
本项目直接调用 `NtQuerySystemInformation(SystemProcessInformation)`，  
一次拿到全部进程的 **PID、名称、CPU 时间、内存、线程数、句柄数**。

结构体偏移按 x64 UNICODE 布局固定（`ImageName.Buffer@64`、`pid@80`、`handle@96`），  
进程名按 UTF-16LE 解码。

> 曾保留过一个 ANSI 布局分支（偏移 72/88），但那两处实际是  
> `BasePriority` 与 `InheritedFromUniqueProcessId`，数值恰好能通过  
> 「像合法 pid」的校验，一旦首选探测失败就会导致 PID 与句柄全部读错。  
> 由于进程名按 UTF-16LE 解码本就只可能是 UNICODE 布局，该分支已移除。

### CPU 实时主频：与任务管理器保持一致

Windows 的 `Processor Frequency` 计数器是**固定基准值**，并不反映睿频。  
真实频率需按任务管理器的算法换算：

```
实际频率 = 基准频率 × % Processor Performance ÷ 100
```

实现上用一个常驻 `typeperf` 进程持续采集两个计数器，  
避免每次刷新都启动外部进程（实测可省下每次约 200ms 的进程启动开销）。

### AMD / Intel 双兼容

不同厂商的注册表键名并不一致，例如物理核心数：

| 厂商    | 键名候选                                 |
| ----- | ------------------------------------ |
| Intel | `NumberOfCores`                      |
| AMD   | `~ProcessorCount` / `ProcessorCount` |

程序依次尝试多个候选；**宁可少显示，也绝不显示错误的数值**——  
所有候选都拿不到可信值时，只显示逻辑线程数。

### 资源与稳定性

- 所有外部命令（`typeperf` / `netstat` / `reg`）统一走 `ProcessBuilder`，  
  **合并 stderr + 限时 + 显式关闭流**，避免管道写满导致线程永久阻塞
- JNA 的 `Memory` 属于 native 内存，不受堆压力约束，**必须显式 `close()`**
- 子进程统一登记，窗口关闭时销毁，杜绝孤儿进程残留

### 渲染管线：OpenGL 而非 Direct3D

程序启动时强制使用 **OpenGL 渲染管线**：

```java
System.setProperty("sun.java2d.opengl", "true");
System.setProperty("sun.java2d.d3d", "false");
System.setProperty("sun.java2d.noddraw", "true");
```

原因有两个，都很实际：

1. **深色标题栏**。Java2D 的 D3D 管线会为整个桌面创建一个 DWM 重定向表面  
   （redirection surface），DWM 因此无法把 `DWMWA_USE_IMMERSIVE_DARK_MODE`  
   应用到窗口标题栏上——`DwmSetWindowAttribute` 会返回 `S_OK` 却毫无视觉变化。  
   切到 OpenGL 管线后不再占用该表面，深色标题栏才真正生效。
2. **窗口移动/关闭不残留白块**。D3D 管线下，窗口移动或销毁时若离屏表面  
   没被及时刷新，屏幕上会留下一块白色矩形。OpenGL 管线走 GDI blit，  
   没有这个问题。

> 如果改回 D3D 管线，深色标题栏会失效（标题栏始终是系统浅色）。  
> 代价是 OpenGL 管线在部分老显卡上可能不可用，此时 Java2D 会自动回退到软件渲染。

### 动画：收敛式而非常驻

作为一个性能监视器，自身 CPU 占用必须足够低。因此动画采用**收敛式插值**：

- 真实值写入 `target`，显示值 `shown` 每帧向其靠近（指数收敛，约 300ms 到位）
- 全部收敛后**动画定时器自动停止**，数据稳定时零重绘开销
- 图表历史曲线**刻意不做插值** —— 它是历史轨迹，插值会失真

---

## ❓ 常见问题

<details>

<summary>**启动后侧栏硬件信息是空的？**</summary>

硬件信息在后台线程读取注册表，通常 1～2 秒内显示。  
若长时间空白，多半是读取被系统权限或安全软件拦截。

</details>

<details>

<summary>**双击无反应 / 被安全软件拦截？**</summary>

本程序会枚举系统全部进程的句柄数，这类行为与「进程查看器」特征相近，  
容易触发启发式检测。可在杀毒软件中添加**排除项**后重新运行。

</details>

<details>

<summary>**GPU 数据显示为 0 或「--」？**</summary>

依赖 Windows 的 `\GPU Engine(*)\Utilization Percentage` 性能计数器。  
虚拟机、部分精简版系统或已关闭性能计数器时会取不到值。

</details>

<details>

<summary>**界面下方留有黑边？**</summary>

旧版本使用固定 960×540 逻辑画布 + 等比缩放，窗口比例变化时会出现留白。  
当前版本已改为完全响应式布局，任意缩放都会铺满。

</details>

<details>

<summary>**需要管理员权限吗？**</summary>

不需要。所有采集均使用普通用户可访问的性能计数器与注册表键。

</details>

---

## 🤝 贡献

欢迎提交 Issue 和 Pull Request：

- **报告 Bug** — 请附操作系统版本、Java 版本与复现步骤
- **提交功能** — 性能采集、界面交互、主题配色都欢迎参与
- **改进文档** — 翻译、补充说明、完善 FAQ

---

## 🙏 致谢

- [JNA (Java Native Access)](https://github.com/java-native-access/jna) — Windows 原生 API 桥接
- [Inno Setup](https://jrsoftware.org/) — Windows 安装包制作
- [Adoptium](https://adoptium.net/) — JDK 发行

---

## 📄 许可证

[MIT License](LICENSE)

本项目运行时依赖 JNA，JNA 采用 Apache License 2.0 与 LGPL v2.1 双许可。
