import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.ptr.PointerByReference;
import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.prefs.Preferences;
import javax.imageio.ImageIO;

/**
 * PolarStar 任务管理器 - 16:9 横屏 · 专业数据面板
 * 自绘逻辑画布(960x540) + 整体等比缩放：任意窗口/全屏下不变形、不留白
 * CPU / RAM / GPU / 磁盘 / 网络 + 每线程占用 + 进程列表
 * 双主题（自动跟随 Windows）+ 自定义背景；纯 JDK，零第三方依赖，Java 8+ / x86 / x64
 *
 * 【维护约定】每次更新本软件（改代码 / 重新打包 / 改名称或版本）后，必须同步更新项目内记忆：
 *   .workbuddy/memory/MEMORY.md、.workbuddy/memory/TRAE_MEMORY.md、
 *   .workbuddy/memory/ 下当日日志、【AI继承】先读我.md，
 *   以及源码镜像 开源包/PolarStar/src/main/java/PerfMonitor.java。
 */
public class PerfMonitor extends JFrame {

    /** 配色方案：一套完整的颜色种子，Theme 由它生成 */
    static final class Palette {
        final Color bg, panel, border, grid;
        final Color text, sub, hint;
        final Color cpu, mem, gpu, warn, danger, accent;
        Palette(Color bg, Color panel, Color border, Color grid,
                Color text, Color sub, Color hint,
                Color cpu, Color mem, Color gpu, Color warn, Color danger, Color accent) {
            this.bg = bg; this.panel = panel; this.border = border; this.grid = grid;
            this.text = text; this.sub = sub; this.hint = hint;
            this.cpu = cpu; this.mem = mem; this.gpu = gpu;
            this.warn = warn; this.danger = danger; this.accent = accent;
        }
    }

    /** 一套完整配色；深浅主题共用同一套绘制代码 */
    static final class Theme {
        final boolean light;
        final Color BG_TOP, BG_BOTTOM, SIDEBAR, PANEL, BORDER, GRID;
        final Color TEXT, SUBTEXT, HINT;
        final Color CPU, GPU, MEM, WARN, DANGER, ACCENT;
        final Color BUTTON_BG, BUTTON_BORDER;
        final Color SCRIM_L, SCRIM_R, SCRIM_TOP_L, SCRIM_TOP_R;
        /** 面板投影色（预计算，避免每帧 new Color） */
        final Color shadow;

        Theme(boolean light, Palette p) {
            this.light = light;
            BG_TOP = p.bg; BG_BOTTOM = p.bg;
            SIDEBAR = p.panel; PANEL = p.panel; BORDER = p.border; GRID = p.grid;
            TEXT = p.text; SUBTEXT = p.sub; HINT = p.hint;
            CPU = p.cpu; GPU = p.gpu; MEM = p.mem; WARN = p.warn; DANGER = p.danger; ACCENT = p.accent;
            BUTTON_BG = light ? new Color(240, 240, 240) : new Color(14, 14, 15);
            BUTTON_BORDER = p.border;
            // 自定义壁纸上的遮罩：面板自身有不透明底色，文字可读性不依赖遮罩。
            // 卡片 2308 起改为纯透，遮罩只剩「给顶部无托底文字保对比度」的职责，
            // 主体层尽量轻。深色模式用黑遮罩（压暗图片），若 alpha 偏大壁纸会明显发暗
            // （用户反馈：深色主题下壁纸比浅色主题暗得多），故主体只留极淡的一层。
            int scrimA = light ? 48 : 12;
            int topA = light ? 92 : 88;
            SCRIM_L = light ? new Color(255, 255, 255, scrimA) : new Color(0, 0, 0, scrimA);
            SCRIM_R = SCRIM_L;
            SCRIM_TOP_L = light ? new Color(255, 255, 255, topA) : new Color(0, 0, 0, topA);
            SCRIM_TOP_R = SCRIM_TOP_L;
            shadow = light ? new Color(0, 0, 0, 16) : new Color(0, 0, 0, 90);

        }
    }

    // 预设方案 ID
    private static final String[] PALETTE_IDS = {"mono", "amber", "phosphor", "classic", "ocean", "paper", "custom"};
    private static final String[] PALETTE_ZH = {"黑白灰", "琥珀终端", "磷光绿", "经典仪表盘", "深海蓝", "复古纸面", "自定义主色"};
    private static final String[] PALETTE_EN = {"Monochrome", "Amber CRT", "Phosphor", "Classic", "Ocean", "Paper", "Custom"};

    // 默认字体（微软雅黑）。可在右上角「字体」按钮中切换，偏好持久化。
    // MONO 用于英文/数字，CJK 用于含中文的字符串；选西文字体时中文自动回退微软雅黑，避免方块。
    private static String MONO = "Microsoft YaHei";
    /** 用户在字体面板里选的字体族；WinUI · 云母主题固定使用 Segoe UI（Win11 招牌字体） */
    private static String userFont = "Microsoft YaHei";
    private static String CJK = "Microsoft YaHei";
    /** 文本平滑（字体抗锯齿）：默认关，硬边缘最锐利；可在字体面板中开启 */
    private static boolean textAntialias = false;
    /** 文字外发光强度：历史设置项。2307 起渲染路径强制关闭，避免卡片动画期间持续生成辉光位图 */
    private static int textGlow = 0;

    /** 可切换字体：{中文显示名, 英文显示名, Java family, 是否含中文字形} */
    private static final String[][] FONT_CHOICES = {
            {"微软雅黑",    "Microsoft YaHei",   "Microsoft YaHei",   "1"},
            {"微软雅黑 UI", "Microsoft YaHei UI", "Microsoft YaHei UI", "1"},
            {"等线",        "DengXian",           "DengXian",           "1"},
            {"黑体",        "SimHei",             "SimHei",             "1"},
            {"宋体",        "SimSun",             "SimSun",             "1"},
            {"楷体",        "KaiTi",              "KaiTi",              "1"},
            {"Consolas",    "Consolas",           "Consolas",           "0"},
            {"Arial",       "Arial",              "Arial",              "0"},
            {"Segoe UI",    "Segoe UI",           "Segoe UI",           "0"}
    };

    // ------------------------------------------------------------------
    // 字体解析
    // ------------------------------------------------------------------
    /**
     * 字体实例缓存：避免每帧 new Font 造成 GC 压力（绘制路径高频调用）。
     * 视觉表现与每次 new Font 完全一致，只是省掉重复分配。
     */
    private static final java.util.Map<String, Font> FONT_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    /** 获取缓存的字体实例 */
    private static Font cachedFont(String family, int style, int size) {
        String key = family + '|' + style + '|' + size;
        Font f = FONT_CACHE.get(key);
        if (f == null) {
            f = new Font(family, style, size);
            FONT_CACHE.put(key, f);
        }
        return f;
    }

    private static final int LW = 960, LH = 540; // 逻辑画布基准尺寸（仅用于最小窗口与比例参考）

    private volatile Theme theme;
    private String themeMode = "auto";

    // ---- 自绘标题栏：窗口交互状态 ----
    /** 最大化前记录的窗口尺寸与位置，用于还原 */
    private int restoreX, restoreY, restoreW, restoreH;
    private String paletteId = "mono";          // 当前配色方案
    private int customAccent = 0x4A90D9;        // 自定义主色 RGB
    private boolean langZh = true;   // true=中文 / false=英文
    /** 静态上下文用的语言标记（窗口标题采集是静态方法） */
    private static volatile boolean langZhStatic = true;

    private BufferedImage bgBase;
    private BufferedImage sourceImage;

    private Object osBean;
    private Method mTotalMem, mFreeMem, mCpuLoad;

    private final double[] cpuHistory = new double[60];
    private final double[] memHistory = new double[60];
    private final double[] gpuHistory = new double[60];
    /** WinUI 性能中心：CPU 实时频率历史（归一化 0~1，按基准速度 1.5 倍为满量程） */
    private final double[] freqHistory = new double[60];
    /** WinUI 性能中心：磁盘活动时间 / 网络上下行速率的真实采样历史（归一化 0~1） */
    private final double[] diskHistory = new double[60];
    private final double[] netRecvHistory = new double[60];
    private final double[] netSentHistory = new double[60];
    /** 上一帧历史快照：新采样到来时在旧值与新值之间做平滑过渡，图表不再每秒硬跳 */
    /** 磁盘活动时间 0~1，-1=计数器不可用（不合成假数据） */
    private volatile double diskVal = -1;
    /** 网络实时速率（字节/秒），-1=尚未取到 */
    private volatile long netRecvRate = -1, netSentRate = -1;

    /** 系统运行时长（秒，开机至今），-1 = 尚未取到 */
    private static volatile long sysUptimeSec = -1;
    /** 上次刷新运行时的时刻（毫秒），用于 1 秒节流 */
    private static volatile long sysUptimeStamp = 0;

    /**
     * 查询系统开机时长（秒）。
     *
     * 用 kernel32 的 GetTickCount64：Windows 自系统启动以来的毫秒数。
     * 已与 WMI 的 Win32_OperatingSystem.LastBootUpTime 核对过，两者在
     * 同一时刻的读数一致（含待机时间的口径也一致）。
     *
     * 注意：不能用 ManagementFactory.getRuntimeMXBean().getUptime()——
     * 那是 JVM 运行时长，每次启动软件都会从 0 开始算，不是开机时长。
     */
    private static long querySystemUptimeSec() {
        try {
            long tick = Kernel32Api.INSTANCE.GetTickCount64();
            if (tick > 0) return tick / 1000L;
        } catch (Throwable ignored) { }
        return -1;
    }

    /** 带 1 秒节流的系统运行时长（秒） */
    private static long systemUptimeSec() {
        long now = System.currentTimeMillis();
        if (sysUptimeSec < 0 || now - sysUptimeStamp >= 1000) {
            long v = querySystemUptimeSec();
            if (v >= 0) {
                sysUptimeSec = v;
                sysUptimeStamp = now;
            }
        }
        return sysUptimeSec;
    }

    // ------------------------------------------------------------------
    // 硬件传感器（真实读数，读不到就留 -1 显示 "--"）
    // ------------------------------------------------------------------
    /** GPU 温度（°C），来自 D3DKMT ADAPTER_PERFDATA（驱动上报，跨 NVIDIA/AMD/Intel） */
    private volatile double gpuTempC = -1;
    /** GPU 风扇转速（%），来自 nvidia-smi 的 fan.speed；D3DKMT 给的是 rpm */
    private volatile double gpuFanPct = -1;
    /** GPU 风扇转速（rpm），来自 D3DKMT ADAPTER_PERFDATA 的 FanRPM */
    private volatile int gpuFanRpm = -1;
    /** GPU 功耗（W），来自 nvidia-smi 的 power.draw */
    private volatile double gpuPowerW = -1;
    /** GPU 核心频率（MHz），来自 nvidia-smi 的 clocks.current.graphics */
    private volatile double gpuClockMHz = -1;
    /** GPU 显存频率（MHz），来自 D3DKMT ADAPTER_PERFDATA 的 MemoryFrequency */
    private volatile int gpuMemClockMHz = -1;
    /** 机箱风扇转速（rpm）：仅系统提供 WMI Win32_Fan 时才有真实值 */
    /** ACPI 热区温度（°C）：部分主板提供，属环境温度而非 CPU 核心温度 */
    /** WinUI 性能中心：选中设备 0=CPU / 1=RAM / 2=GPU / 3=DISK / 4=NET / 5=进程 / 6..8=启动应用·服务·用户 */
    private volatile int ui2Selected = 0;
    private int ui2Hover = -1;
    /** 表格页（启动应用 / 服务 / 用户）：列表滚动的像素偏移与当前选中行 */
    private volatile int ui2TblScroll = 0;
    private volatile int ui2TblSel = -1;
    /** 进程行内快捷按钮悬停索引：-1=无，0=结束进程 1=打开文件位置 2=更多操作 */
    private int ui2RowBtnHover = -1;
    /** 进程级 IO 速率（PID -> {读 B/s, 写 B/s}），由常驻 PDH 线程更新 */
    private static volatile java.util.Map<Integer, double[]> procIoRates =
            java.util.Collections.emptyMap();
    /** 进程级 TCP 连接数（PID -> 连接数），由 IP Helper API 更新 */
    private static volatile java.util.Map<Integer, Integer> procTcpConns =
            java.util.Collections.emptyMap();

    // ------------------------------------------------------------------
    // WinUI 设备切换过渡动画
    // ------------------------------------------------------------------
    /**
     * 过渡进度：0 = 完全显示旧页，1 = 完全显示新页。
     * 用 AnimValue 做收敛式插值，收敛后自动停止（零常驻开销）。
     */
    private final AnimValue ui2Transition = new AnimValue();
    /** 过渡起点设备索引（旧页） */
    private volatile int ui2From = 0;
    /**
     * 左侧设备列选中指示条的连续位置（浮点索引）。
     * 指示条在两卡之间平滑滑过去，而不是瞬间跳位。
     */
    private final AnimValue ui2SelPos = new AnimValue();

    // 硬件信息（显示文本，按语言由原始值生成）
    private String cpuName = "", cpuSpec = "", gpuName = "", gpuSpec = "";
    private String memName = "", memSpec = "";
    private String cpuModel = "", gpuModel = "", memModel = "", ddrType = "";
    private int cpuCores = 0, cpuThreads = 0;
    /** 物理核心数是否来自可信来源（拓扑 API / 注册表）；false 时显示层只报线程数 */
    private boolean coresReliable = false;
    /**
     * GPU 采集定时器。
     * Win11 上 \GPU Engine(*) 实例可达数百个，单次 typeperf 可能耗时 1~3 秒；
     * 若仍按 2 秒固定间隔采集，后台线程会长期占用 CPU，进而拖累图表刷新。
     * 因此按实测耗时自适应调整间隔。
     */
    private Timer gpuTimer;
    /** 最近一次 GPU 采集是否成功（失败时图表会没有数据，用于自诊断提示） */
    private volatile boolean gpuCollectOk = true;
    /** 最近一次 GPU 采集耗时（毫秒） */
    private volatile long gpuCollectMs = 0;
    /** 当前 UI 缩放比例（1.0 = 100%），非 1.0 说明系统做了 DPI 缩放 */
    private volatile double uiScale = 1.0;
    private long vramBytes = -1, memTotalBytes = 0;
    private boolean hwReady = false;

    // 实时指标
    // 这些字段由后台采集线程写入、由 EDT 读取，必须声明为 volatile：
    // 否则没有 happens-before 保证，EDT 可能永远看不到最新值。
    private volatile double cpuVal = -1, memVal = -1, gpuVal = -1;
    private volatile String memAvail = "", memDetail = "", gpuDetail = "";
    private volatile String clockText = "";

    // 磁盘 / 网络
    private volatile String[] diskRows = new String[0];
    private volatile String netRecv = "--", netSent = "--";
    private long lastRecv = -1, lastSent = -1, lastNetMs = 0;
    /**
     * 网络数据源模式：
     *   true  = typeperf 速率计数器（直接是每秒字节数）
     *   false = netstat 累计值（需差值换算，且计数器重置后需重建基准）
     */
    private volatile boolean netRateMode = true;

    // 每线程 / 进程
    private volatile double[] threadLoads;
    // 原生每逻辑处理器时间快照（NtQuerySystemInformation，不依赖 typeperf/Perflib）
    private long[] prevCpuIdle, prevCpuKernel, prevCpuUser;
    private long prevCpuSampleNs = 0;
    // volatile 保证引用可见性，从而保证被引用的 List 内容安全发布
    private volatile java.util.List<Proc> procs = new java.util.ArrayList<>();
    private volatile int threadScroll = 0;    // CPU 线程列表滚动偏移（行数）

    // 系统级统计
    private volatile int sysProcCount = 0;
    private volatile int sysThreadCount = 0;
    private volatile int sysHandleCount = 0;
    private volatile double cpuFreqGHz = 0;   // CPU 实时主频（单位 MHz，显示端统一 /1000 转 GHz）
    private volatile double cpuMaxFreqGHz = 0; // CPU 标称/最高主频（GHz）
    private volatile long lastFreqUpdateNs = 0; // 最近一次 typeperf 频率有效更新的时间戳

    private String gpuNameText = "显卡";
    private long gpuMemTotal = -1;
    private boolean gpuShared = false;

    // 画布缩放参数（供鼠标命中使用）
    private double viewScale = 1.0;
    private int viewOx = 0, viewOy = 0;

    // 头部按钮（逻辑坐标）
    // 画布宽 960：时钟在 706 之前，三个按钮 712 起，最右到 946（留 14px 边距）

    // 顶部三张指标卡：响应式布局后位置由 computeLayout 计算，仅间距为固定值

    // 进程面板：几何由响应式布局计算，行高为固定值
    private static final int THREAD_ROW_H = 16; // 线程列表行高

    // ==================================================================
    // 响应式布局：按实际像素计算各面板几何，窗口任意尺寸都铺满、无黑边
    // ==================================================================
    /** 一次布局计算的结果：所有面板的矩形 */
    static final class Layout {
        int w, h;                 // 画布实际像素
        int headerH;              // 顶部栏高度
        int sidebarX, sidebarY, sidebarW, sidebarH;
        int mainX, mainW;         // 右侧主区域
        int cardY, cardH, cardW;  // 指标卡行
        int chartY, chartH;       // 图表
        int botY, botH;           // 底部行（线程 / 进程）
        int threadW;              // 线程面板宽
        int footerY;              // 页脚基线
        int btnMenuX;  // 顶部圆形菜单按钮
    }

    private final Layout layout = new Layout();

    /**
     * 计算响应式布局。
     * 原则：左右两栏共享宽度余量；纵向按「指标卡固定高、图表与底行瓜分剩余」分配。
     * 这样无论窗口是宽是扁，内容都填满整个画布，不留黑边。
     */
    private void computeLayout(int w, int h) {
        Layout L = layout;
        L.w = w; L.h = h;
        int pad = 14;       // 外边距
        int gap = 10;       // 面板间距
        L.headerH = 44;

        int top = L.headerH + pad;              // 内容区顶部
        int bottom = h - pad - 18;               // 内容区底部（预留页脚）
        // 内容区高度不能小于 0：窗口极矮时若强行抬高，会让底栏与图表相互重叠
        int contentH = Math.max(0, bottom - top);

        // 顶部：设置按钮已移到左下角，右侧仅菜单按钮
        L.btnMenuX = w - pad;

        // 左侧栏宽度：随窗口按比例增长
        int sideW = (int) Math.round(w * 0.248);
        sideW = Math.max(200, Math.min(300, sideW));
        L.sidebarX = pad; L.sidebarY = top; L.sidebarW = sideW; L.sidebarH = contentH;

        // 右侧主区域
        L.mainX = pad + sideW + gap;
        L.mainW = w - L.mainX - pad;

        // 指标卡行：高度固定 62
        L.cardY = top;
        L.cardH = 62;
        L.cardW = (L.mainW - gap * 2) / 3;

        // 底部行与图表：底部行高度随窗口高度自适应，图表吃掉剩余但不超过上限
        L.chartY = L.cardY + L.cardH + gap;
        int belowChart = bottom - L.chartY;      // 图表下方的可用空间
        // 底栏与图表共享这段空间：先给底栏一个理想值，再保证图表至少有 80px，
        // 且两者之和不超过可用空间，避免窗口很矮时相互重叠
        L.botH = (int) Math.round(belowChart * 0.52);
        L.botH = Math.max(0, Math.min(300, L.botH));
        int minChartH = 80;
        if (belowChart - gap - L.botH < minChartH) {
            L.botH = Math.max(0, belowChart - gap - minChartH);
        }
        L.botY = bottom - L.botH;
        L.chartH = Math.max(0, L.botY - gap - L.chartY);
        // 图表高度上限：避免窗口又高又窄时图表独占、底部面板被挤到可视区外
        int maxChartH = 320;
        if (L.chartH > maxChartH) {
            int over = L.chartH - maxChartH;
            L.chartH = maxChartH;
            L.botH += over;                 // 多余空间给底部行
            L.botY = bottom - L.botH;
        }

        // 底部两栏：线程 / 进程，比例约 4:5
        int botGap = gap;
        int avail = L.mainW - botGap;
        L.threadW = (int) Math.round(avail * 0.435);
        L.threadW = Math.max(180, Math.min(avail - 220, L.threadW));

        L.footerY = h - pad + 1;
    }

    /** 线程面板可见行数（按面板实际高度推算） */
    private int threadVisibleRows() {
        int listH = layout.botH - 30;
        return Math.max(1, listH / THREAD_ROW_H);
    }

    /** 进程面板可见行数（按面板实际高度推算，预留底部提示行空间避免末行被裁切） */
    /**
     * 同步布局：命中检测依赖 layout，而 layout 在 paintComponent 中更新。
     * 窗口尺寸变化到下一次重绘之间存在时间差，这里在事件前主动重算，
     * 保证「刚拖完窗口就点按钮」也能准确命中。
     */
    private void syncLayout() {
        int w = getContentPane().getWidth(), h = getContentPane().getHeight();
        if (w <= 0 || h <= 0) return;
        // 与 paintComponent 完全一致的缩放/画布计算：窗口刚拖完还没重绘时，
        // 命中检测也要用新的缩放，逻辑画布尺寸也要同步，避免点击错位
        double s = Math.min(w / (double) LW, h / (double) LH);
        if (!Double.isFinite(s) || s <= 0) s = 1.0;
        viewScale = s;
        viewOx = 0;
        viewOy = 0;
        int lw = Math.round((float) (w / s)), lh = Math.round((float) (h / s));
        if (layout.w != lw || layout.h != lh) computeLayout(lw, lh);
    }

    /**
     * 请求界面重绘。
     *
     * 定时采样（进程 / 性能计数器）比窗口活得更久：退出瞬间 EDT 上还会收到
     * 最后一批回调，此时根窗格已被 dispose，直接调 getContentPane() 会在
     * EDT 里抛一串未捕获的 NullPointerException。这里统一判空挡掉。
     */
    /** 数据刷新触发的重绘合并节流：最多约 1.4 次/秒，避免多个采集线程各自触发整窗重绘 */
    private final java.util.concurrent.atomic.AtomicBoolean repaintPending =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private volatile long lastUiRepaintNs = 0;

    private void requestRepaint() {
        if (!repaintPending.compareAndSet(false, true)) return;
        SwingUtilities.invokeLater(() -> {
            repaintPending.set(false);
            if (getRootPane() == null) return;      // 窗口已销毁
            long now = System.nanoTime();
            if (now - lastUiRepaintNs < 700_000_000L) return;
            lastUiRepaintNs = now;
            getContentPane().repaint();
        });
    }

    /** 顶部圆形菜单按钮（随窗口宽度右对齐，绘制与命中检测共用同一份） */
    private Rectangle btnMenuRect() {
        int d = 26;
        return new Rectangle(layout.btnMenuX, (layout.headerH - d) / 2, d, d);
    }

    // ---- 下拉菜单：几何、状态与动画 ----
    /** 菜单项：0=背景 1=主题 2=字体 3=语言 */
    private static final int MENU_ITEM_COUNT = 4;
    private static final int MI_W = 176, MI_H = 34, MI_GAP = 3, MI_PAD = 6;
    /** 菜单项文字起始 x（图标区宽度之后） */
    private static final int MI_TEXT_X = 38;
    /** 菜单整体矩形（贴在圆形按钮下方，右对齐到按钮右缘） */
    private Rectangle menuRect() {
        Rectangle b = btnMenuRect();
        int w = MI_PAD * 2 + MI_W;
        int h = MI_PAD * 2 + MENU_ITEM_COUNT * MI_H + (MENU_ITEM_COUNT - 1) * MI_GAP;
        return new Rectangle(b.x + b.width - w, b.y + b.height + 6, w, h);
    }

    /** 单个菜单项矩形（逻辑坐标） */
    private Rectangle menuItemRect(int i) {
        Rectangle m = menuRect();
        return new Rectangle(m.x + MI_PAD, m.y + MI_PAD + i * (MI_H + MI_GAP), MI_W, MI_H);
    }

    /** 菜单是否展开（逻辑状态）；动画进度由 animMenu.shown 驱动 */
    private boolean menuOpen = false;
    /** 菜单展开动画：0=收起 1=完全展开 */
    private final AnimValue animMenu = new AnimValue();
    /** 圆形按钮的悬停动画 */
    private final AnimValue animMenuBtn = new AnimValue();
    /** 四个菜单项的悬停动画 */
    private final AnimValue[] animMenuItems = {
            new AnimValue(), new AnimValue(), new AnimValue(), new AnimValue()
    };

    /** 把菜单相关动画值初始化到 0（AnimValue 默认 -1 会让首帧直接跳到终点，丢失过渡） */
    private void initMenuAnim() {
        // 菜单是即时交互动画：60fps 下用更快的收敛比例，约 150ms 到位，不拖尾、不卡顿
        animMenu.rate = 0.42; animMenuBtn.rate = 0.42;
        animMenu.shown = 0; animMenu.target = 0;
        animMenuBtn.shown = 0; animMenuBtn.target = 0;
        for (AnimValue a : animMenuItems) {
            a.rate = 0.42;
            a.shown = 0; a.target = 0;
        }
    }

    private void openMenu() {
        menuOpen = true;
        animMenu.target = 1.0;
        ensureAnimating();
    }

    private void closeMenu() {
        menuOpen = false;
        animMenu.target = 0.0;
        for (AnimValue a : animMenuItems) a.target = 0.0;
        ensureAnimating();
    }

    /** 执行菜单项对应的动作（先收起菜单，再打开对应设置） */
    private void runMenuItem(int i) {
        closeMenu();
        switch (i) {
            case 0: chooseBackground(); break;
            case 1: chooseTheme(); break;
            case 2: chooseFont(); break;
            case 3: toggleLang(); break;
            default: break;
        }
    }

    /** 线程面板几何（供绘制与命中检测共用） */
    private Rectangle threadRect() {
        return new Rectangle(layout.mainX, layout.botY, layout.threadW, layout.botH);
    }

    // CPU 线程面板：几何由响应式布局计算，行高见 THREAD_ROW_H

    static final class Proc {
        String name;
        int pid;
        long mem;
        double cpu;
        int threads;
        int handles;
        /** 进程磁盘 IO 速率（读+写，字节/秒），由 PDH 进程计数器提供 */
        double diskBps;
        /** 进程持有的 TCP 连接数，由 IP Helper API 提供 */
        int tcpConns;
        /** 会话 ID：0 = 后台服务会话，1 = 交互会话 */
        int sessionId;
        /** 是否为系统进程（关键系统组件），系统进程不允许结束 */
        boolean systemProc;
        /**
         * 是否为 Windows 外壳宿主进程（explorer.exe）。
         * 这个进程同时承载任务栏、桌面和开始菜单，结束它会让整个桌面崩溃，
         * 因此必须识别出来并禁止结束。
         */
        boolean shellHost;
        /** 分类：0=应用 1=后台进程 2=系统进程 */
        int sysKind;
        /** 父进程 PID */
        int ppid;
        /** 显示名（窗口标题优先，其次 exe 名） */
        String displayName;
        Proc(String name, int pid, long mem, double cpu) {
            this.name = name; this.pid = pid; this.mem = mem; this.cpu = cpu;
        }
    }

    public PerfMonitor() {
        super("PolarStar 任务管理器");
        themeMode = loadThemeMode();
        paletteId = loadPaletteId();
        customAccent = loadCustomAccent();
        loadFontPrefs();
        try {
            ownPid = Kernel32Api.INSTANCE.GetCurrentProcessId();
        } catch (Throwable ignored) { }
        initMenuAnim();
        // WinUI 设备列指示条初始指向第一张卡（CPU），
        // shown 直接置 0 而非 -1，避免首帧从"未初始化"跳变。
        ui2SelPos.shown = 0;
        ui2SelPos.target = 0;
        ui2Transition.shown = 1;
        ui2Transition.target = 1;
        theme = resolveTheme();
        langZh = loadLang();
        langZhStatic = langZh;
        setIconImage(loadIcon());
        initMXBean();

        setDefaultCloseOperation(EXIT_ON_CLOSE);

        // 使用系统原生窗口边框：自带圆角、系统阴影、拖动、缩放与最小化/最大化/关闭按钮，
        // 不再自绘无边框窗口，避免系统模糊层与圆角 Region 叠加产生暗边。
        DashPanel dash = new DashPanel();
        setContentPane(dash);

        // 用 pack 让「内容区」精确等于逻辑画布 960x540，viewScale=1.0 原生像素渲染，文字最锐利。
        // 若用 setSize(960,540)，标题栏会吃掉约 40px 高度，画布被缩小到 0.93 倍 → 文字发糊。
        // 注意必须在 setContentPane 之后调用，否则 pack 用的是默认面板尺寸。
        pack();
        setMinimumSize(new Dimension(640, 360));
        setLocationRelativeTo(null);

        rebuildBackground();
        dash.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent e) {
                // 尺寸变化时清掉节流标记，确保最终会重建一次
                bgLastBuild = 0;
                rebuildBackground();
            }
        });

        // 采集防重入：typeperf 等外部命令在异常时可能耗时较久，
        // 若上一次尚未结束就再起一个线程，会造成线程堆积与数据错乱
        final java.util.concurrent.atomic.AtomicBoolean updating = new java.util.concurrent.atomic.AtomicBoolean();
        final java.util.concurrent.atomic.AtomicBoolean gpuBusy = new java.util.concurrent.atomic.AtomicBoolean();
        final java.util.concurrent.atomic.AtomicBoolean threadBusy = new java.util.concurrent.atomic.AtomicBoolean();
        final java.util.concurrent.atomic.AtomicBoolean procBusy = new java.util.concurrent.atomic.AtomicBoolean();

        new Timer(1000, e -> {
            if (!updating.compareAndSet(false, true)) return;
            new Thread(() -> {
                try { update(); } finally { updating.set(false); }
            }).start();
        }).start();
        gpuTimer = new Timer(3000, e -> {
            if (!gpuBusy.compareAndSet(false, true)) return;
            new Thread(() -> {
                try { queryGpuLoad(); } finally { gpuBusy.set(false); }
            }).start();
        });
        gpuTimer.start();
        // CPU 实时主频：常驻 typeperf 进程持续采集（每秒更新，零启动开销）
        new Timer(2000, e -> {
            if (!threadBusy.compareAndSet(false, true)) return;
            new Thread(() -> {
                try { queryThreadLoads(); } finally { threadBusy.set(false); }
            }).start();
        }).start();
        new Timer(4000, e -> {
            if (!procBusy.compareAndSet(false, true)) return;
            new Thread(() -> {
                try { queryProcesses(); } finally { procBusy.set(false); }
            }).start();
        }).start();
        // 启动应用 / 服务 / 用户 三个页面：数据变化很慢，5 秒刷新一次足够。
        // 服务页要逐个 OpenService，必须放后台线程，不能占用 EDT。
        final java.util.concurrent.atomic.AtomicBoolean tableBusy =
                new java.util.concurrent.atomic.AtomicBoolean();
        new Timer(15000, e -> {
            if (!tableBusy.compareAndSet(false, true)) return;
            new Thread(() -> {
                try { refreshUiPages(); } finally { tableBusy.set(false); }
            }).start();
        }).start();
        new Timer(10000, e -> new Thread(() -> {
            if (!"auto".equals(themeMode)) return;
            // 比较 light 标志而非 Theme 对象引用：resolveTheme() 每次都会 new Theme，
            // 引用比较恒为 true，会导致每 10 秒无谓地重建整窗背景
            boolean lite = isLightMode();
            if (lite != theme.light) SwingUtilities.invokeLater(this::applyTheme);
        }).start()).start();


        // 窗口显示后才有原生 HWND，此时设置标题栏颜色跟随主题
        addWindowListener(new WindowAdapter() {
            @Override public void windowOpened(WindowEvent e) {
                applyTitleBarTheme();
                detectUiScale();
            }
            @Override public void windowClosing(WindowEvent e) { cleanupChildProcesses(); }
        });

        // 兜底：任何退出路径（标题栏 X、任务管理器结束任务、System.exit）都要清理常驻 typeperf，
        // 否则会残留孤儿进程持续轮询性能计数器（实测每次启动泄漏一个）
        Runtime.getRuntime().addShutdownHook(new Thread(this::cleanupChildProcesses));

        // 窗口级右键菜单：保证标题栏、边框等非内容区也能弹出同一菜单
        addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { maybeShowContextMenu(e); }
        });

        // 首次刷新放到后台线程：update() 内部有磁盘 I/O 与 netstat 调用，
        // 在 EDT 上执行会导致窗口启动时白屏卡顿数百毫秒
        new Thread(this::update).start();
        applyHardwareLang();
        new Thread(this::loadHardwareInfo).start();
        new Thread(this::queryGpuLoad).start();
        new Thread(this::queryThreadLoads).start();
        new Thread(this::queryProcesses).start();
        startCpuFrequencyMonitor();
        startPdhDiskMonitor();
        startProcIoMonitor();
        startNetMonitor();

        // F11 切换最大化（铺满屏幕，画布会等比放大）
        getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .put(KeyStroke.getKeyStroke("F11"), "fullscreen");
        getRootPane().getActionMap().put("fullscreen", new AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent e) {
                setExtendedState((getExtendedState() & Frame.MAXIMIZED_BOTH) != 0
                        ? Frame.NORMAL : Frame.MAXIMIZED_BOTH);
            }
        });
    }

    // ------------------------------------------------------------------
    // 背景
    // ------------------------------------------------------------------
    private Image loadIcon() {
        InputStream in = PerfMonitor.class.getResourceAsStream("/icon.png");
        try {
            if (in != null) return ImageIO.read(in);
        } catch (Exception ignored) { }
        finally { if (in != null) try { in.close(); } catch (Exception ignored) { } }
        File f = new File("icon.png");
        if (!f.exists()) {
            try {
                File jarDir = new File(PerfMonitor.class.getProtectionDomain()
                        .getCodeSource().getLocation().toURI()).getParentFile();
                f = new File(jarDir, "icon.png");
            } catch (Exception ignored) { }
        }
        if (f.exists()) {
            try { return ImageIO.read(f); } catch (Exception ignored) { }
        }
        return null;
    }

    /**
     * 重建背景图。
     * 该图尺寸与窗口相同（1080p 约 8MB），拖拽缩放时 componentResized 会高频触发，
     * 逐次重建会造成大量 GC 压力，因此做「尺寸未变则跳过 + 短时节流」。
     */
    private volatile int bgW = -1, bgH = -1;
    private volatile long bgLastBuild = 0;
    /** 背景源（图片 / 主题配色）发生变化，必须重建一次，不受尺寸缓存与节流拦截 */
    private volatile boolean bgDirty = true;
    /**
     * 自定义壁纸上的“背景图”。
     *
     * 这里只缓存一张铺满窗口的位图：换图、缩放或主题变化时重建一次，
     * 之后每帧直接 blit。2307 起不再维护另一张模糊壁纸，
     * 避免卡片每帧取样大图带来额外渲染与内存压力。
     * 卡片改为直接叠半透明色，因此不再需要 bgBlur / blurImage。
     */
    /** 自定义壁纸的图片路径：只存路径不嵌图片，退出后按路径重新读盘即可还原 */
    private static final String BG_FILE_KEY = "bgImagePath";

    private void rebuildBackground() {
        int w = getWidth(), h = getHeight();
        if (w < 8 || h < 8) return;
        // 尺寸未变、图已存在、且没有待重建标记 → 跳过
        if (w == bgW && h == bgH && bgBase != null && !bgDirty) return;
        // 节流：60ms 内不重复构建（拖拽时约每秒触发数十次）。
        // 但用户主动换图 / 换主题（bgDirty）必须立即生效，不能被节流吞掉。
        long now = System.currentTimeMillis();
        if (!bgDirty && now - bgLastBuild < 60) return;
        bgLastBuild = now;
        bgDirty = false;
        bgW = w; bgH = h;
        // 主窗口内容区默认使用简洁纯色底；只有用户主动选择了自定义背景图片时才画模糊壁纸。
        BufferedImage src = sourceImage;
        BufferedImage scaled = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = scaled.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        if (src != null) {
            // 自定义背景图片：清晰铺满，叠一层柔和薄纱（浅色偏白、深色偏黑），
            // 让壁纸像参考图那样从整个界面透出来，而不是被不透明卡片挡住。
            coverFit(src, scaled);
            g.setColor(theme.light ? new Color(255, 255, 255, 150) : new Color(0, 0, 0, 108));
            g.fillRect(0, 0, w, h);
        } else {
            // 纯色背景：跟随当前配色方案（默认 mono = 中性深黑）
            g.setColor(theme.BG_TOP);
            g.fillRect(0, 0, w, h);
        }
        g.dispose();
        bgBase = scaled;
        getContentPane().repaint();
    }

    /** cover 铺满：等比放大后居中裁切，与 CSS 的 background-size: cover 一致 */
    private static void coverFit(BufferedImage src, BufferedImage dst) {
        Graphics2D gg = dst.createGraphics();
        gg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        double s = Math.max(dst.getWidth() / (double) src.getWidth(),
                dst.getHeight() / (double) src.getHeight());
        int nw = Math.max(1, (int) Math.round(src.getWidth() * s));
        int nh = Math.max(1, (int) Math.round(src.getHeight() * s));
        gg.drawImage(src, (dst.getWidth() - nw) / 2, (dst.getHeight() - nh) / 2, nw, nh, null);
        gg.dispose();
    }

    /**
     * 设置面板统一外壳：主题配色卡片 + 顶部强调条展开动画 + 标题淡入。
     * 背景/主题/字体三个入口共用，保证风格、间距、字号一致；入场动画不影响内部 Swing 控件。
     */
    private class SettingsPanel extends JPanel {
        private final String title, subtitle;
        /** 紧凑模式：标题交给对话框系统标题栏，卡片内只显示副标题，避免重复 */
        private final boolean compact;
        private final AnimValue entrance = new AnimValue();
        private javax.swing.Timer enterTimer;

        SettingsPanel(String title, String subtitle, int w, int h) {
            this(title, subtitle, w, h, false);
        }

        SettingsPanel(String title, String subtitle, int w, int h, boolean compact) {
            this.title = title;
            this.subtitle = subtitle;
            this.compact = compact;
            setOpaque(true);
            setLayout(null);          // 绝对定位：控件用 setBounds 精确摆放
            setPreferredSize(new Dimension(w, h));
            // 内容高度：面板总高；超出可视区时可用滚轮上下滚动
            this.contentHeight = h;
            entrance.shown = 0;
            entrance.target = 0;
        }

        /** 内容的完整高度（大于可视高度时可滚动） */
        private int contentHeight;
        /** 当前滚动偏移（像素，≥0） */
        private int scrollOffset = 0;

        @Override public void addNotify() {
            super.addNotify();
            if (enterTimer == null) {
                enterTimer = new javax.swing.Timer(16, e -> {
                    float cur = (float) Math.max(0, Math.min(1, entrance.shown));
                    if (cur >= 0.995f) {
                        entrance.shown = 1; repaint();
                        ((javax.swing.Timer) e.getSource()).stop();
                        return;
                    }
                    entrance.shown = cur + 0.06;
                    repaint();
                });
                enterTimer.setCoalesce(true);
                enterTimer.start();
            }
        }

        @Override public void removeNotify() {
            if (enterTimer != null) { enterTimer.stop(); enterTimer = null; }
            super.removeNotify();
        }

        /**
         * 滚轮上下滚动。
         *
         * 背景设置面板里内容（说明文字 + 透明度选择器 + 提示）可能超过面板高度，
         * 底部会被裁掉且无法查看。这里监听滚轮，按内容溢出量滚动。
         */
        @Override protected void processMouseWheelEvent(java.awt.event.MouseWheelEvent e) {
            int maxScroll = Math.max(0, contentHeight - getHeight());
            if (maxScroll <= 0) {
                super.processMouseWheelEvent(e);
                return;
            }
            int delta = e.getUnitsToScroll() * 24;
            int next = Math.max(0, Math.min(maxScroll, scrollOffset + delta));
            if (next != scrollOffset) {
                // Swing 子控件是独立渲染的，必须实际移动它们才能看到滚动效果
                int shift = next - scrollOffset;
                scrollOffset = next;
                for (java.awt.Component c : getComponents()) {
                    if (c == null) continue;
                    c.setLocation(c.getX(), c.getY() - shift);
                }
                repaint();
            }
            e.consume();
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    textAntialias ? RenderingHints.VALUE_TEXT_ANTIALIAS_ON : RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
            int w = getWidth(), h = getHeight();
            Color bg = theme.light ? new Color(245, 245, 246) : new Color(18, 18, 18);
            g.setColor(bg);
            g.fillRect(0, 0, w, h);

            float e = (float) Math.max(0, Math.min(1, entrance.shown));
            float ease = 1f - (1f - e) * (1f - e) * (1f - e);
            // 顶部强调条：从左向右展开。
            // 注意：mono 黑白灰配色的深色主色是纯白，铺满整行会变成一条刺眼的白线，
            // 所以限制成左上角一小段、末端渐隐的细线，保留入场动画但不再横贯标题。
            int accentW = Math.round(Math.min(w, 130) * ease);
            if (accentW > 0) {
                Color ac = theme.ACCENT;
                g.setPaint(new java.awt.GradientPaint(0, 0,
                        new Color(ac.getRed(), ac.getGreen(), ac.getBlue(), 190),
                        accentW, 0,
                        new Color(ac.getRed(), ac.getGreen(), ac.getBlue(), 0)));
                g.fillRect(0, 0, accentW, 3);
            }
            // 标题淡入 + 轻微右移
            g.setComposite(java.awt.AlphaComposite.getInstance(
                    java.awt.AlphaComposite.SRC_OVER, Math.max(0.15f, ease)));
            int tx = 20 - Math.round((1f - ease) * 10);
            if (!compact) {
                g.setFont(cjk(Font.BOLD, 15));
                g.setColor(theme.light ? new Color(28, 28, 32) : new Color(238, 238, 242));
                g.drawString(title, tx, 34);
            }
            if (subtitle != null && !subtitle.isEmpty()) {
                g.setFont(cjk(Font.PLAIN, 11));
                g.setColor(theme.SUBTEXT);
                // 紧凑模式下副标题上移到标题行，填补留给系统标题栏的空位
                g.drawString(subtitle, tx, compact ? 38 : 51);
            }
            g.setComposite(java.awt.AlphaComposite.SrcOver);
            // 标题区分隔线
            g.setColor(new Color(theme.BORDER.getRed(), theme.BORDER.getGreen(),
                    theme.BORDER.getBlue(), 200));
            g.drawLine(16, 62, w - 16, 62);
            g.dispose();
        }
    }

    /**
     * 统一风格设置对话框：替代 JOptionPane 那套「问号图标 + 系统白按钮 + 浅标题栏」。
     * - 保留系统标题栏（可拖动/可关闭），用 DWM 让它跟随明暗主题，不再和深色卡片割裂
     * - 内容区由 SettingsPanel 自绘，底部按钮也自绘成圆角胶囊，跟随主题配色
     * - 按钮带悬停动画（复用 AnimValue），点按/ESC/关闭都有明确返回值
     */
    private class SettingsDialog extends JDialog {
        private final String[] labels;
        private final int[] values;          // 每个按钮对应的返回结果
        private final AnimValue[] hover;     // 按钮悬停动画
        private final javax.swing.Timer anim;
        private int result = -1;             // -1 = 取消/关闭
        private int pressed = -1;
        private static final int BAR_H = 60;

        SettingsDialog(String title, JComponent panel, String[] labels, int[] values) {
            super(PerfMonitor.this, true);   // 模态
            this.labels = labels;
            this.values = values;
            this.hover = new AnimValue[labels.length];
            for (int i = 0; i < labels.length; i++) {
                this.hover[i] = new AnimValue();
                this.hover[i].shown = 0;
                this.hover[i].target = 0;
            }

            setTitle(title);
            setResizable(false);
            setDefaultCloseOperation(DISPOSE_ON_CLOSE);

            Color bg = theme.light ? new Color(245, 245, 246) : new Color(18, 18, 18);
            JPanel root = new JPanel(new BorderLayout(0, 0)) {
                @Override public Dimension getPreferredSize() {
                    Dimension d = panel.getPreferredSize();
                    return new Dimension(d.width, d.height + BAR_H);
                }
                @Override protected void paintComponent(Graphics g0) {
                    Graphics2D g = (Graphics2D) g0.create();
                    g.setColor(bg);
                    g.fillRect(0, 0, getWidth(), getHeight());
                    g.dispose();
                }
            };
            root.setBackground(bg);
            root.setOpaque(true);
            // 内容区直接放面板，不用 JScrollPane 包裹。
            // 原因：JScrollPane 的 viewport 在 pack() 阶段拿不到有效尺寸（extent=0），
            // 会把整个内容区挤成 0 宽 0 高，表现为「设置窗口里什么都不显示」。
            // 需要滚动时由 SettingsPanel 自身处理（见其内部 scrollOffset）。
            root.add(panel, BorderLayout.CENTER);

            JPanel bar = new JPanel() {
                @Override public Dimension getPreferredSize() { return new Dimension(0, BAR_H); }
                @Override protected void paintComponent(Graphics g0) {
                    Graphics2D g = (Graphics2D) g0.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                            textAntialias ? RenderingHints.VALUE_TEXT_ANTIALIAS_ON : RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
                    g.setColor(bg);
                    g.fillRect(0, 0, getWidth(), getHeight());
                    // 顶部分隔线
                    g.setColor(new Color(theme.BORDER.getRed(), theme.BORDER.getGreen(),
                            theme.BORDER.getBlue(), 150));
                    g.drawLine(16, 0, getWidth() - 16, 0);
                    drawDialogButtons(g, getWidth());
                    g.dispose();
                }
            };
            bar.setOpaque(false);
            bar.setBackground(bg);
            bar.addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    int i = hitDialogButton(e.getX(), e.getY(), bar.getWidth());
                    if (i >= 0) { pressed = i; bar.repaint(); }
                }
                @Override public void mouseReleased(MouseEvent e) {
                    int i = hitDialogButton(e.getX(), e.getY(), bar.getWidth());
                    if (i >= 0 && i == pressed) {
                        result = values[i];
                        dispose();
                    }
                    pressed = -1;
                    bar.repaint();
                }
                @Override public void mouseExited(MouseEvent e) {
                    for (AnimValue a : hover) a.target = 0;
                }
            });
            bar.addMouseMotionListener(new MouseMotionAdapter() {
                @Override public void mouseMoved(MouseEvent e) {
                    int idx = hitDialogButton(e.getX(), e.getY(), bar.getWidth());
                    for (int i = 0; i < hover.length; i++) hover[i].target = (i == idx) ? 1.0 : 0.0;
                }
            });
            root.add(bar, BorderLayout.SOUTH);

            // 统一把面板内所有 Swing 控件染成当前主题色，避免深色卡片上出现黑字/白底控件
            stylePanelControls(panel);

            setContentPane(root);
            pack();
            setLocationRelativeTo(PerfMonitor.this);

            anim = new javax.swing.Timer(16, e -> {
                boolean moving = false;
                for (AnimValue a : hover) if (a.step()) moving = true;
                bar.repaint();
                if (!moving) ((javax.swing.Timer) e.getSource()).stop();
            });
            anim.setCoalesce(true);
            anim.start();

            addWindowListener(new WindowAdapter() {
                // windowOpened 兜底，但主要靠下面的 addNotify：更早设置，消除「先白后黑」闪烁
                @Override public void windowOpened(WindowEvent e) {
                    applyTitleBarTheme(SettingsDialog.this);
                    SwingUtilities.invokeLater(() -> applyTitleBarTheme(SettingsDialog.this));
                }
                @Override public void windowClosed(WindowEvent e) { anim.stop(); }
            });
            // ESC 取消
            getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                    .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "cancelDlg");
            getRootPane().getActionMap().put("cancelDlg", new AbstractAction() {
                @Override public void actionPerformed(java.awt.event.ActionEvent ev) {
                    result = -1;
                    dispose();
                }
            });
        }

        /**
         * 原生 HWND 此刻才存在，立刻设置深色标题栏，让首次绘制就是主题色。
         * 这是消除「打开先白色再变黑」的关键：windowOpened 太晚，窗口已经白着画了一帧。
         */
        @Override public void addNotify() {
            super.addNotify();
            applyTitleBarTheme(this);
            SwingUtilities.invokeLater(() -> applyTitleBarTheme(this));
        }

        /** 显示并返回按钮对应的值；-1 表示取消/关闭 */
        int showDialog() {
            setVisible(true);   // 模态阻塞
            return result;
        }

        /** 按钮布局参数：宽度按文字自适应，整体右对齐居中于按钮栏 */
        private int[] dialogButtonWidths(int barW) {
            Font f = cjk(Font.PLAIN, 12);
            FontMetrics fm = getFontMetrics(f);
            int[] ws = new int[labels.length];
            int total = 0;
            for (int i = 0; i < labels.length; i++) {
                ws[i] = Math.max(78, fm.stringWidth(labels[i]) + 34);
                total += ws[i];
            }
            int gap = 10;
            total += gap * (labels.length - 1);
            // 返回 [startX, gap, ...widths]
            int[] out = new int[2 + labels.length];
            out[0] = Math.max(12, (barW - total) / 2);
            out[1] = gap;
            for (int i = 0; i < labels.length; i++) out[2 + i] = ws[i];
            return out;
        }

        private void drawDialogButtons(Graphics2D g, int barW) {
            int[] m = dialogButtonWidths(barW);
            int x = m[0], gap = m[1];
            Font f = cjk(Font.PLAIN, 12);
            g.setFont(f);
            FontMetrics fm = g.getFontMetrics();
            for (int i = 0; i < labels.length; i++) {
                int bw = m[2 + i], bh = 32, by = (BAR_H - bh) / 2;
                float h = (float) Math.max(0, Math.min(1, hover[i].shown));
                // 最右侧是确认类操作（选择/应用/知道了），高亮它；取消保持低调
                boolean primary = (i == labels.length - 1);
                Color fill, border, fg;
                if (primary) {
                    fill = brighter(theme.ACCENT, h * 0.22f);
                    border = theme.ACCENT;
                    fg = theme.light ? Color.WHITE : new Color(16, 16, 18);
                } else {
                    fill = brighter(theme.BUTTON_BG, h * 0.35f);
                    border = brighter(theme.BUTTON_BORDER, h * 0.5f);
                    fg = theme.TEXT;
                }
                if (pressed == i) fill = darker(fill, 0.12f);
                g.setColor(new Color(0, 0, 0, theme.light ? 18 : 55));
                g.fillRoundRect(x, by + 2, bw, bh, 12, 12);
                g.setColor(fill);
                g.fillRoundRect(x, by, bw, bh, 12, 12);
                g.setColor(border);
                g.drawRoundRect(x, by, bw - 1, bh - 1, 12, 12);
                g.setColor(fg);
                int tw = fm.stringWidth(labels[i]);
                g.drawString(labels[i], x + (bw - tw) / 2, by + (bh - fm.getHeight()) / 2 + fm.getAscent());
                x += bw + gap;
            }
        }

        private int hitDialogButton(int px, int py, int barW) {
            int[] m = dialogButtonWidths(barW);
            int x = m[0], bh = 32, by = (BAR_H - bh) / 2;
            if (py < by || py > by + bh) return -1;
            for (int i = 0; i < labels.length; i++) {
                if (px >= x && px <= x + m[2 + i]) return i;
                x += m[2 + i] + m[1];
            }
            return -1;
        }

        private Color brighter(Color c, float amt) {
            int r = Math.min(255, Math.round(c.getRed() + (255 - c.getRed()) * amt));
            int g = Math.min(255, Math.round(c.getGreen() + (255 - c.getGreen()) * amt));
            int b = Math.min(255, Math.round(c.getBlue() + (255 - c.getBlue()) * amt));
            return new Color(r, g, b);
        }
        private Color darker(Color c, float amt) {
            return new Color(Math.round(c.getRed() * (1 - amt)),
                    Math.round(c.getGreen() * (1 - amt)), Math.round(c.getBlue() * (1 - amt)));
        }
    }

    /**
     * 自绘下拉框：关闭时是一枚圆角胶囊，展开时在自身范围内（向下扩展）画圆角弹层，
     * 不用原生 JComboBox 的白底和箭头，风格与主页面一致。
     * 展开时把自己置顶，避免被下方的预览/说明组件盖住。
     */
    private class UiComboBox extends JPanel {
        private final String[] items;
        private final int boxH = 30, itemH = 30;
        private int selected;
        private boolean open, overBox;
        private int hoverItem = -1;
        private final AnimValue openAnim = new AnimValue();
        private final AnimValue hoverAnim = new AnimValue();
        private final javax.swing.Timer anim;
        private final java.util.List<ActionListener> listeners = new java.util.ArrayList<>();

        UiComboBox(String[] items, int selected, int w) {
            this.items = items;
            this.selected = Math.max(0, Math.min(items.length - 1, selected));
            openAnim.shown = 0; openAnim.target = 0;
            hoverAnim.shown = 0; hoverAnim.target = 0;
            setOpaque(false);
            setBounds(0, 0, w, boxH);
            anim = new javax.swing.Timer(16, e -> {
                boolean moving = openAnim.step() | hoverAnim.step();
                repaint();
                if (!moving) ((javax.swing.Timer) e.getSource()).stop();
            });
            anim.setCoalesce(true);
            installWheelSupport();
        }

        int getSelectedIndex() { return selected; }
        void setSelectedIndex(int i) {
            if (i < 0 || i >= items.length || i == selected) return;
            selected = i;
            fireChanged();
            repaint();
        }
        void addActionListener(ActionListener l) { listeners.add(l); }
        private void fireChanged() {
            for (ActionListener l : listeners) {
                l.actionPerformed(new java.awt.event.ActionEvent(this,
                        java.awt.event.ActionEvent.ACTION_PERFORMED, "changed"));
            }
        }
        private void kick() { if (!anim.isRunning()) anim.start(); }

        @Override public Dimension getPreferredSize() { return new Dimension(getWidth(), boxH); }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    textAntialias ? RenderingHints.VALUE_TEXT_ANTIALIAS_ON : RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
            int w = getWidth();
            float hv = (float) Math.max(0, Math.min(1, hoverAnim.shown));
            boolean focus = open || overBox;

            // 关闭状态的胶囊框
            Color fill = theme.light ? lighten(new Color(238, 238, 241), hv * 0.5f)
                                     : lighten(new Color(38, 39, 43), hv * 0.5f);
            Color border = focus ? theme.ACCENT : theme.BORDER;
            g.setColor(new Color(0, 0, 0, theme.light ? 14 : 46));
            g.fillRoundRect(0, 1, w, boxH, 10, 10);
            g.setColor(fill);
            g.fillRoundRect(0, 0, w, boxH, 10, 10);
            g.setColor(border);
            g.drawRoundRect(0, 0, w - 1, boxH - 1, 10, 10);
            g.setFont(cjk(Font.PLAIN, 12));
            g.setColor(theme.TEXT);
            FontMetrics fm = g.getFontMetrics();
            String text = items[selected];
            g.drawString(text, 12, (boxH - fm.getHeight()) / 2 + fm.getAscent());
            // 右侧箭头：展开朝上，收起朝下
            int ax = w - 17, ay = boxH / 2;
            g.setColor(focus ? theme.ACCENT : theme.SUBTEXT);
            g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            if (open) {
                g.drawLine(ax - 4, ay + 2, ax, ay - 2);
                g.drawLine(ax, ay - 2, ax + 4, ay + 2);
            } else {
                g.drawLine(ax - 4, ay - 2, ax, ay + 2);
                g.drawLine(ax, ay + 2, ax + 4, ay - 2);
            }

            // 展开弹层：裁剪高度做展开动画
            float e = (float) Math.max(0, Math.min(1, openAnim.shown));
            if (e > 0.01f) {
                float ease = 1f - (1f - e) * (1f - e) * (1f - e);
                int top = boxH + 4;
                int fullH = items.length * itemH + 8;
                java.awt.Shape oldClip = g.getClip();
                g.clipRect(0, top, w, Math.max(1, Math.round(fullH * ease)));
                Color pf = theme.light ? new Color(250, 250, 250) : new Color(30, 30, 30);
                g.setColor(new Color(0, 0, 0, theme.light ? 40 : 110));
                g.fillRoundRect(1, top + 2, w - 2, fullH, 10, 10);
                g.setColor(pf);
                g.fillRoundRect(0, top, w - 1, fullH - 1, 10, 10);
                g.setColor(theme.BORDER);
                g.drawRoundRect(0, top, w - 1, fullH - 1, 10, 10);
                for (int i = 0; i < items.length; i++) {
                    int iy = top + 4 + i * itemH;
                    if (i == hoverItem) {
                        g.setColor(new Color(theme.ACCENT.getRed(), theme.ACCENT.getGreen(),
                                theme.ACCENT.getBlue(), theme.light ? 38 : 62));
                        g.fillRoundRect(4, iy, w - 9, itemH - 2, 7, 7);
                    }
                    g.setFont(cjk(i == selected ? Font.BOLD : Font.PLAIN, 12));
                    g.setColor(i == selected ? theme.ACCENT : theme.TEXT);
                    g.drawString(items[i], 14, iy + (itemH - fm.getHeight()) / 2 + fm.getAscent());
                }
                // 右侧滚动指示条：提示还能继续滚动（滚轮可用的视觉线索）
                int sbX = w - 7, sbH = fullH - 8, sbY = top + 4;
                g.setColor(new Color(theme.HINT.getRed(), theme.HINT.getGreen(),
                        theme.HINT.getBlue(), 60));
                g.fillRoundRect(sbX, sbY, 3, sbH, 3, 3);
                // 滑块：按当前高亮位置指示视图
                int n = Math.max(1, items.length);
                int thumbH = Math.max(12, sbH / n);
                int maxScroll = Math.max(0, n - 1);
                int pos = Math.max(0, Math.min(maxScroll, hoverItem >= 0 ? hoverItem : selected));
                int thumbY = sbY + (maxScroll == 0 ? 0 : (sbH - thumbH) * pos / maxScroll);
                g.setColor(new Color(theme.ACCENT.getRed(), theme.ACCENT.getGreen(),
                        theme.ACCENT.getBlue(), 150));
                g.fillRoundRect(sbX, thumbY, 3, thumbH, 3, 3);
                g.setClip(oldClip);
            }
            g.dispose();
        }

        private int hitItem(int px, int py) {
            int top = boxH + 4;
            if (py < top + 4) return -1;
            int idx = (py - top - 4) / itemH;
            return (idx >= 0 && idx < items.length && px >= 0 && px <= getWidth()) ? idx : -1;
        }

        {
            addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    if (!open) {
                        if (e.getY() <= boxH) {
                            // 关闭其它已展开的下拉框
                            Container p = getParent();
                            if (p != null) {
                                for (java.awt.Component sib : p.getComponents()) {
                                    if (sib instanceof UiComboBox && sib != UiComboBox.this) {
                                        ((UiComboBox) sib).close();
                                    }
                                }
                                p.setComponentZOrder(UiComboBox.this, 0);
                            }
                            open = true;
                            openAnim.target = 1; kick();
                            // 扩展自身高度，否则弹层会被裁剪到 30px 的框体内而看不见
                            setSize(getWidth(), boxH + items.length * itemH + 12);
                        }
                    } else {
                        int idx = hitItem(e.getX(), e.getY());
                        if (idx >= 0) {
                            setSelectedIndex(idx);
                            close();
                        } else if (e.getY() <= boxH) {
                            close();
                        } else {
                            close();   // 点击弹层外区域关闭
                        }
                    }
                    repaint();
                }
                @Override public void mouseEntered(MouseEvent e) { overBox = true; hoverAnim.target = 1; kick(); }
                @Override public void mouseExited(MouseEvent e) {
                    overBox = false; hoverAnim.target = 0;
                    if (open && e.getY() > boxH + 4) hoverItem = -1;
                    kick(); repaint();
                }
            });
            addMouseMotionListener(new MouseMotionAdapter() {
                @Override public void mouseMoved(MouseEvent e) {
                    hoverItem = open ? hitItem(e.getX(), e.getY()) : -1;
                    repaint();
                }
            });
        }

        /**
         * 鼠标滚轮：在展开的选项列表上滚动。
         *
         * 没有这个监听时，滚轮事件会被 Swing 默认处理（传给祖先），
         * 弹层里的选项完全滚不动，只能用鼠标一个个点。
         *
         * 放在构造器之后注册：items 是 final 字段，在实例初始化块里引用它
         * 会被编译器判定为「可能尚未初始化」。
         */
        private void installWheelSupport() {
            addMouseWheelListener(e -> {
                int dir = e.getUnitsToScroll() > 0 ? 1 : (e.getUnitsToScroll() < 0 ? -1 : 0);
                if (dir == 0) return;
                if (!open) {
                    // 未展开：滚轮直接切换当前选中项
                    int next = selected + dir;
                    if (next < 0) next = 0;
                    if (next > items.length - 1) next = items.length - 1;
                    if (next != selected) {
                        setSelectedIndex(next);
                        hoverItem = next;
                    }
                } else {
                    // 展开：滚动高亮项，到顶/到底停住
                    int cur = hoverItem >= 0 ? hoverItem : selected;
                    int next = cur + dir;
                    if (next < 0) next = 0;
                    if (next > items.length - 1) next = items.length - 1;
                    hoverItem = next;
                    // 滚到边界且已是边界：直接改选中项（像原生下拉那样）
                    if ((dir < 0 && next == 0) || (dir > 0 && next == items.length - 1)) {
                        setSelectedIndex(next);
                    }
                    kick();
                }
                repaint();
                e.consume();
            });
        }

        private void close() {
            open = false;
            openAnim.target = 0;
            hoverItem = -1;
            kick();
            setSize(getWidth(), boxH);
            Container p = getParent();
            if (p != null) p.repaint();
        }

        @Override public void setBounds(int x, int y, int w, int h) {
            if (open && h == boxH) h = boxH + items.length * itemH + 12;
            super.setBounds(x, y, w, h);
        }
    }

    /** 自绘圆角按钮：跟随主题、hover 动画，替代系统 JButton */
    private class UiButton extends JPanel {
        private final String text;
        private final Runnable onClick;
        private final AnimValue hover = new AnimValue();
        private boolean pressed;

        UiButton(String text, Runnable onClick, int w, int h) {
            this.text = text;
            this.onClick = onClick;
            hover.shown = 0; hover.target = 0;
            setOpaque(false);
            setBounds(0, 0, w, h);
            addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) { pressed = true; repaint(); }
                @Override public void mouseReleased(MouseEvent e) {
                    if (pressed && onClick != null) onClick.run();
                    pressed = false; repaint();
                }
                @Override public void mouseEntered(MouseEvent e) { hover.target = 1; start(); }
                @Override public void mouseExited(MouseEvent e) { hover.target = 0; pressed = false; start(); }
            });
        }
        private void start() {
            javax.swing.Timer t = new javax.swing.Timer(16, e -> {
                if (hover.step()) repaint();
                else ((javax.swing.Timer) e.getSource()).stop();
            });
            t.setCoalesce(true); t.start();
        }
        @Override public Dimension getPreferredSize() { return new Dimension(getWidth(), getHeight()); }
        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    textAntialias ? RenderingHints.VALUE_TEXT_ANTIALIAS_ON : RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
            int w = getWidth(), h = getHeight();
            float hv = (float) Math.max(0, Math.min(1, hover.shown));
            Color fill = theme.light ? lighten(new Color(236, 236, 239), hv * 0.6f)
                                     : lighten(new Color(38, 39, 43), hv * 0.6f);
            if (pressed) fill = darken(fill, 0.1f);
            g.setColor(new Color(0, 0, 0, theme.light ? 16 : 48));
            g.fillRoundRect(0, 1, w, h, 9, 9);
            g.setColor(fill);
            g.fillRoundRect(0, 0, w, h, 9, 9);
            g.setColor(hv > 0.05f ? theme.ACCENT : theme.BORDER);
            g.drawRoundRect(0, 0, w - 1, h - 1, 9, 9);
            g.setFont(cjk(Font.PLAIN, 12));
            g.setColor(theme.TEXT);
            FontMetrics fm = g.getFontMetrics();
            g.drawString(text, (w - fm.stringWidth(text)) / 2, (h - fm.getHeight()) / 2 + fm.getAscent());
            g.dispose();
        }
    }

    private Color lighten(Color c, float amt) {
        return new Color(Math.min(255, Math.round(c.getRed() + (255 - c.getRed()) * amt)),
                Math.min(255, Math.round(c.getGreen() + (255 - c.getGreen()) * amt)),
                Math.min(255, Math.round(c.getBlue() + (255 - c.getBlue()) * amt)));
    }
    private Color darken(Color c, float amt) {
        return new Color(Math.round(c.getRed() * (1 - amt)),
                Math.round(c.getGreen() * (1 - amt)), Math.round(c.getBlue() * (1 - amt)));
    }

    /** 统一面板内控件的字体与留白，跟随用户当前字体选择 */
    /** 递归把面板内 Swing 控件染成当前主题色，去掉系统默认的白底黑字 */
    private void stylePanelControls(java.awt.Container c) {
        Color fg = theme.TEXT;
        Color fieldBg = theme.light ? new Color(255, 255, 255) : new Color(38, 39, 43);
        Color fieldBorder = theme.BORDER;
        for (java.awt.Component comp : c.getComponents()) {
            if (comp instanceof JTextArea || comp instanceof JLabel) {
                comp.setForeground(fg);
            } else if (comp instanceof JComboBox) {
                comp.setForeground(fg);
                comp.setBackground(fieldBg);
                final Color f = fg, b = fieldBg, bd = fieldBorder;
                @SuppressWarnings("unchecked")
                JComboBox<Object> box = (JComboBox<Object>) comp;
                box.setRenderer(new DefaultListCellRenderer() {
                    @Override public java.awt.Component getListCellRendererComponent(JList<?> list,
                            Object value, int index, boolean sel, boolean focus) {
                        JLabel l = (JLabel) super.getListCellRendererComponent(list, value, index, sel, focus);
                        l.setOpaque(true);
                        l.setBackground(sel ? theme.ACCENT : b);
                        l.setForeground(sel ? (theme.light ? Color.WHITE : new Color(16, 16, 18)) : f);
                        l.setBorder(BorderFactory.createEmptyBorder(3, 6, 3, 6));
                        return l;
                    }
                });
            } else if (comp instanceof JButton) {
                comp.setForeground(theme.light ? new Color(28, 28, 32) : new Color(230, 230, 234));
                comp.setBackground(theme.BUTTON_BG);
            }
            if (comp instanceof java.awt.Container) stylePanelControls((java.awt.Container) comp);
        }
    }

    private void chooseBackground() {
        SettingsPanel panel = new SettingsPanel(
                t("背景设置", "Background"), t("自定义壁纸 / 可恢复纯色", "Custom wallpaper / restore solid color"), 470, 182, true);
        JTextArea msg = new JTextArea(sourceImage == null
                ? t("当前为纯色背景，也可另选本地图片作为背景。", "Solid color is active. You can also choose a local image as background.")
                : t("更换背景图片，或恢复为纯色背景。", "Change the background image, or restore the solid color."));
        msg.setFont(cjk(Font.PLAIN, 12));
        msg.setLineWrap(true); msg.setWrapStyleWord(true);
        msg.setEditable(false); msg.setOpaque(false);
        msg.setBounds(20, 80, 430, 40);
        panel.add(msg);

        // 卡片透明度已固定为 100%（纯透、无遮罩），不再提供调节项：
        // 早期多档透明度带来的「毛玻璃」渲染开销是卡顿来源之一，
        // 统一改成纯透后卡片每帧只做一次半透明填色，成本最低。
        JTextArea gtip = new JTextArea(t(
                "提示：所选背景会被记住，下次启动自动加载（卡片固定为纯透，可直接看到壁纸）。",
                "Tip: the chosen background is remembered and loaded on next start. Cards are fixed to full transparency."));
        gtip.setFont(cjk(Font.PLAIN, 11));
        gtip.setLineWrap(true); gtip.setWrapStyleWord(true);
        gtip.setEditable(false); gtip.setOpaque(false);
        gtip.setBounds(20, 132, 430, 34);
        panel.add(gtip);

        String[] opts = sourceImage == null
                ? new String[]{t("取消", "Cancel"), t("选择图片", "Choose Image")}
                : new String[]{t("取消", "Cancel"), t("恢复纯色背景", "Restore Solid Color"), t("选择图片", "Choose Image")};
        // 返回值沿用原逻辑：0=选择图片, 1=恢复黑色, -1=取消
        int[] vals = sourceImage == null
                ? new int[]{-1, 0}
                : new int[]{-1, 1, 0};
        int pick = new SettingsDialog(t("背景设置", "Background"), panel, opts, vals).showDialog();
        if (pick == 0) {
            // 使用软件自绘的文件选择器，保持与设置窗口一致的暗色风格，不再弹系统 JFileChooser
            File startDir = new File(System.getProperty("user.home", "."), "Pictures");
            if (!startDir.isDirectory()) startDir = new File(System.getProperty("user.home", "."));
            File chosen = showFilePicker(startDir, 3);
            if (chosen == null) return;
            try {
                BufferedImage img = ImageIO.read(chosen);
                if (img == null) throw new IOException(t("无法识别该图片", "Unsupported image"));
                sourceImage = img;
                bgDirty = true;   // 换图必须重建，即使窗口尺寸没变
                rebuildBackground();
                saveBackgroundPath(chosen.getAbsolutePath());
            } catch (Exception e) {
                SettingsPanel err = new SettingsPanel(
                        t("提示", "Notice"), null, 380, 112, true);
                JTextArea errMsg = new JTextArea(t("读取图片失败：", "Failed to read image: ") + e.getMessage());
                errMsg.setFont(cjk(Font.PLAIN, 12));
                errMsg.setLineWrap(true); errMsg.setWrapStyleWord(true);
                errMsg.setEditable(false); errMsg.setOpaque(false);
                errMsg.setBounds(20, 66, 340, 34);
                err.add(errMsg);
                new SettingsDialog(t("提示", "Notice"), err,
                        new String[]{t("知道了", "OK")}, new int[]{0}).showDialog();
            }
        } else if (pick == 1 && sourceImage != null) {
            sourceImage = null;
            bgDirty = true;   // 恢复纯色同样要重建
            rebuildBackground();
            saveBackgroundPath(null);
        }
    }

    /**
     * 持久化自定义壁纸路径（null 表示恢复纯色，需删除旧值而非写空串，
     * 否则下次启动会尝试读取空路径）。
     */
    private void saveBackgroundPath(String path) {
        try {
            Preferences p = Preferences.userNodeForPackage(PerfMonitor.class);
            if (path == null || path.isEmpty()) p.remove(BG_FILE_KEY);
            else p.put(BG_FILE_KEY, path);
        } catch (Exception ignored) { }
    }

    // ==================================================================
    // 绘制原语缓存（放在外层，避免 JDK 8 内部类静态字段限制）
    // ==================================================================
    /** 常用描边宽度缓存，避免每帧重复 new BasicStroke 造成 GC 压力 */
    static final java.awt.BasicStroke STROKE_1 = new java.awt.BasicStroke(1f);
    static final java.awt.BasicStroke STROKE_12 = new java.awt.BasicStroke(1.2f);
    static final java.awt.BasicStroke STROKE_14 = new java.awt.BasicStroke(1.4f);

    // ==================================================================
    // 动画：收敛式插值
    // ==================================================================
    /**
     * 带平滑过渡的数值。
     *
     * 设计要点：target 是真实值（后台线程写入），shown 是显示值（EDT 读取）。
     * 每帧 shown 向 target 靠近，收敛后差值小于阈值即停止。
     *
     * 之所以用「收敛式」而不是常驻动画：这是个性能监视器，
     * 若自己一直占着 CPU 跑动画就本末倒置了。
     * 数据稳定时动画自动停止，不产生任何额外重绘开销。
     */
    static final class AnimValue {
        volatile double target = -1;
        volatile double shown = -1;
        /** 每帧收敛比例；数值动画用默认 0.18，菜单交互动画调大以消除拖尾感 */
        double rate = 0.18;
        /** 上一次推进的时间戳，用于按真实帧间隔换算收敛比例（掉帧时不拖慢、不卡顿） */
        private long lastStepNanos = 0;
        /** 当前是否仍在动画中 */
        boolean animating() {
            if (target < 0) return false;
            if (shown < 0) return true;
            return Math.abs(target - shown) > 0.002;
        }
        /** 推进一帧，返回是否仍在动画 */
        boolean step() {
            if (target < 0) return false;
            if (shown < 0) { shown = target; lastStepNanos = 0; return false; }
            double d = target - shown;
            if (Math.abs(d) <= 0.002) {
                lastStepNanos = 0;
                if (shown == target) return false;
                shown = target;   // 最后一帧归位仍需重绘一次，避免残留半透明浮层
                return true;
            }
            // 按实际经过的毫秒数换算等效帧数（基准 16.67ms = 60fps），
            // 定时器 22ms（约 45fps）或偶发掉帧时动画速度保持一致。
            long now = System.nanoTime();
            double frames = 1.0;
            if (lastStepNanos != 0) {
                long dtNs = now - lastStepNanos;
                if (dtNs > 0 && dtNs < 200_000_000L) frames = dtNs / 16_666_667.0;
            }
            lastStepNanos = now;
            frames = Math.max(0.25, Math.min(4.0, frames));
            double r = (frames == 1.0) ? rate : 1.0 - Math.pow(1.0 - rate, frames);
            shown += d * r;
            return true;
        }
    }

    /** 三个主指标的当前显示值 */
    private final AnimValue animCpu = new AnimValue();
    private final AnimValue animMem = new AnimValue();
    private final AnimValue animGpu = new AnimValue();

    /** 动画定时器：仅在有动画进行时启动，收敛后自动停止 */
    private javax.swing.Timer animTimer = null;

    /**
     * 启动动画帧循环（若已在运行则忽略）。
     * 每帧推进所有动画值，有任何一项仍在动就重绘，否则停掉定时器。
     */
    private void ensureAnimating() {
        if (animTimer != null && animTimer.isRunning()) return;
        if (animTimer == null) {
            // 22ms ≈ 45fps：比 60fps 留出更多绘制余量，切页/悬停动画更顺滑不堆积
            animTimer = new javax.swing.Timer(22, e -> {
                boolean moving = animCpu.step() | animMem.step() | animGpu.step();
                if (animMenu.step()) moving = true;
                if (animMenuBtn.step()) moving = true;
                for (AnimValue av : animMenuItems) {
                    if (av.step()) moving = true;
                }
                // WinUI 设备切换过渡：主区交叉淡化 + 左侧指示条滑动
                if (ui2Transition.step()) moving = true;
                if (ui2SelPos.step()) moving = true;
                if (moving) {
                    // 仅菜单/按钮在动时只重绘右上角脏矩形：
                    // 避免为一块 188x160 的浮层每帧全量 blit 壁纸并重绘所有卡片圆角
                    boolean mainMoving = animCpu.animating() | animMem.animating() | animGpu.animating();
                    // WinUI 过渡影响整个主区，必须整窗重绘
                    if (ui2Transition.animating() || ui2SelPos.animating()) mainMoving = true;
                    boolean menuMoving = animMenu.animating() | animMenuBtn.animating();
                    for (AnimValue av : animMenuItems) if (av.animating()) menuMoving = true;
                    if (menuMoving && !mainMoving) repaintMenuArea();
                    else getContentPane().repaint();
                } else {
                    // 全部收敛，停止定时器，恢复零开销
                    ((javax.swing.Timer) e.getSource()).stop();
                }
            });
            animTimer.setCoalesce(true);
            animTimer.setInitialDelay(0);
        }
        animTimer.start();
    }

    /** 菜单/按钮动画期间只重绘右上角脏矩形（逻辑坐标按 viewScale 换算到屏幕像素） */
    private void repaintMenuArea() {
        Rectangle b = btnMenuRect(), m = menuRect();
        int x0 = Math.min(b.x, m.x) - 5;
        int y0 = Math.min(b.y, m.y - 12) - 4;
        int x1 = Math.max(b.x + b.width, m.x + m.width) + 6;
        int y1 = Math.max(b.y + b.height, m.y + m.height) + 8;
        double s = viewScale > 0 ? viewScale : 1.0;
        getContentPane().repaint((int) Math.floor(x0 * s), (int) Math.floor(y0 * s),
                (int) Math.ceil((x1 - x0) * s) + 2, (int) Math.ceil((y1 - y0) * s) + 3);
    }

    // ------------------------------------------------------------------
    // 刷新
    // ------------------------------------------------------------------
    private void update() {
        clockText = new SimpleDateFormat("HH:mm:ss").format(new Date());

        // 每个采集源独立兜底：任一环节抛异常都不能影响其他数据源。
        // 旧实现里 updateDisks() 一旦抛异常，后面的 updateNet() 就永远不会执行，
        // 表现为「网络上下行不显示」，且很难定位。
        try {
            double cpu = cpuLoad();
            if (cpu >= 0) {
                cpuVal = cpu;
                // 直接落位，不做每秒数值补间：避免每秒多次整窗重绘拉高 CPU 占用
                animCpu.target = cpu;
                animCpu.shown = cpu;
                pushHistory(cpuHistory, cpu);
            }
            // WinUI 性能中心用的频率曲线：cpuFreqGHz 字段实际单位 MHz
            double fGHz = cpuFreqGHz / 1000.0;
            if (fGHz > 0) {
                double ceiling = Math.max(4.0, cpuMaxFreqGHz * 1.5);
                pushHistory(freqHistory, Math.max(0, Math.min(1, fGHz / ceiling)));
            }
        } catch (Throwable ignored) { }

        try {
            long total = totalMemory(), free = freeMemory();
            if (total > 0) {
                memVal = (total - free) / (double) total;
                animMem.target = memVal;
                animMem.shown = memVal;
                memAvail = t("可用 ", "free ") + fmtSize(free);
                memDetail = fmtSize(total - free) + " / " + fmtSize(total) + t(" 已用", " used");
                pushHistory(memHistory, memVal);
            }
        } catch (Throwable ignored) { }

        try { updateDisks(); } catch (Throwable ignored) { }
        try { updateNet(); } catch (Throwable ignored) { }
        // WinUI 网络曲线：直接记真实速率（20 MB/s 满量程），不合成数据
        try {
            if (netRecvRate >= 0) pushHistory(netRecvHistory, Math.min(1, netRecvRate / (20.0 * 1024 * 1024)));
            if (netSentRate >= 0) pushHistory(netSentHistory, Math.min(1, netSentRate / (20.0 * 1024 * 1024)));
        } catch (Throwable ignored) { }
        requestRepaint();
    }

    private void updateDisks() {
        java.util.List<String> rows = new java.util.ArrayList<>();
        File[] roots = File.listRoots();
        if (roots != null) {
            for (File root : roots) {
                long total = root.getTotalSpace();
                if (total <= 0) continue;
                long free = root.getFreeSpace();
                double pct = (total - free) / (double) total;
                String drive = root.getAbsolutePath().replace("\\", "");
                rows.add(drive + "|" + (int) Math.round(pct * 100) + "|"
                        + fmtSize(total - free) + " / " + fmtSize(total));
            }
        }
        diskRows = rows.toArray(new String[0]);
    }

    private void updateNet() {
        // 常驻 PDH / typeperf 模式：netRecv/netSent 已由后台线程持续更新，这里无需处理。
        if (netRateMode && (netProcess != null || netPdhActive)) return;

        // 兜底路径：netstat 累计值 → 差值换算速率。
        // 累计计数器在网卡重连/接口重置后会归零，此时差值为负，
        // 不能简单 Math.max(0,..) 抹成 0（那会让上下行长期显示 0 B/s），
        // 而应判定为计数器重置：重新建立基准，本轮显示 0，下轮恢复正常。
        long[] c = readNetCounters();
        if (c == null) return;
        long now = System.currentTimeMillis();
        if (lastRecv >= 0 && lastNetMs > 0 && now > lastNetMs) {
            double sec = (now - lastNetMs) / 1000.0;
            long dr = c[0] - lastRecv;
            long ds = c[1] - lastSent;
            if (dr >= 0 && ds >= 0) {
                netRecvRate = (long) (dr / sec);
                netSentRate = (long) (ds / sec);
                netRecv = fmtRate(netRecvRate);
                netSent = fmtRate(netSentRate);
            } else {
                // 计数器回绕/重置：跳过本轮速率，重新建立基准
                netRecvRate = 0;
                netSentRate = 0;
                netRecv = fmtRate(0);
                netSent = fmtRate(0);
            }
        }
        lastRecv = c[0];
        lastSent = c[1];
        lastNetMs = now;
    }

    // ------------------------------------------------------------------
    // 每线程 CPU：typeperf \Processor(*)\% Processor Time
    // ------------------------------------------------------------------
    /**
     * 原生采集每个逻辑处理器的占用率，完全绕开 typeperf / Perflib。
     *
     * 兼容 Win10/Win11 各版本（含精简版、中英文系统、Intel/AMD）：
     * SystemProcessorPerformanceInformation(8) 返回与逻辑处理器等长的数组，
     * 每项 SYSTEM_PROCESSOR_PERFORMANCE_INFORMATION 固定 48 字节（x86/x64 相同）：
     *   +0  IdleTime      (LARGE_INTEGER, 100ns)
     *   +8  KernelTime    (LARGE_INTEGER, 含 IdleTime)
     *   +16 UserTime      (LARGE_INTEGER)
     *   +24 DpcTime       (LARGE_INTEGER)
     *   +32 InterruptTime (LARGE_INTEGER)
     *   +40 InterruptCount(ULONG) + 8 字节对齐填充
     * 数组下标即逻辑处理器编号。两次采样的 (Kernel+User-Idle) 差 /
     * (Kernel+User) 差即占用率。
     *
     * 关键：必须先用 null/0 探测所需字节数，再按精确大小分配重试；
     * 缓冲区偏大时内核会返回 STATUS_INFO_LENGTH_MISMATCH(0xC0000004)。
     * 任何异常一律返回 null，由调用方回退到 typeperf，保证不破坏原功能。
     */
    private double[] queryThreadLoadsNative() {
        // JNA 的 native 内存不受堆压力约束，靠 Cleaner 回收。
        // 本方法每 2 秒调一次，不 close 会持续累积 native 内存
        // （约 13 MB/天），所以必须显式释放。
        com.sun.jna.Memory buf = null;
        try {
            final int stride = 48;
            com.sun.jna.ptr.IntByReference ret = new com.sun.jna.ptr.IntByReference();
            // 第一次探测所需大小（此时返回 0xC0000004 且 retLen=实际字节数，属正常）
            NtApi.INSTANCE.NtQuerySystemInformation(8, null, 0, ret);
            int need = ret.getValue();
            if (need <= 0 || need > 1024 * stride) return null;
            buf = new com.sun.jna.Memory(need);
            int st = NtApi.INSTANCE.NtQuerySystemInformation(8, buf, need, ret);
            if (st != 0 || ret.getValue() < stride) return null;
            int count = ret.getValue() / stride;
            if (count <= 0 || count > 1024) return null;

            long[] is = new long[count], ks = new long[count], us = new long[count];
            for (int i = 0; i < count; i++) {
                long off = (long) i * stride;
                is[i] = buf.getLong(off);
                ks[i] = buf.getLong(off + 8);
                us[i] = buf.getLong(off + 16);
            }
            long now = System.nanoTime();
            double[] res = null;
            // 相邻两次采样至少间隔 150ms，避免差值过小导致数值抖动
            if (prevCpuKernel != null && prevCpuKernel.length == count
                    && now - prevCpuSampleNs > 150_000_000L) {
                res = new double[count];
                for (int i = 0; i < count; i++) {
                    long dt = (ks[i] - prevCpuKernel[i]) + (us[i] - prevCpuUser[i]);
                    long di = is[i] - prevCpuIdle[i];
                    if (dt > 0) {
                        // KernelTime 已含 IdleTime，故忙碌时间 = (Kernel+User-Idle)
                        double busy = Math.max(0, dt - di);
                        res[i] = Math.max(0, Math.min(1.0, busy / (double) dt));
                    } else {
                        res[i] = 0;
                    }
                }
            }
            prevCpuIdle = is; prevCpuKernel = ks; prevCpuUser = us; prevCpuSampleNs = now;
            return res;
        } catch (Throwable ignored) {
            return null;  // JNA 不可用 / API 缺失时自动回退 typeperf
        } finally {
            if (buf != null) { try { buf.close(); } catch (Throwable ignored) { } }
        }
    }

    /** 更新逻辑处理器负载并触发柱条平滑过渡 */
    private void setThreadLoads(double[] loads) {
        threadLoads = loads;
    }

    private void queryThreadLoads() {
        if (!isWindows()) return;
        // 首选原生 API（精简版 Win11 可能没有 \Processor(*) 性能计数器）
        double[] nativeLoads = queryThreadLoadsNative();
        if (nativeLoads != null && nativeLoads.length > 0) {
            setThreadLoads(nativeLoads);
            int maxScroll = Math.max(0, nativeLoads.length - threadVisibleRows());
            if (threadScroll > maxScroll) threadScroll = maxScroll;
            requestRepaint();
            return;
        }
        // 兜底：安全执行 typeperf（合并 stderr、限时、显式关闭流，避免管道写满导致永久阻塞）
        String out = execOutput(new String[]{
                "typeperf", "\\Processor(*)\\% Processor Time", "-sc", "1"
        }, 6000);
        if (out == null) return;
        // Win11 兼容：旧实现用英文计数器名 "\Processor(" 找表头、用 (\d+) 匹配实例号，
        // 中文系统会把计数器本地化成 "\处理器(N)\% 处理器时间"，Win11 上实例号还可能带
        // NUMA 前缀 (0,0)，两处都会失配导致线程列表恒为空。改为按 typeperf 固定的 CSV 结构解析：
        // 表头首列恒为 "PDH-CSV"(不随语言变化)，其后每列是一个逻辑处理器的占用率。
        java.util.List<String> lines = java.util.Arrays.asList(out.split("\r?\n"));
        int hdr = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains("PDH-CSV")) { hdr = i; break; }
        }
        if (hdr < 0 || hdr + 1 >= lines.size()) return;
        java.util.List<String> cols = splitCsvLine(lines.get(hdr));
        java.util.List<String> vals = null;
        for (int i = hdr + 1; i < lines.size(); i++) {
            if (lines.get(i).trim().isEmpty()) continue;
            java.util.List<String> t = splitCsvLine(lines.get(i));
            if (t.size() == cols.size()) { vals = t; break; }
        }
        if (cols.size() < 2 || vals == null) return;
        java.util.List<Double> res = new java.util.ArrayList<>();
        // 第 0 列是时间戳；_Total 是汇总行而非单个逻辑线程，跳过（实例名 _Total 不本地化）
        for (int i = 1; i < cols.size(); i++) {
            if (cols.get(i).contains("_Total")) continue;
            try {
                double v = parseLocaleNumber(vals.get(i).trim().replace("\"", "")) / 100.0;
                res.add(Math.max(0, Math.min(v, 1)));
            } catch (Exception ignored) { }
        }
        if (res.isEmpty()) return;  // 解析失败时保留上一帧有效数据，避免界面闪 "--"
        double[] a = new double[res.size()];
        for (int i = 0; i < a.length; i++) a[i] = res.get(i);
        setThreadLoads(a);
        // 线程数变化时重置滚动位置，避免越界
        int maxScroll = Math.max(0, a.length - threadVisibleRows());
        if (threadScroll > maxScroll) threadScroll = maxScroll;
        requestRepaint();
    }

    // ------------------------------------------------------------------
    // 进程列表：tasklist(名称) + NtQuerySystemInformation(CPU/内存/线程/句柄)
    // ------------------------------------------------------------------

    /** 每进程快照条目 */
    private static final class ProcSnap {
        String name = "";
        long cpuTime;      // 用户态+内核态 CPU 时间（100ns）
        long mem;          // 工作集内存（字节）
        int threads;
        int handles;
        int sessionId;     // 会话 ID：0 = 后台服务会话，1 = 交互会话
        int ppid;          // 父进程 PID（InheritedFromUniqueProcessId）
    }

    /**
     * 采集全部进程快照：一次 NtQuerySystemInformation 调用同时拿到
     * 进程名 / CPU 时间 / 工作集内存 / 线程数 / 句柄数。
     * 比 tasklist + typeperf 快一个数量级，且不会因外部命令慢而卡顿。
     */
    private java.util.Map<Integer, ProcSnap> snapshotProcesses() {
        java.util.Map<Integer, ProcSnap> map = new java.util.HashMap<>();
        // JNA 的 Memory 是 native 内存，靠 Cleaner 回收，不受堆压力约束；
        // 每 2 秒分配约 300KB 会持续累积，必须显式 close。
        com.sun.jna.Memory buf = null;
        try {
            NtApi nt = NtApi.INSTANCE;
            com.sun.jna.ptr.IntByReference len = new com.sun.jna.ptr.IntByReference();
            nt.NtQuerySystemInformation(SYSTEM_PROCESS_INFORMATION, null, 0, len);
            int need = len.getValue();
            if (need <= 0) return map;
            buf = new com.sun.jna.Memory(need + 65536);
            buf.clear();
            com.sun.jna.ptr.IntByReference ret = new com.sun.jna.ptr.IntByReference();
            if (nt.NtQuerySystemInformation(SYSTEM_PROCESS_INFORMATION, buf, need + 65536, ret) != 0) return map;
            // SYSTEM_PROCESS_INFORMATION 布局随进程位数变化：
            // x64：UniqueProcessId@80、HandleCount@96、SessionId@100、InheritedFromUniqueProcessId@88、
            //      ImageName.Buffer@64、WorkingSetSize@144（8 字节）
            // x86：UniqueProcessId@68、HandleCount@76、SessionId@80、InheritedFromUniqueProcessId@72、
            //      ImageName.Buffer@60、WorkingSetSize@104（4 字节）
            final boolean x64 = com.sun.jna.Native.POINTER_SIZE == 8;
            final int pidOff = x64 ? 80 : 68;
            final int handleOff = x64 ? 96 : 76;
            final int ppidOff = x64 ? 88 : 72;
            final int nameBufOff = x64 ? 64 : 60;
            final int memOff = x64 ? 144 : 104;
            int off = 0, limit = ret.getValue();
            while (off < limit) {
                int pid = buf.getInt(off + pidOff);
                if (pid > 0 && pid < 65536) {
                    ProcSnap s = new ProcSnap();
                    s.cpuTime = buf.getLong(off + 40) + buf.getLong(off + 48);  // user + kernel
                    s.mem = x64 ? buf.getLong(off + memOff)
                                : (buf.getInt(off + memOff) & 0xFFFFFFFFL);    // workingSetSize
                    s.threads = buf.getInt(off + 4);
                    s.handles = buf.getInt(off + handleOff);
                    // SessionId 紧跟 HandleCount（x64：句柄数@96、会话@100；x86：@76/@80）
                    s.sessionId = buf.getInt(off + handleOff + 4);
                    // 父进程 PID：紧跟 UniqueProcessId（x64：pid@80、ppid@88；x86：@68/@72）
                    s.ppid = buf.getInt(off + ppidOff);
                    // ImageName 是 UNICODE_STRING：Length(56) / MaxLen(58) / Buffer(64 x64 / 60 x86)
                    int nameLen = buf.getShort(off + 56) & 0xFFFF;
                    if (nameLen > 0 && nameLen < 1024) {
                        try {
                            Pointer np = buf.getPointer(off + nameBufOff);
                            if (np != null) {
                                s.name = new String(np.getByteArray(0, nameLen), "UTF-16LE");
                            }
                        } catch (Throwable ignored) { }
                    }
                    map.put(pid, s);
                }
                int next = buf.getInt(off);
                if (next <= 0) break;
                off += next;
            }
        } catch (Throwable ignored) {
        } finally {
            if (buf != null) { try { buf.close(); } catch (Throwable ignored) { } }
        }
        return map;
    }

    /** 上一次进程快照与采样时刻，用于计算 CPU 差值 */
    /**
     * 上一次进程快照与采样时刻。
     * 必须打包成一个不可变对象一次性发布：若分成两个 volatile 字段，
     * 读取时可能拿到「新的 map + 旧的时间戳」，导致 dtSec 失真、进程 CPU% 算错。
     */
    private static final class SnapPair {
        final java.util.Map<Integer, ProcSnap> map;
        final long ms;
        SnapPair(java.util.Map<Integer, ProcSnap> m, long t) { this.map = m; this.ms = t; }
    }

    private volatile SnapPair lastProcSnap = new SnapPair(new java.util.HashMap<Integer, ProcSnap>(), 0);

    private void queryProcesses() {
        if (!isWindows()) return;
        // 先刷新窗口标题：分类「应用 / 后台进程」要用它
        // （有可见窗口的才算应用，任务管理器就是这么分的）
        procWindowTitles = queryWindowTitles();
        // 一次系统调用拿全：进程名/CPU时间/内存/线程/句柄
        java.util.Map<Integer, ProcSnap> snap = snapshotProcesses();
        long now = System.currentTimeMillis();
        SnapPair pair = lastProcSnap;
        java.util.Map<Integer, ProcSnap> prev = pair.map;
        long prevMs = pair.ms;
        lastProcSnap = new SnapPair(snap, now);
        double dtSec = (now - prevMs) / 1000.0;
        boolean havePrev = !prev.isEmpty() && dtSec > 0.2;
        int cores = Math.max(1, Runtime.getRuntime().availableProcessors());

        java.util.Map<Integer, double[]> ios = procIoRates;
        java.util.Map<Integer, Integer> conns = queryProcTcpConns();
        procTcpConns = conns;
        java.util.List<Proc> filtered = new java.util.ArrayList<>();
        java.util.Map<Integer, Proc> byPid = new java.util.HashMap<>();
        for (java.util.Map.Entry<Integer, ProcSnap> en : snap.entrySet()) {
            ProcSnap s = en.getValue();
            if (s.name.isEmpty()) continue;
            String n = s.name.toLowerCase();
            // 只过滤 Idle 占位进程；System / Registry / 内存压缩这些
            // 属于「系统进程」，要在进程页里显示出来（任务管理器也显示）
            if (n.startsWith("system idle")) continue;
            Proc pr = new Proc(s.name, en.getKey(), s.mem, 0);
            pr.threads = s.threads;
            pr.handles = s.handles;
            pr.sessionId = s.sessionId;
            pr.ppid = s.ppid;
            double[] io = ios.get(en.getKey());
            if (io != null) pr.diskBps = io[0] + io[1];
            Integer tc = conns.get(en.getKey());
            if (tc != null) pr.tcpConns = tc;
            pr.sysKind = classifyProc(s.name, s.sessionId, procWindowTitles.containsKey(en.getKey()));
            pr.displayName = procDisplayName(pr);
            pr.systemProc = (pr.sysKind == PROC_SYS);
            // CPU 占用：本次与上次的 CPU 时间差 / 采样间隔 / 核心数
            ProcSnap ps = havePrev ? prev.get(en.getKey()) : null;
            if (ps != null) {
                long delta = s.cpuTime - ps.cpuTime;   // 100ns 单位
                if (delta > 0) {
                    pr.cpu = (delta / 10000000.0) / dtSec * 100.0 / cores;
                }
            }
            filtered.add(pr);
            byPid.put(pr.pid, pr);
        }

        // 子进程归位：自身没有窗口，但祖先链上能找到带窗口的应用时，
        // 它其实是那个软件的子进程（cmd / conhost / SystemSettingsShellHost…），
        // 应当跟宿主应用归在一起，而不是被丢进「后台进程」。
        procByPid = byPid;
        for (Proc pr : filtered) {
            if (pr.sysKind != PROC_BG) continue;
            if (appRootOf(pr) != null) {
                pr.sysKind = PROC_APP;
                pr.systemProc = false;
            }
        }

        // 外壳宿主识别：explorer.exe 主进程同时承载任务栏、桌面和开始菜单，
        // 结束它会让整个桌面崩溃（窗口全没了，只剩壁纸），必须标记为不可结束。
        shellHostPid = queryShellHostPid();
        for (Proc pr : filtered) {
            pr.shellHost = isShellHostProc(pr, byPid);
        }

        // 排序：有 CPU 数据按 CPU 降序；否则退化为按内存降序，保证显示的是"正在占用的程序"
        boolean anyCpu = false;
        for (Proc pr : filtered) if (pr.cpu > 0.05) { anyCpu = true; break; }
        if (anyCpu) {
            java.util.Collections.sort(filtered, (a, b) -> {
                int c = Double.compare(b.cpu, a.cpu);
                return c != 0 ? c : Long.compare(b.mem, a.mem);
            });
        } else {
            java.util.Collections.sort(filtered, (a, b) -> Long.compare(b.mem, a.mem));
        }

        // 系统级统计：直接从同一份快照累加，不再单独调用系统接口
        int totalThreads = 0, totalHandles = 0;
        for (ProcSnap s : snap.values()) {
            totalThreads += s.threads;
            totalHandles += s.handles;
        }
        sysProcCount = snap.size();
        if (totalThreads > 0) sysThreadCount = totalThreads;
        if (totalHandles > 0) sysHandleCount = totalHandles;

        // 保留全部进程供滚轮浏览（面板只渲染可见的 PROC_ROWS 行）
        procs = filtered;
        requestRepaint();
    }

    // ------------------------------------------------------------------
    // 结束进程 / 进程归属识别
    // ------------------------------------------------------------------
    /** 进程访问权限：仅终止 */
    private static final int PROCESS_TERMINATE = 0x0001;
    /** PolarStar 自身 PID（不能结束自己） */
    private static volatile int ownPid = 0;
    /** WinUI 进程页：滚动偏移（像素） */
    private volatile int ui2ProcScroll = 0;
    /** 进程页滚动条：正在拖动滑块 */
    private boolean ui2SbDrag = false;
    /** 拖动时鼠标相对滑块顶部的偏移 */
    private int ui2SbDragOff = 0;
    /** 本次点击发生在滚动条上（用于吃掉后续的 click 选中行为） */
    private boolean ui2SbClick = false;
    /** WinUI 进程页：当前显示的大类 0=应用 1=后台进程 2=系统进程 */
    private volatile int ui2ProcCat = 0;
    /** 进程页表头排序：0=默认树形 1=CPU 2=内存 3=磁盘 4=连接 */
    private volatile int ui2ProcSort = 0;
    /** WinUI 进程页：被折叠的节点（分类 / 应用分组） */
    private final java.util.Set<String> ui2ProcCollapsed =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    /** WinUI 进程页：被显式展开的节点（后台进程分类与分组默认折叠） */
    private final java.util.Set<String> ui2ProcExpanded =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    /** WinUI 进程页：当前选中的行标识（"G:应用名" / "P:PID"），null = 无选中 */
    private volatile String ui2ProcSelKey = null;
    /**
     * 关键系统进程名（小写）。
     *
     * 这些进程即便跑在交互会话里，身份也是 SYSTEM 组件
     * （任务管理器同样把它们标成「系统」），一律不显示在进程页、也不允许结束。
     */
    private static final java.util.Set<String> SYSTEM_PROC_NAMES =
            new java.util.HashSet<String>(java.util.Arrays.asList(
                    "system", "registry", "memory compression", "secure system", "secure desktop",
                    "smss.exe", "csrss.exe", "wininit.exe", "winlogon.exe", "services.exe",
                    "lsass.exe", "lsaiso.exe", "svchost.exe", "dwm.exe", "fontdrvhost.exe",
                    "spoolsv.exe", "audiodg.exe", "mpssvc.exe",
                    // 交互会话里运行的 Microsoft 系统组件（任务管理器同样归到系统进程）
                    "sihost.exe", "taskhostw.exe", "searchhost.exe", "searchui.exe",
                    "startmenuexperiencehost.exe", "shellexperiencehost.exe",
                    "textinputhost.exe", "runtimebroker.exe", "ctfmon.exe", "lockapp.exe",
                    "systemsettings.exe", "backgroundtaskhost.exe", "prevhost.exe",
                    "applicationframehost.exe", "wudfhost.exe", "securityhealthservice.exe",
                    "securityhealthsystray.exe", "mousocoreworker.exe", "consent.exe",
                    "wmiprvse.exe", "searchindexer.exe", "msmpeng.exe",
                    // Windows 组件（跑在交互会话里，但仍是系统身份）
                    "systemsettingsadminflows.exe", "chsime.exe", "imewatchdog.exe",
                    "dismhost.exe", "sandbox-center.exe", "usoclient.exe", "tiworker.exe",
                    "wusa.exe", "microsoft.ime.exe", "mousocoreworker.exe"));

    /** 进程分类：0=应用 1=后台进程 2=系统进程 */
    private static final int PROC_APP = 0, PROC_BG = 1, PROC_SYS = 2;

    /**
     * Windows 外壳宿主进程（explorer.exe）的 PID。
     *
     * 这个进程同时承载任务栏、桌面和开始菜单 —— 结束它会让整个桌面崩溃
     * （窗口全部消失、只剩壁纸）。必须单独识别出来并禁止结束。
     *
     * 识别方式：用 user32 的 GetShellWindow() 取桌面外壳窗口句柄，
     * 再反查它属于哪个进程 —— 这比按进程名判断可靠：
     *  - 「此电脑」等文件夹窗口是独立的 explorer.exe 实例，可以安全结束；
     *  - 只有拥有桌面外壳窗口的那一个才是真正不能动的。
     */
    private static volatile int shellHostPid = 0;

    /**
     * 查询外壳宿主进程 PID（带缓存，10 秒刷新一次）。
     *
     * GetShellWindow 返回桌面外壳窗口（Progman/WorkerW）的句柄，
     * 它的属主进程就是 explorer.exe 主进程。
     */
    private static int queryShellHostPid() {
        try {
            Pointer h = User32WinApi.INSTANCE.GetShellWindow();
            if (h != null && h != Pointer.NULL) {
                com.sun.jna.ptr.IntByReference pid = new com.sun.jna.ptr.IntByReference();
                User32WinApi.INSTANCE.GetWindowThreadProcessId(h, pid);
                int p = pid.getValue();
                if (p > 0) return p;
            }
        } catch (Throwable ignored) { }
        return 0;
    }

    /**
     * 是不是「不能结束」的外壳宿主进程。
     *
     * 除了 GetShellWindow 认定的那个 explorer.exe 主进程，
     * 还要兜住一种情况：某些系统上 GetShellWindow 拿不到句柄，
     * 此时退回按进程名判断 —— 只要是当前会话里第一个 explorer.exe
     * （主进程总是最先启动的那个），就当作外壳宿主。
     */
    private static boolean isShellHostProc(Proc p, java.util.Map<Integer, Proc> byPid) {
        if (p == null) return false;
        String n = p.name == null ? "" : p.name.trim().toLowerCase();
        if (!n.equals("explorer.exe")) return false;
        int sh = shellHostPid;
        if (sh > 0) return p.pid == sh;
        // 兜底：按名字 + 「最早的 explorer.exe 就是主进程」判定
        if (byPid == null) return false;
        int min = Integer.MAX_VALUE;
        for (Proc q : byPid.values()) {
            String qn = q.name == null ? "" : q.name.trim().toLowerCase();
            if (!qn.equals("explorer.exe")) continue;
            if (q.pid < min) min = q.pid;
        }
        return min != Integer.MAX_VALUE && p.pid == min;
    }

    /**
     * 后台助手名单：厂商在交互会话里常驻的容器/托盘进程。
     * 它们不是用户主动打开的应用，任务管理器也归到「后台进程」。
     */
    private static final java.util.Set<String> BACKGROUND_PROC_NAMES =
            new java.util.HashSet<String>(java.util.Arrays.asList(
                    "nvdisplay.container.exe", "nvcontainer.exe", "nvidia broadcast.exe",
                    "nvidia app.exe", "crossdevice.exe"));

    /**
     * 进程分类（按任务管理器的口径）：
     *  - 系统进程：关键系统组件（csrss / winlogon / lsass / services / svchost…），
     *    受保护不可结束；
     *  - 应用：有可见窗口的程序——任务管理器正是这么分的，
     *    所以「应用」里只会有 QQ / 浏览器 / 资源管理器这类真正开着的程序，
     *    node、conhost、dllhost 这些没有窗口的助手会归到后台进程；
     *  - 后台进程：其余没有可见窗口的进程（服务、输入法代理、崩溃处理器…）。
     */
    private static int classifyProc(String name, int sessionId, boolean hasWindow) {
        String n = name == null ? "" : name.trim().toLowerCase();
        if (SYSTEM_PROC_NAMES.contains(n)) return PROC_SYS;
        if (BACKGROUND_PROC_NAMES.contains(n)) return PROC_BG;
        if (hasWindow) return PROC_APP;
        return PROC_BG;
    }

    /** pid → 进程，供父子链查找 */
    private static volatile java.util.Map<Integer, Proc> procByPid =
            new java.util.HashMap<Integer, Proc>();

    /**
     * 进程归属的应用根（没有归属时返回 null）。
     *
     *  - 自己有窗口 → 自己就是应用；
     *  - 否则沿父进程链向上找「最近的」带窗口祖先（子进程跟着宿主应用走，
     *    比如 QQ 的 QQEX.exe、哔哩哔哩的多个子进程）；
     *  - 资源管理器这类「外壳」不算：它启动的程序是独立应用（双击 exe、
     *    打开链接），不是自己的子进程，挂过去会让分类全乱。
     *
     * 只在同一交互会话内向上找；遇到会话 0（服务侧）就停。
     */
    private Proc appRootOf(Proc p) {
        if (procWindowTitles.containsKey(p.pid)) return p;
        Proc cur = p, best = null;
        for (int i = 0; i < 8; i++) {
            Proc par = procByPid.get(cur.ppid);
            if (par == null || par.sessionId == 0) break;
            if (procWindowTitles.containsKey(par.pid)) { best = par; break; }   // 最近的一个
            cur = par;
        }
        if (best == null) return null;
        if (isShellHost(best)) return null;
        return best;
    }

    /** 外壳程序（资源管理器）：它拉起的程序是独立应用，不算它的子进程 */
    private static boolean isShellHost(Proc p) {
        String n = baseAppName(p.name).toLowerCase();
        return n.equals("explorer");
    }
    /**
     * 结束进程。成功返回 null，失败返回给用户看的原因。
     */
    private String terminateProcess(Proc p) {
        if (p == null) return t("没有选中进程", "No process selected");
        if (p.pid == ownPid) return t("不能结束 PolarStar 任务管理器自身", "Cannot end PolarStar Task Manager itself");
        if (p.systemProc) return t("系统进程已受保护，不能结束", "System processes are protected");
        // 外壳宿主（explorer.exe 主进程）：结束它会让整个桌面崩溃
        if (p.shellHost || isShellHostProc(p, procByPid)) {
            return t("Windows 资源管理器是桌面外壳进程，结束它会导致桌面崩溃，不能结束",
                    "Windows Explorer hosts the desktop; ending it would crash the shell");
        }
        Pointer h = null;
        try {
            h = Kernel32Api.INSTANCE.OpenProcess(PROCESS_TERMINATE, false, p.pid);
            if (h == null || h == Pointer.NULL) {
                return t("无法打开该进程（可能需要管理员权限）",
                        "Cannot open the process (admin rights may be required)");
            }
            if (!Kernel32Api.INSTANCE.TerminateProcess(h, 1)) {
                return t("结束进程失败", "Failed to terminate the process");
            }
            return null;
        } catch (Throwable e) {
            return t("结束进程失败", "Failed to terminate the process");
        } finally {
            if (h != null && h != Pointer.NULL) {
                try { Kernel32Api.INSTANCE.CloseHandle(h); } catch (Throwable ignored) { }
            }
        }
    }

    // ==================================================================
    // 进程行操作：结束进程树 / 创建转储文件 / 设置优先级 /
    // 打开文件位置 / 打开命令提示符。右键进程行弹出。
    // 全部走 JNA 直调 Win32，不 spawn 外部进程。
    // ==================================================================

    /**
     * 进程行右键菜单。
     * 任务管理器把这几个操作都放在右键里而不是工具栏按钮：
     * 顶栏留给高频动作，低频破坏性动作放菜单，界面上才不堆按钮。
     */
    private void showProcRowMenu(MouseEvent e, Proc p) {
        if (p == null) return;
        java.util.List<MenuEntry> items = new java.util.ArrayList<MenuEntry>();
        items.add(MenuEntry.item(t("结束进程树", "End process tree"), () -> new Thread(() -> {
            String err = endProcessTree(p);
            if (err != null) SwingUtilities.invokeLater(() -> showNotice(t("结束进程树", "End process tree"), err));
        }).start()));
        items.add(MenuEntry.item(t("创建转储文件", "Create dump file"), () -> new Thread(() -> {
            String r = createProcessDump(p);
            SwingUtilities.invokeLater(() -> showNotice(t("创建转储文件", "Create dump file"), r));
        }).start()));
        items.add(MenuEntry.sep());
        items.add(MenuEntry.item(t("打开文件位置", "Open file location"), () -> {
            String r = openProcessFileLocation(p);
            if (r != null) showNotice(t("打开文件位置", "Open file location"), r);
        }));
        items.add(MenuEntry.item(t("打开命令提示符", "Open command prompt"), () -> {
            String r = openProcessCmd(p);
            if (r != null) showNotice(t("打开命令提示符", "Open command prompt"), r);
        }));
        items.add(MenuEntry.sep());

        // 优先级子菜单：实时优先级用危险色标出，当前优先级置灰
        int cur = getProcPriority(p.pid);
        int[][] levels = {
                {0x00000040, 0}, {0x00004000, 0}, {0x00000020, 0},
                {0x00010000, 0}, {0x00000080, 0}, {0x00000100, 1}
        };
        String[] priNames = {
                t("最低", "Lowest"), t("低于正常", "Below normal"), t("正常", "Normal"),
                t("高于正常", "Above normal"), t("高", "High"), t("实时", "Real time")
        };
        java.util.List<MenuEntry> priItems = new java.util.ArrayList<MenuEntry>();
        for (int i = 0; i < levels.length; i++) {
            final int cls = levels[i][0];
            MenuEntry mi = MenuEntry.item(priNames[i], () -> new Thread(() -> {
                String err = setProcessPriority(p, cls);
                if (err != null) SwingUtilities.invokeLater(() -> showNotice(t("设置优先级", "Set priority"), err));
            }).start());
            if (levels[i][1] == 1) mi.danger = true;
            if (cur == cls) mi.enabled = false;
            priItems.add(mi);
        }
        items.add(MenuEntry.submenu(t("设置优先级", "Set priority"), priItems));

        showAcrylicMenu(e.getComponent(), e.getX(), e.getY(), items);
    }

    /** 优先级类取值（查不到返回 0） */
    private int getProcPriority(int pid) {
        Pointer h = null;
        try {
            h = Kernel32Api.INSTANCE.OpenProcess(0x0400, false, pid);   // QUERY_INFORMATION
            if (h == null || h == Pointer.NULL) return 0;
            return Kernel32Api.INSTANCE.GetPriorityClass(h);
        } catch (Throwable ignored) {
            return 0;
        } finally {
            if (h != null && h != Pointer.NULL) {
                try { Kernel32Api.INSTANCE.CloseHandle(h); } catch (Throwable ignored) { }
            }
        }
    }

    /** 设置优先级；实时优先级需要管理员，失败时把错误码带回来给用户看 */
    private String setProcessPriority(Proc p, int cls) {
        Pointer h = null;
        try {
            h = Kernel32Api.INSTANCE.OpenProcess(0x0100, false, p.pid);   // SET_QUOTA
            if (h == null || h == Pointer.NULL)
                return t("无法打开该进程（设置优先级通常需要管理员权限）",
                        "Cannot open the process (setting priority usually needs elevation)");
            if (!Kernel32Api.INSTANCE.SetPriorityClass(h, cls))
                return t("设置优先级失败（错误码 " + com.sun.jna.Native.getLastError() + "）",
                        "SetPriorityClass failed (error " + com.sun.jna.Native.getLastError() + ")");
            return null;
        } catch (Throwable e) {
            return t("设置优先级失败", "SetPriorityClass failed") + ": " + e;
        } finally {
            if (h != null && h != Pointer.NULL) {
                try { Kernel32Api.INSTANCE.CloseHandle(h); } catch (Throwable ignored) { }
            }
        }
    }

    /**
     * 结束进程树：沿父进程链收集全部后代，子进程先结束、根最后。
     *
     * 不能只 TerminateProcess 根进程——那样会留下孤儿进程继续占资源。
     * 受保护的进程（系统进程 / 外壳宿主）跳过并在结果里说明。
     */
    private String endProcessTree(Proc root) {
        if (root == null) return t("没有选中进程", "No process selected");
        java.util.Map<Integer, java.util.List<Proc>> kids =
                new java.util.HashMap<Integer, java.util.List<Proc>>();
        java.util.Map<Integer, Proc> byPid = procByPid;
        if (byPid == null) return t("进程信息尚未就绪", "Process data is not ready yet");
        for (Proc q : byPid.values()) {
            if (q == null || q.ppid <= 0) continue;
            java.util.List<Proc> l = kids.get(q.ppid);
            if (l == null) { l = new java.util.ArrayList<Proc>(); kids.put(q.ppid, l); }
            l.add(q);
        }
        // 深度优先收集；跳过受保护的分支
        java.util.List<Proc> chain = new java.util.ArrayList<Proc>();
        java.util.Set<Integer> visited = new java.util.HashSet<Integer>();
        collectProcTree(root, kids, chain, visited);
        if (chain.isEmpty())
            return t("这个进程受保护，不能结束", "This process is protected and cannot be ended");
        StringBuilder skipped = new StringBuilder();
        int failed = 0;
        // 倒序：先把最深的子进程结束掉，根进程留到最后
        for (int i = chain.size() - 1; i >= 0; i--) {
            Proc q = chain.get(i);
            if (q.systemProc || q.shellHost || isShellHostProc(q, byPid)) {
                if (skipped.length() == 0) skipped.append(t("已跳过受保护进程：", "Skipped protected processes: "));
                else skipped.append(", ");
                skipped.append(q.name);
                continue;
            }
            String err = terminateProcess(q);
            if (err != null) failed++;
        }
        String note = skipped.length() > 0 ? "（" + skipped + "）" : "";
        return t("已结束 " + chain.size() + " 个进程" + note,
                        "Ended " + chain.size() + " processes" + note)
                + (failed > 0 ? t("；" + failed + " 个失败", "; " + failed + " failed") : "");
    }

    /** 深度优先收集子进程链；visited 防止循环父链造成死循环 */
    private void collectProcTree(Proc p, java.util.Map<Integer, java.util.List<Proc>> kids,
                                 java.util.List<Proc> out, java.util.Set<Integer> visited) {
        if (p == null || p.pid <= 0 || !visited.add(p.pid)) return;
        out.add(p);
        java.util.List<Proc> c = kids.get(p.pid);
        if (c != null) for (Proc q : c) collectProcTree(q, kids, out, visited);
    }

    /**
     * 创建转储文件：MiniDumpWriteDump 输出到 %TEMP%\PolarStarDumps\。
     * 返回给用户的实际路径，方便直接去找文件。
     */
    private String createProcessDump(Proc p) {
        if (p == null) return t("没有选中进程", "No process selected");
        try {
            java.io.File dir = new java.io.File(System.getProperty("java.io.tmpdir"), "PolarStarDumps");
            if (!dir.exists() && !dir.mkdirs())
                return t("无法创建转储目录", "Cannot create the dump directory");
            java.text.SimpleDateFormat nf = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss");
            java.io.File f = new java.io.File(dir, p.name + "." + p.pid + "-" + nf.format(new java.util.Date()) + ".dmp");
            Pointer h = null;
            try {
                h = Kernel32Api.INSTANCE.OpenProcess(PROCESS_CREATE_DUMP, false, p.pid);
                if (h == null || h == Pointer.NULL)
                    return t("无法打开该进程（创建转储通常需要管理员权限）",
                            "Cannot open the process (creating a dump usually needs elevation)");
                if (!DbghelpApi.INSTANCE.MiniDumpWriteDump(h, p.pid,
                        new com.sun.jna.WString(f.getAbsolutePath()), MINIDUMP_TYPE,
                        null, null, null)) {
                    int err = com.sun.jna.Native.getLastError();
                    return t("创建转储失败（错误码 " + err + "）",
                            "MiniDumpWriteDump failed (error " + err + ")");
                }
                return t("转储已保存到：", "Dump saved to: ") + f.getAbsolutePath();
            } finally {
                if (h != null && h != Pointer.NULL) {
                    try { Kernel32Api.INSTANCE.CloseHandle(h); } catch (Throwable ignored) { }
                }
            }
        } catch (Throwable e) {
            return t("创建转储失败", "Dump failed") + ": " + e;
        }
    }

    /** 在资源管理器里定位到进程可执行文件 */
    private String openProcessFileLocation(Proc p) {
        String path = procPath(p.pid);
        if (path == null || path.isEmpty())
            return t("取不到这个进程的可执行文件路径", "Cannot get the executable path");
        String dir = new java.io.File(path).getParent();
        if (dir == null || dir.isEmpty())
            return t("路径里没有目录部分", "The path has no directory part");
        // ShellExecuteW 返回 HINSTANCE，句柄值 <= 32 表示失败（不是 int，要按指针比）
        Pointer sh = ShellExecApi.INSTANCE.ShellExecuteW(null, new com.sun.jna.WString("explore"),
                new com.sun.jna.WString(dir), null, null, 1);
        if (sh == null || Pointer.nativeValue(sh) <= 32L)
            return t("无法打开该目录", "Cannot open that directory");
        return null;
    }

    /** 在进程所在目录开一个命令提示符（cmd /k cd /d） */
    private String openProcessCmd(Proc p) {
        String path = procPath(p.pid);
        if (path == null || path.isEmpty())
            return t("取不到这个进程的可执行文件路径", "Cannot get the executable path");
        String dir = new java.io.File(path).getParent();
        if (dir == null || dir.isEmpty())
            return t("路径里没有目录部分", "The path has no directory part");
        String cmd = "cmd.exe /k cd /d \"" + dir + "\"";
        Pointer sh = ShellExecApi.INSTANCE.ShellExecuteW(null, new com.sun.jna.WString("open"),
                new com.sun.jna.WString(cmd), null, null, 1);
        if (sh == null || Pointer.nativeValue(sh) <= 32L)
            return t("无法启动命令提示符", "Cannot start the command prompt");
        return null;
    }

    /** 取进程可执行文件路径（走缓存，缓存未命中再查一次） */
    private String procPath(int pid) {
        String cached = procPathCache.get(pid);
        if (cached != null) return cached;
        return queryProcPath(pid);
    }

    /** 应用分组：同名可执行文件的进程归为一组（任务管理器 Processes 页的树形结构） */
    static final class ProcGroup {
        String name;                 // 应用名（去掉 .exe）
        /**
         * 稳定的分组标识：exe 文件名（去掉 .exe）。
         *
         * 必须与「显示名」分开：显示名取窗口标题（任务管理器风格），
         * 而窗口标题会变（Edge 切标签页、QQ 消息数、下载进度…）。
         * 展开状态与选中态都按 key 存取，若 key 用标题，
         * 标题一变展开态就丢、选中行就失配。
         */
        String stableKey;
        final java.util.List<Proc> items = new java.util.ArrayList<Proc>();
        double cpu;
        long mem;
        ProcGroup(String n) { name = n; }
    }

    /** 进程页的一行：分类行（应用 / 后台进程）、应用分组行、进程行 */
    static final class ProcRow {
        int kind;            // 0=分类 1=应用分组 2=进程
        ProcGroup grp;
        Proc proc;
        String key;
        String label;
        double cpu;
        long mem;
        int count;
        int catKind;         // 所属大类：0=应用 1=后台进程 2=系统进程
        boolean protectedProc;   // 系统进程受保护，不可结束
    }

    /** 取应用名：去掉 .exe 后缀，保留原始大小写（QQ.exe → QQ） */
    private static String baseAppName(String procName) {
        String n = procName.trim();
        if (n.toLowerCase().endsWith(".exe")) n = n.substring(0, n.length() - 4);
        return n.isEmpty() ? procName : n;
    }

    /**
     * 构建进程树的行列表（任务管理器结构）：
     *   应用        → 按应用分组，可展开看每个进程实例
     *   后台进程    → 会话 0 的服务与关键系统组件（受保护，不可结束）
     * 分类与分组都按 CPU 降序，组内进程也按 CPU 降序。
     */
    /**
     * 构建进程树的行列表（按当前大类）。
     *  - 应用：按应用分组，组名用窗口标题（「Windows 资源管理器」而不是 explorer.exe），
     *    默认收起，点箭头才展开出每个进程实例；
     *  - 后台进程 / 系统进程：平铺列出，只有同名 exe 有多个实例时才分组（与任务管理器一致）。
     */
    private java.util.List<ProcRow> ui2ProcRows() {
        java.util.List<ProcRow> rows = new java.util.ArrayList<ProcRow>();
        int cat = ui2ProcCat;
        java.util.List<Proc> list = (cat == PROC_APP) ? userProcs()
                : (cat == PROC_BG) ? backgroundProcs() : systemProcs();
        int sort = ui2ProcSort;
        if (sort > 0) {
            // 点击表头进入按列排序：平铺全部进程并按该列降序，再点同列回到树形
            java.util.List<Proc> sorted = new java.util.ArrayList<Proc>(list);
            final int k = sort;
            java.util.Collections.sort(sorted, (a, b) -> {
                int c;
                if (k == 1) c = Double.compare(b.cpu, a.cpu);
                else if (k == 2) c = Long.compare(b.mem, a.mem);
                else if (k == 3) c = Double.compare(b.diskBps, a.diskBps);
                else c = Integer.compare(b.tcpConns, a.tcpConns);
                return c != 0 ? c : Long.compare(b.mem, a.mem);
            });
            for (Proc p : sorted) rows.add(procRow(p, cat));
            return rows;
        }
        if (cat == PROC_APP) {
            addGroups(rows, list, cat);
        } else {
            addFlat(rows, list, cat);
        }
        return rows;
    }

    /** 三个大类的名称与数量（顶部页签用） */
    private String[] ui2ProcCatLabels() {
        return new String[]{
                t("应用", "Apps") + " (" + userProcs().size() + ")",
                t("后台进程", "Background processes") + " (" + backgroundProcs().size() + ")",
                t("系统进程", "System processes") + " (" + systemProcs().size() + ")"};
    }

    /**
     * 分组显示名：优先用窗口标题（任务管理器就是这样显示「联想电脑管家」而不是
     * 「联想集团.exe」的），没有标题就用 exe 文件名。
     */
    private static String groupLabel(java.util.List<Proc> items) {
        java.util.Map<Integer, String> titles = procWindowTitles;
        for (Proc p : items) {
            String t = titles.get(p.pid);
            if (t != null && !t.isEmpty()) return t;
        }
        return items.isEmpty() ? "" : baseAppName(items.get(0).name);
    }

    /** 构造一个进程行 */
    private ProcRow procRow(Proc p, int catKind) {
        ProcRow r = new ProcRow();
        r.kind = 2;
        r.proc = p;
        r.key = "P:" + p.pid;
        r.label = procDisplayName(p);
        r.cpu = p.cpu;
        r.mem = p.mem;
        r.count = 1;
        r.catKind = catKind;
        r.protectedProc = (catKind == PROC_SYS) || p.shellHost;
        return r;
    }

    /** 构造一个分组行 */
    private ProcRow groupRow(ProcGroup g, int catKind) {
        ProcRow r = new ProcRow();
        r.kind = 1;
        r.grp = g;
        // key 用稳定的 exe 名，不用窗口标题 —— 标题会变，
        // 一变展开态与选中态就全部失配（分组看起来会自己收起/跳组）。
        String sk = (g.stableKey != null && !g.stableKey.isEmpty()) ? g.stableKey : g.name;
        r.key = "G:" + catKind + ":" + sk;
        r.label = g.name;
        r.cpu = g.cpu;
        r.mem = g.mem;
        r.count = g.items.size();
        r.catKind = catKind;
        r.protectedProc = (catKind == PROC_SYS);
        // 注意：含外壳宿主的分组不在这里置灰 —— 置灰会让「结束整组」整个不可用，
        // 连带组里其它可结束的 explorer 实例也结束不了。
        // 改为在结束时分组剔除外壳宿主，并提示用户已跳过（见 endUi2SelectedProcess）。
        return r;
    }

    /** 节点是否展开：默认全部收起（与任务管理器一致），点箭头才展开 */
    private boolean procNodeExpanded(String key, int catKind) {
        if (ui2ProcCollapsed.contains(key)) return false;
        return ui2ProcExpanded.contains(key);
    }

    /** 应用分组：按「应用根」归组，组名用窗口标题 */
    private void addGroups(java.util.List<ProcRow> rows, java.util.List<Proc> src, int catKind) {
        // 按「应用根」归组：子进程跟着宿主应用走，
        // 否则 SystemSettingsShellHost.exe 会自己变成一个孤零零的组。
        java.util.Map<Proc, java.util.List<Proc>> byRoot =
                new java.util.LinkedHashMap<Proc, java.util.List<Proc>>();
        for (Proc p : src) {
            Proc root = appRootOf(p);
            if (root == null) root = p;
            java.util.List<Proc> l = byRoot.get(root);
            if (l == null) {
                l = new java.util.ArrayList<Proc>();
                byRoot.put(root, l);
            }
            l.add(p);
        }
        // 同一 exe 的多个实例合成一组
        java.util.Map<String, ProcGroup> byExe =
                new java.util.LinkedHashMap<String, ProcGroup>();
        for (java.util.Map.Entry<Proc, java.util.List<Proc>> en : byRoot.entrySet()) {
            Proc root = en.getKey();
            java.util.List<Proc> items = en.getValue();
            String key = baseAppName(root.name);
            ProcGroup g = byExe.get(key);
            if (g == null) {
                // 组名优先用宿主应用的窗口标题（任务管理器就是这么显示的）
                String ttl = procWindowTitles.get(root.pid);
                g = new ProcGroup((ttl != null && !ttl.isEmpty()) ? ttl : key);
                g.stableKey = key;   // 展开/选中态用的稳定标识（exe 名）
                byExe.put(key, g);
            }
            g.items.addAll(items);
            for (Proc p : items) {
                g.cpu += p.cpu;
                g.mem += p.mem;
            }
        }
        java.util.List<ProcGroup> groups = new java.util.ArrayList<ProcGroup>(byExe.values());
        java.util.Collections.sort(groups, (a, b) -> {
            int c = Double.compare(b.cpu, a.cpu);
            if (c != 0) return c;
            return Long.compare(b.mem, a.mem);
        });
        for (ProcGroup g : groups) {
            java.util.Collections.sort(g.items, (a, b) -> Double.compare(b.cpu, a.cpu));
            ProcRow gr = groupRow(g, catKind);
            rows.add(gr);
            if (!procNodeExpanded(gr.key, catKind)) continue;   // 默认收起
            for (Proc p : g.items) rows.add(procRow(p, catKind));
        }
    }

    /** 后台/系统进程：平铺列出，同名 exe 多实例才分组 */
    private void addFlat(java.util.List<ProcRow> rows, java.util.List<Proc> src, int catKind) {
        java.util.Map<String, java.util.List<Proc>> byExe =
                new java.util.LinkedHashMap<String, java.util.List<Proc>>();
        for (Proc p : src) {
            String key = baseAppName(p.name);
            java.util.List<Proc> l = byExe.get(key);
            if (l == null) {
                l = new java.util.ArrayList<Proc>();
                byExe.put(key, l);
            }
            l.add(p);
        }
        java.util.List<ProcGroup> groups = new java.util.ArrayList<ProcGroup>();
        java.util.List<ProcRow> flats = new java.util.ArrayList<ProcRow>();
        for (java.util.Map.Entry<String, java.util.List<Proc>> en : byExe.entrySet()) {
            java.util.List<Proc> items = en.getValue();
            if (items.size() == 1) {
                flats.add(procRow(items.get(0), catKind));
                continue;
            }
            ProcGroup g = new ProcGroup(groupLabel(items));
            g.stableKey = en.getKey();   // 展开/选中态用的稳定标识（exe 名）
            g.items.addAll(items);
            for (Proc p : items) {
                g.cpu += p.cpu;
                g.mem += p.mem;
            }
            groups.add(g);
        }
        java.util.Collections.sort(flats, (a, b) -> Double.compare(b.cpu, a.cpu));
        java.util.Collections.sort(groups, (a, b) -> {
            int c = Double.compare(b.cpu, a.cpu);
            if (c != 0) return c;
            return Long.compare(b.mem, a.mem);
        });
        rows.addAll(flats);
        for (ProcGroup g : groups) {
            ProcRow gr = groupRow(g, catKind);
            rows.add(gr);
            if (!procNodeExpanded(gr.key, catKind)) continue;
            for (Proc p : g.items) rows.add(procRow(p, catKind));
        }
    }

    /** 进程窗口标题表：pid → 主窗口标题（任务管理器里的「应用名」就是这么来的） */
    private static volatile java.util.Map<Integer, String> procWindowTitles =
            java.util.Collections.emptyMap();

    /**
     * 枚举可见窗口，取每个 pid 的主窗口标题。
     * 任务管理器显示「Windows 资源管理器」「联想电脑管家」而不是 explorer.exe，
     * 就是因为它用的是窗口标题而不是进程名。
     */
    private static java.util.Map<Integer, String> queryWindowTitles() {
        final java.util.Map<Integer, String> map = new java.util.HashMap<Integer, String>();
        try {
            final User32WinApi api = User32WinApi.INSTANCE;
            // 回调里只收集句柄，不调用任何 user32 函数：
            // 在 EnumWindows 回调内部再调 user32 其它 API 会造成重入死锁
            // （实测把整个界面卡住），所以取标题一律放到枚举结束之后做。
            final java.util.List<Pointer> handles = new java.util.ArrayList<Pointer>();
            WindowEnumCb cb = new WindowEnumCb() {
                @Override public boolean callback(Pointer hwnd, Pointer param) {
                    try {
                        handles.add(hwnd);
                    } catch (Throwable ignored) { }
                    return true;
                }
            };
            api.EnumWindows(cb, null);
            // 同一进程可能有多个窗口（主窗口 + 副窗口/弹窗）。
            // 取面积最大的那个当标题，跟任务管理器一致：
            // 否则 QQ 会因为先枚举到「屏幕共享」小窗而被显示成「屏幕共享」。
            final java.util.Map<Integer, Long> areas = new java.util.HashMap<Integer, Long>();
            for (Pointer hwnd : handles) {
                try {
                    if (!api.IsWindowVisible(hwnd)) continue;
                    com.sun.jna.ptr.IntByReference pid = new com.sun.jna.ptr.IntByReference();
                    api.GetWindowThreadProcessId(hwnd, pid);
                    int p = pid.getValue();
                    if (p <= 0) continue;
                    long area = 0;
                    try {
                        WinRect rect = new WinRect();
                        if (api.GetWindowRect(hwnd, rect)) {
                            area = (long) (rect.right - rect.left) * (rect.bottom - rect.top);
                        }
                    } catch (Throwable ignored) { }
                    Long prevArea = areas.get(p);
                    if (prevArea != null && area <= prevArea) continue;
                    int len = api.GetWindowTextLengthW(hwnd);
                    if (len <= 0) continue;
                    char[] buf = new char[len + 1];
                    api.GetWindowTextW(hwnd, buf);
                    String t = new String(buf).trim();
                    // explorer 的窗口标题是 "Program Manager"，任务管理器显示的是
                    // 「Windows 资源管理器」，这里对齐一下
                    if ("Program Manager".equals(t)) {
                        t = langZhStatic ? "Windows 资源管理器" : "Windows Explorer";
                    }
                    if (!t.isEmpty()) {
                        map.put(p, t);
                        areas.put(p, area);
                    }
                } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
        return map;
    }

    /** 进程的显示名：有窗口标题用标题，否则用 exe 文件名 */
    private static String procDisplayName(Proc p) {
        if (p == null) return "";
        java.util.Map<Integer, String> titles = procWindowTitles;
        String t = titles.get(p.pid);
        if (t != null && !t.isEmpty()) return t;
        return p.name;
    }

    /** 按分类取进程列表 */
    private java.util.List<Proc> procsByKind(int kind) {
        java.util.List<Proc> out = new java.util.ArrayList<Proc>();
        java.util.List<Proc> src = procs;
        if (src == null) return out;
        for (Proc p : src) {
            if (p.sysKind != kind) continue;
            if (kind == PROC_APP && p.pid == ownPid) continue;   // 自身不放进应用列表
            out.add(p);
        }
        return out;
    }

    /** 应用进程（非系统、非后台） */
    private java.util.List<Proc> userProcs() {
        return procsByKind(PROC_APP);
    }

    /** 后台进程（会话 0 的服务与厂商后台助手） */
    private java.util.List<Proc> backgroundProcs() {
        return procsByKind(PROC_BG);
    }

    /** 系统进程（关键系统组件，受保护） */
    private java.util.List<Proc> systemProcs() {
        return procsByKind(PROC_SYS);
    }

    /** 进程可执行文件路径缓存：pid → 完整路径 */
    private static final java.util.Map<Integer, String> procPathCache =
            new java.util.concurrent.ConcurrentHashMap<Integer, String>();
    /** 图标缓存：可执行文件路径 → 图标位图 */
    private static final java.util.Map<String, java.awt.image.BufferedImage> iconCache =
            new java.util.concurrent.ConcurrentHashMap<String, java.awt.image.BufferedImage>();

    /**
     * 查询进程可执行文件的完整路径（任务管理器也是靠它来取图标）。
     */
    private static String queryProcPath(int pid) {
        Pointer h = null;
        try {
            h = Kernel32Api.INSTANCE.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid);
            if (h == null || h == Pointer.NULL) return null;
            char[] buf = new char[1024];
            com.sun.jna.ptr.IntByReference sz = new com.sun.jna.ptr.IntByReference(buf.length);
            if (!Kernel32Api.INSTANCE.QueryFullProcessImageNameW(h, 0, buf, sz)) return null;
            return new String(buf, 0, sz.getValue());
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (h != null && h != Pointer.NULL) {
                try { Kernel32Api.INSTANCE.CloseHandle(h); } catch (Throwable ignored) { }
            }
        }
    }

    /** 取进程图标（带缓存）；拿不到返回 null */
    private static java.awt.image.BufferedImage procIcon(int pid, int size) {
        String path = procPathCache.get(pid);
        if (path == null) {
            path = queryProcPath(pid);
            if (path == null) return null;
            procPathCache.put(pid, path);
        }
        java.awt.image.BufferedImage img = iconCache.get(path);
        if (img == null) {
            // 统一取 32px 版本（PNG 高质量），显示时再缩到 16px
            img = extractExeIcon(path, 32);
            if (img != null) {
                if (iconCache.size() > 400) iconCache.clear();
                iconCache.put(path, img);
            }
        }
        return img;
    }

    /**
     * 从可执行文件提取图标：纯 Java 解析 PE 资源表（RT_GROUP_ICON + RT_ICON）。
     *
     * 不用 ExtractIconEx + DrawIconEx 是因为那条路要建 GDI 设备上下文，
     * 在无桌面会话/受限环境下拿不到 DC（ERROR_INVALID_WINDOW_HANDLE）；
     * PE 解析只依赖读文件，任何环境都稳。
     */
    private static java.awt.image.BufferedImage extractExeIcon(String path, int wantSize) {
        return PeIcons.extract(path, wantSize);
    }

    /**
     * PE 文件里的图标资源解析器。
     *
     * 只读文件头 + 资源段（.rsrc），不把整个 exe 读进内存——
     * 有些程序的 exe 有上百 MB，全读既慢又费内存。
     */
    static final class PeIcons {
        private final java.io.RandomAccessFile raf;
        private final byte[] res;        // 资源段字节（res[0] 对应资源目录基址）
        private final int[] sva, svs, sraw, srsz;

        private PeIcons(java.io.RandomAccessFile f, byte[] resBuf,
                        int[] sva, int[] svs, int[] sraw, int[] srsz) {
            this.raf = f;
            this.res = resBuf;
            this.sva = sva; this.svs = svs; this.sraw = sraw; this.srsz = srsz;
        }

        private static int le16(byte[] d, int off) {
            return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8);
        }

        private static int le32(byte[] d, int off) {
            return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8)
                    | ((d[off + 2] & 0xFF) << 16) | ((d[off + 3] & 0xFF) << 24);
        }

        /** RVA → 文件偏移 */
        private int rva2off(int rva) {
            long r = rva & 0xFFFFFFFFL;
            for (int i = 0; i < sva.length; i++) {
                long start = sva[i] & 0xFFFFFFFFL;
                long size = Math.max(svs[i] & 0xFFFFFFFFL, srsz[i] & 0xFFFFFFFFL);
                if (r >= start && r < start + size) {
                    return (int) ((sraw[i] & 0xFFFFFFFFL) + (r - start));
                }
            }
            return -1;
        }

        private byte[] readAt(int off, int len) {
            try {
                byte[] buf = new byte[len];
                raf.seek(off);
                raf.readFully(buf);
                return buf;
            } catch (Throwable ignored) {
                return null;
            }
        }

        /** 找到某个类型目录在资源段里的位置（相对资源目录基址） */
        private int findTypeDir(int type) {
            if (res.length < 16) return -1;
            int named = le16(res, 12);
            int ids = le16(res, 14);
            int n = named + ids;
            for (int i = 0; i < n; i++) {
                int eo = 16 + i * 8;
                if (eo + 8 > res.length) break;
                int nameField = le32(res, eo);
                if ((nameField & 0x80000000) != 0) continue;   // 命名条目，不是类型 id
                int off = le32(res, eo + 4);
                if (nameField == type && (off & 0x80000000) != 0) {
                    return off & 0x7FFFFFFF;
                }
            }
            return -1;
        }

        /**
         * 把资源条目偏移解析成 {RVA, 大小}。
         *
         * PE 资源目录有两种结构：
         *  A) 常规三层：类型 → 名称/ID → 语言 → 数据项；
         *  B) 简化两层：类型 → 名称/ID → 直接指向数据项。
         * 不少打包器（Rust / Go / .NET AOT 生成的启动器）用的是 B，
         * 只按 A 解析就会出现「明明有图标却取不到」，所以两种都支持。
         */
        private int[] resolveData(int off) {
            if ((off & 0x80000000) == 0) {
                return dataEntryAt(off);
            }
            int langDir = off & 0x7FFFFFFF;
            if (langDir + 16 > res.length) return null;
            int ln = le16(res, langDir + 12) + le16(res, langDir + 14);
            for (int k = 0; k < ln; k++) {
                int le = langDir + 16 + k * 8;
                if (le + 8 > res.length) break;
                int loff = le32(res, le + 4);
                if ((loff & 0x80000000) == 0) {
                    int[] d = dataEntryAt(loff);
                    if (d != null) return d;
                    continue;
                }
                int lang2 = loff & 0x7FFFFFFF;
                if (lang2 + 16 > res.length) continue;
                int l2 = le16(res, lang2 + 12) + le16(res, lang2 + 14);
                for (int j = 0; j < l2; j++) {
                    int le2 = lang2 + 16 + j * 8;
                    if (le2 + 8 > res.length) break;
                    int[] d = dataEntryAt(le32(res, le2 + 4));
                    if (d != null) return d;
                }
            }
            return null;
        }

        /** 读取一个 IMAGE_RESOURCE_DATA_ENTRY，返回 {RVA, 大小} */
        private int[] dataEntryAt(int offInRes) {
            if (offInRes + 16 > res.length) return null;
            return new int[]{le32(res, offInRes), le32(res, offInRes + 4)};
        }

        /** 按 id 取出资源数据 {RVA, 大小} */
        private int[] findData(int typeDirOff, int id) {
            if (typeDirOff < 0) return null;
            int named = le16(res, typeDirOff + 12);
            int ids = le16(res, typeDirOff + 14);
            int n = named + ids;
            for (int i = 0; i < n; i++) {
                int eo = typeDirOff + 16 + i * 8;
                if (eo + 8 > res.length) break;
                int nameField = le32(res, eo);
                if ((nameField & 0x80000000) != 0) continue;
                if (nameField != id) continue;
                int[] d = resolveData(le32(res, eo + 4));
                if (d != null) return d;
            }
            return null;
        }

        /** 取类型目录下第一个能用的资源数据 */
        private int[] findFirstData(int typeDirOff) {
            if (typeDirOff < 0) return null;
            int named = le16(res, typeDirOff + 12);
            int ids = le16(res, typeDirOff + 14);
            int n = named + ids;
            for (int i = 0; i < n; i++) {
                int eo = typeDirOff + 16 + i * 8;
                if (eo + 8 > res.length) break;
                int[] d = resolveData(le32(res, eo + 4));
                if (d != null) return d;
            }
            return null;
        }

        /** 读出资源数据并解码成图片 */
        private java.awt.image.BufferedImage decodeResource(int[] entry) {
            if (entry == null) return null;
            int rva = entry[0], size = entry[1];
            int fileOff = rva2off(rva);
            if (fileOff < 0 || size <= 0) return null;
            byte[] data = readAt(fileOff, size);
            if (data == null) return null;
            return decode(data, 0, size);
        }

        /** 提取图标：优先接近目标尺寸、且 32 位色的条目 */
        private java.awt.image.BufferedImage extract(int wantSize) {
            int grpDir = findTypeDir(14);          // RT_GROUP_ICON
            int iconDir = findTypeDir(3);           // RT_ICON
            if (grpDir < 0 || iconDir < 0) return null;
            java.awt.image.BufferedImage best = null;
            int bestScore = Integer.MAX_VALUE;
            for (int gid : listIds(grpDir)) {
                int[] gd = findData(grpDir, gid);
                if (gd == null || gd[1] < 6) continue;
                int fileOff = rva2off(gd[0]);
                if (fileOff < 0) continue;
                byte[] gdBuf = readAt(fileOff, gd[1]);
                if (gdBuf == null || gdBuf.length < 6) continue;
                int count = le16(gdBuf, 4);
                for (int i = 0; i < count; i++) {
                    int eo = 6 + i * 14;
                    if (eo + 14 > gdBuf.length) break;
                    int w = gdBuf[eo] & 0xFF;
                    int dim = (w == 0) ? 256 : w;
                    int bpp = le16(gdBuf, eo + 6);
                    int iconId = le16(gdBuf, eo + 12);
                    int[] idata = findData(iconDir, iconId);
                    if (idata == null) idata = findFirstData(iconDir);
                    if (idata == null) continue;
                    // 优先 32 位色：低色深的老图标放大后会变成色块
                    int score = Math.abs(dim - wantSize) * 2 + (bpp >= 32 ? 0 : 60);
                    if (score >= bestScore) continue;
                    java.awt.image.BufferedImage img = decodeResource(idata);
                    if (img != null) {
                        best = img;
                        bestScore = score;
                    }
                }
            }
            if (best == null) {
                // 兜底：图标组结构异常时，直接遍历 RT_ICON 资源
                int named = le16(res, iconDir + 12);
                int ids = le16(res, iconDir + 14);
                for (int i = 0; i < named + ids; i++) {
                    int eo = iconDir + 16 + i * 8;
                    if (eo + 8 > res.length) break;
                    int[] entry = resolveData(le32(res, eo + 4));
                    java.awt.image.BufferedImage img = decodeResource(entry);
                    if (img == null) continue;
                    int score = Math.abs(img.getWidth() - wantSize);
                    if (score < bestScore) {
                        best = img;
                        bestScore = score;
                    }
                }
            }
            return best;
        }

        /** 类型目录里的 ID 条目 */
        private int[] listIds(int typeDirOff) {
            if (typeDirOff < 0 || typeDirOff + 16 > res.length) return new int[0];
            int named = le16(res, typeDirOff + 12);
            int ids = le16(res, typeDirOff + 14);
            int n = named + ids;
            int[] out = new int[ids];
            int k = 0;
            for (int i = 0; i < n; i++) {
                int eo = typeDirOff + 16 + i * 8;
                if (eo + 8 > res.length) break;
                int nameField = le32(res, eo);
                if ((nameField & 0x80000000) != 0) continue;
                if (k < out.length) out[k++] = nameField;
            }
            if (k == out.length) return out;
            int[] trimmed = new int[k];
            System.arraycopy(out, 0, trimmed, 0, k);
            return trimmed;
        }

        /** 解码 RT_ICON 数据：PNG 或 BMP DIB */
        static java.awt.image.BufferedImage decode(byte[] d, int off, int size) {
            try {
                if (size > 8 && (d[off] & 0xFF) == 0x89 && d[off + 1] == 'P' && d[off + 2] == 'N') {
                    return javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(d, off, size));
                }
                if (size < 40 || le32(d, off) != 40) return null;
                int w = le32(d, off + 4);
                int h = le32(d, off + 8);
                int bpp = le16(d, off + 14);
                int imgH = h / 2;                       // 高度含 AND 掩码
                if (w <= 0 || imgH <= 0 || w > 1024 || imgH > 1024) return null;
                int palette = bpp <= 8 ? (1 << bpp) * 4 : 0;
                int stride = ((w * bpp + 31) / 32) * 4;
                java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(
                        w, imgH, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                for (int y = 0; y < imgH; y++) {
                    int srcRow = off + 40 + palette + (imgH - 1 - y) * stride;  // DIB 自下而上
                    for (int x = 0; x < w; x++) {
                        int a = 255, r = 0, g = 0, bl = 0;
                        if (bpp == 32) {
                            int i = srcRow + x * 4;
                            if (i + 3 >= d.length) continue;
                            bl = d[i] & 0xFF; g = d[i + 1] & 0xFF; r = d[i + 2] & 0xFF;
                            a = d[i + 3] & 0xFF;
                            if (a == 0) a = 255;        // 老图标没有 alpha 通道
                        } else if (bpp == 24) {
                            int i = srcRow + x * 3;
                            if (i + 2 >= d.length) continue;
                            bl = d[i] & 0xFF; g = d[i + 1] & 0xFF; r = d[i + 2] & 0xFF;
                        } else {
                            int i = srcRow + x * (bpp / 8);
                            if (i >= d.length) continue;
                            int idx = bpp == 8 ? (d[i] & 0xFF) : (d[i] & 0x03);
                            int p = off + 40 + idx * 4;
                            if (p + 2 >= d.length) continue;
                            bl = d[p] & 0xFF; g = d[p + 1] & 0xFF; r = d[p + 2] & 0xFF;
                        }
                        img.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | bl);
                    }
                }
                return img;
            } catch (Throwable ignored) {
                return null;
            }
        }

        /** 入口：解析文件的图标（只读文件头 + 资源段） */
        static java.awt.image.BufferedImage extract(String path, int wantSize) {
            java.io.RandomAccessFile raf = null;
            try {
                raf = new java.io.RandomAccessFile(path, "r");
                long len = raf.length();
                if (len < 0x40 || len > Integer.MAX_VALUE) return null;
                byte[] hdr = new byte[(int) Math.min(len, 8192)];
                raf.seek(0);
                raf.readFully(hdr);
                if (hdr[0] != 'M' || hdr[1] != 'Z') return null;
                int peOff = le32(hdr, 0x3C);
                if (peOff < 0 || peOff + 24 > hdr.length) return null;
                if (le32(hdr, peOff) != 0x00004550) return null;
                int coff = peOff + 4;
                int numSections = le16(hdr, coff + 2);
                int optSize = le16(hdr, coff + 16);
                int opt = coff + 20;
                int magic = le16(hdr, opt);
                int ddOff = opt + (magic == 0x20b ? 112 : 96);
                int resRva = le32(hdr, ddOff + 16);
                if (resRva == 0) return null;
                int secOff = opt + optSize;
                if (secOff + numSections * 40 > hdr.length) return null;
                int[] sva = new int[numSections], svs = new int[numSections];
                int[] sraw = new int[numSections], srsz = new int[numSections];
                for (int i = 0; i < numSections; i++) {
                    int sh = secOff + i * 40;
                    svs[i] = le32(hdr, sh + 8);
                    sva[i] = le32(hdr, sh + 12);
                    srsz[i] = le32(hdr, sh + 16);
                    sraw[i] = le32(hdr, sh + 20);
                }
                int idx = -1, delta = 0;
                for (int i = 0; i < numSections; i++) {
                    long va = sva[i] & 0xFFFFFFFFL;
                    long sz = Math.max(svs[i] & 0xFFFFFFFFL, srsz[i] & 0xFFFFFFFFL);
                    long r = resRva & 0xFFFFFFFFL;
                    if (r >= va && r < va + sz) { idx = i; delta = (int) (r - va); break; }
                }
                if (idx < 0) return null;
                int fileOff = (int) ((sraw[idx] & 0xFFFFFFFFL) + delta);
                int fileLen = srsz[idx] - delta;
                if (fileOff < 0 || fileLen <= 0 || (long) fileOff + fileLen > len) return null;
                byte[] resBuf = new byte[fileLen];
                raf.seek(fileOff);
                raf.readFully(resBuf);
                PeIcons parser = new PeIcons(raf, resBuf, sva, svs, sraw, srsz);
                return parser.extract(wantSize);
            } catch (Throwable ignored) {
                return null;
            } finally {
                if (raf != null) {
                    try { raf.close(); } catch (Throwable ignored) { }
                }
            }
        }
    }

    /**
     * 「运行新任务」对话框（对应任务管理器右上角的「运行新任务」）。
     *
     * 系统自带的那个旧对话框没法直接调用：shell32 不导出 ShellExecDialog，
     * 而新版 Win+R 是 explorer 托管的 XAML 窗口，Win32 也调不到，
     * 所以这里自己画一个外观与行为一致的：输入命令 → 可选管理员权限 → 启动。
     */
    private void showRunTaskDialog() {
        String cmd = "";
        boolean admin = false;
        while (true) {
            final String cur = cmd;
            final boolean[] adminFlag = {admin};
            SettingsPanel box = new SettingsPanel(
                    t("运行新任务", "Run new task"),
                    t("Windows 将根据你所输入的名称，为你打开相应的程序、文件夹或 Internet 资源。",
                            "Windows will open the program, folder or Internet resource matching the name you enter."),
                    560, 250, true);
            box.setLayout(null);

            JLabel lab = new JLabel(t("打开(O):", "Open:"));
            lab.setFont(cjk(Font.PLAIN, 12));
            lab.setBounds(20, 84, 70, 24);
            box.add(lab);

            final JTextField field = new JTextField(cur);
            field.setFont(mono(Font.PLAIN, 12));
            field.setBounds(96, 84, 440, 28);
            field.setBackground(theme.light ? new Color(255, 255, 255) : new Color(34, 34, 38));
            field.setForeground(theme.TEXT);
            field.setCaretColor(theme.TEXT);
            Color acc = theme.ACCENT;
            field.setSelectionColor(new Color(acc.getRed(), acc.getGreen(), acc.getBlue(), 120));
            field.setBorder(javax.swing.BorderFactory.createLineBorder(
                    theme.light ? new Color(200, 200, 205) : new Color(58, 58, 64)));
            box.add(field);

            final JCheckBox adminBox = new JCheckBox(
                    t("使用管理权限创建此任务", "Create this task with administrative privileges"));
            adminBox.setFont(cjk(Font.PLAIN, 12));
            adminBox.setBounds(96, 120, 420, 24);
            adminBox.setBackground(box.getBackground());
            adminBox.setForeground(theme.SUBTEXT);
            adminBox.setSelected(admin);
            box.add(adminBox);

            String[] opts = {t("浏览(B)...", "Browse(B)..."), t("取消", "Cancel"), t("确定", "OK")};
            SettingsDialog dlg = new SettingsDialog(t("运行新任务", "Run new task"), box, opts,
                    new int[]{0, -1, 1});
            int r = dlg.showDialog();
            if (r == 0) {
                // 浏览：使用本软件自绘的文件选择窗口（不依赖系统对话框）
                // 默认列出全部文件：运行新任务不只跑 exe，txt / 图片 / 快捷方式都要能选
                File picked = showFilePicker(new File(System.getProperty("user.home", "C:////")), 0);
                if (picked != null) {
                    cmd = picked.getAbsolutePath();
                    admin = adminBox.isSelected();
                    continue;
                }
                return;      // 取消浏览 → 关闭整个对话框
            }
            if (r != 1) return;    // 取消
            cmd = field.getText().trim();
            admin = adminBox.isSelected();
            if (cmd.isEmpty()) return;
            launchRunTask(cmd, admin);
            return;
        }
    }

    /**
     * 启动「运行新任务」里的命令。
     * 管理员勾选时用 runas 动词，会弹 UAC 提权。
     */
    private void launchRunTask(String cmd, boolean admin) {
        try {
            String raw = cmd.trim();
            // 去掉用户可能自己加的外层引号
            if (raw.length() > 1 && raw.startsWith("\"") && raw.endsWith("\"")) {
                raw = raw.substring(1, raw.length() - 1).trim();
            }
            String file = raw;
            String params = null;
            // 只有当整条命令不是一个现成的文件时，才按「程序 + 参数」拆空格。
            // 否则 "D:\我的 文件\a.txt" 会被截成 "D:\我的"，ShellExecute 直接失败。
            if (!new File(raw).isFile()) {
                int sp = raw.indexOf(' ');
                if (sp > 0) {
                    String head = raw.substring(0, sp).trim();
                    if (head.startsWith("\"") && head.length() > 1 && head.charAt(head.length() - 1) == '"') {
                        head = head.substring(1, head.length() - 1);
                    }
                    file = head;
                    params = raw.substring(sp + 1).trim();
                    if (params.startsWith("\"")) params = params.substring(1);
                }
            }
            com.sun.jna.WString op = new com.sun.jna.WString(admin ? "runas" : "open");
            Pointer ret = ShellExecApi.INSTANCE.ShellExecuteW(null, op,
                    new com.sun.jna.WString(file),
                    params == null ? null : new com.sun.jna.WString(params),
                    null, 1);
            if (ret == null || Pointer.nativeValue(ret) <= 32L) {
                showNotice(t("运行新任务", "Run new task"),
                        t("无法启动：" + cmd, "Failed to start: ") + cmd);
            }
        } catch (Throwable e) {
            showNotice(t("运行新任务", "Run new task"),
                    t("无法启动：" + cmd, "Failed to start: ") + cmd);
        }
    }

    /**
     * 滚轮方向：-1 向上 / +1 向下。
     * 高精度滚轮（精确触控板）时 getWheelRotation() 可能是 0，
     * 只看它会出现「往上推反而往下滚」，所以优先用精确值。
     */
    private static int wheelDir(java.awt.event.MouseWheelEvent e) {
        double rot = e.getPreciseWheelRotation();
        if (rot == 0) rot = e.getWheelRotation();
        if (rot == 0) {
            int u = e.getUnitsToScroll();
            return u == 0 ? 0 : (u > 0 ? 1 : -1);
        }
        return rot > 0 ? 1 : -1;
    }

    // ------------------------------------------------------------------
    // 替换系统任务管理器（IFEO 重定向 taskmgr.exe）
    // 开启后，任务栏右键「任务管理器」、Ctrl+Alt+Del 界面、Ctrl+Shift+Esc
    // 都会启动本软件；该机制在安全模式下同样生效。
    // ------------------------------------------------------------------
    private static final String TASKMGR_IFEO_KEY =
            "SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion\\Image File Execution Options\\taskmgr.exe";
    private static final String TASKMGR_DEBUGGER_VALUE = "Debugger";
    private static final Pointer HKEY_LOCAL_MACHINE_PTR = new Pointer(0x80000002L);
    private static final int REG_KEY_ALL_ACCESS = 0xF003F;
    private static final int REG_KEY_WOW64_64 = 0x0100;
    private static final int REG_TYPE_SZ = 1;

    private static boolean isAdminUser() {
        try { return ShellExecApi.INSTANCE.IsUserAnAdmin(); }
        catch (Throwable t) { return false; }
    }

    private static String launchCommandPrefix() {
        String javaHome = System.getProperty("java.home", "");
        File javaw = new File(javaHome, "bin" + File.separator + "javaw.exe");
        String exe = javaw.isFile() ? javaw.getAbsolutePath() : "javaw.exe";
        String jar = "";
        try {
            File f = new File(PerfMonitor.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            jar = f.getAbsolutePath();
        } catch (Throwable ignored) { }
        if (jar.toLowerCase().endsWith(".jar")) {
            return "\"" + exe + "\" -jar \"" + jar + "\"";
        }
        return "\"" + exe + "\" -cp \"" + jar + "\" PerfMonitor";
    }

    private static boolean isTaskMgrReplacementEnabled() {
        try {
            PointerByReference phk = new PointerByReference();
            if (Advapi32.INSTANCE.RegOpenKeyExW(HKEY_LOCAL_MACHINE_PTR, TASKMGR_IFEO_KEY, 0,
                    REG_KEY_WOW64_64 | 0x20019, phk) != 0) return false;
            Pointer hk = phk.getValue();
            try {
                int[] type = new int[1];
                byte[] buf = new byte[2048];
                int[] cb = new int[]{buf.length};
                if (Advapi32.INSTANCE.RegQueryValueExW(hk, TASKMGR_DEBUGGER_VALUE, null, type, buf, cb) != 0) return false;
                int len = Math.max(0, Math.min(cb[0], buf.length));
                String s = new String(buf, 0, len, java.nio.charset.StandardCharsets.UTF_16LE).trim();
                if (s.endsWith("\0")) s = s.substring(0, s.length() - 1);
                s = s.trim();
                if (s.isEmpty()) return false;
                // 只把指向本程序的值视为「已开启」：默认状态为关闭，
                // 其它软件或历史遗留的 Debugger 值不能误判成本功能已开启。
                if (s.equalsIgnoreCase(launchCommandPrefix())) return true;
                return s.toLowerCase(java.util.Locale.ROOT).contains("perfmonitor.jar");
            } finally { Advapi32.INSTANCE.RegCloseKey(hk); }
        } catch (Throwable t) { return false; }
    }

    private static boolean setTaskMgrReplacement(boolean enable) {
        try {
            PointerByReference phk = new PointerByReference();
            int rc = Advapi32.INSTANCE.RegCreateKeyExW(HKEY_LOCAL_MACHINE_PTR, TASKMGR_IFEO_KEY,
                    0, null, 0, REG_KEY_ALL_ACCESS | REG_KEY_WOW64_64, null, phk, new int[1]);
            if (rc != 0) return false;
            Pointer hk = phk.getValue();
            try {
                if (enable) {
                    byte[] data = (launchCommandPrefix() + "\0").getBytes(java.nio.charset.StandardCharsets.UTF_16LE);
                    return Advapi32.INSTANCE.RegSetValueExW(hk, TASKMGR_DEBUGGER_VALUE, 0,
                            REG_TYPE_SZ, data, data.length) == 0;
                } else {
                    int r = Advapi32.INSTANCE.RegDeleteValueW(hk, TASKMGR_DEBUGGER_VALUE);
                    return r == 0 || r == 2;   // 2 = ERROR_FILE_NOT_FOUND
                }
            } finally { Advapi32.INSTANCE.RegCloseKey(hk); }
        } catch (Throwable t) { return false; }
    }

    private static void relaunchElevatedForTaskMgr(boolean enable) {
        try {
            String javaHome = System.getProperty("java.home", "");
            File javaw = new File(javaHome, "bin" + File.separator + "javaw.exe");
            String exe = javaw.isFile() ? javaw.getAbsolutePath() : "javaw.exe";
            String jar = new File(PerfMonitor.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getAbsolutePath();
            String params = "-jar \"" + jar + "\" --set-taskmgr " + (enable ? "on" : "off");
            ShellExecApi.INSTANCE.ShellExecuteW(null, new com.sun.jna.WString("runas"),
                    new com.sun.jna.WString(exe), new com.sun.jna.WString(params), null, 1);
        } catch (Throwable ignored) { }
    }

    /** 替换任务管理器的开启 / 关闭确认框：该功能默认关闭，必须由用户手动确认开启 */
    private boolean confirmTaskMgrReplacement(boolean enable) {
        SettingsPanel box = new SettingsPanel(
                t("替换任务管理器", "Replace Task Manager"),
                enable ? t("默认关闭 · 需手动开启", "Off by default - enable manually")
                       : t("当前已开启", "Currently enabled"),
                460, 196, true);
        box.setLayout(null);
        JTextArea ta = new JTextArea(enable
                ? t("开启后，任务栏右键「任务管理器」、Ctrl+Alt+Del 和 Ctrl+Shift+Esc 都会启动 PolarStar 任务管理器（安全模式下同样生效）。\n此功能默认关闭，开启需要管理员权限。确定开启吗？",
                    "When enabled, Taskbar right-click Task Manager, Ctrl+Alt+Del and Ctrl+Shift+Esc will launch PolarStar Task Manager (also in Safe Mode).\nOff by default; enabling needs administrator permission. Enable?")
                : t("确定关闭并恢复系统自带任务管理器吗？",
                    "Disable and restore the built-in Task Manager?"));
        ta.setFont(cjk(Font.PLAIN, 12));
        ta.setLineWrap(true); ta.setWrapStyleWord(true);
        ta.setEditable(false); ta.setOpaque(false);
        ta.setBounds(20, 72, 420, 58);
        box.add(ta);
        String[] opts = {t("取消", "Cancel"), enable ? t("开启", "Enable") : t("关闭", "Disable")};
        int r = new SettingsDialog(t("替换任务管理器", "Replace Task Manager"), box,
                opts, new int[]{-1, 0}).showDialog();
        return r == 0;
    }

    private void toggleTaskMgrReplacement() {
        boolean cur = isTaskMgrReplacementEnabled();
        final boolean enable = !cur;
        // 默认关闭：只有用户在确认框里点「开启」才会写入系统注册表
        if (!confirmTaskMgrReplacement(enable)) return;
        if (!isAdminUser()) {
            relaunchElevatedForTaskMgr(enable);
            showNotice(t("替换任务管理器", "Replace Task Manager"),
                    t("需要管理员权限，已弹出授权窗口；同意后生效。",
                      "Administrator permission is needed. Approve the UAC prompt to apply."));
            return;
        }
        boolean ok = setTaskMgrReplacement(enable);
        if (!ok) {
            showNotice(t("替换任务管理器", "Replace Task Manager"),
                    t("操作失败：无法写入系统注册表。", "Failed to update system registry."));
            return;
        }
        showNotice(t("替换任务管理器", "Replace Task Manager"),
                enable ? t("已开启：任务栏右键「任务管理器」、Ctrl+Alt+Del 界面和 Ctrl+Shift+Esc 将启动 PolarStar 任务管理器（安全模式下同样生效）。",
                           "Enabled: Taskbar right-click Task Manager, Ctrl+Alt+Del screen and Ctrl+Shift+Esc will launch PolarStar Task Manager (also in Safe Mode).")
                       : t("已关闭：已恢复系统自带任务管理器。",
                           "Disabled: the built-in Task Manager is restored."));
    }

    /** 使用 Windows 原生文件选择窗口，返回选中的文件（取消返回 null） */
    private File showFilePicker(File startDir, int filterMode) {
        String title;
        String pattern = null;
        switch (filterMode) {
            case 1:
                title = t("选择程序", "Choose Program");
                pattern = "*.exe;*.bat;*.cmd";
                break;
            case 2:
                title = t("选择快捷方式", "Choose Shortcut");
                pattern = "*.lnk";
                break;
            case 3:
                title = t("选择背景图片", "Choose Background Image");
                pattern = "*.jpg;*.jpeg;*.png;*.bmp;*.gif;*.webp";
                break;
            default:
                title = t("浏览", "Browse");
                break;
        }
        FileDialog fd = new FileDialog(this, title, FileDialog.LOAD);
        if (startDir != null && startDir.isDirectory()) fd.setDirectory(startDir.getAbsolutePath());
        if (pattern != null) fd.setFile(pattern);
        fd.setVisible(true);
        String name = fd.getFile();
        if (name == null || name.isEmpty()) return null;
        String dir = fd.getDirectory();
        return new File(dir == null ? name : new File(dir, name).getPath());
    }

    /** 轻量提示框 */
    private void showNotice(String title, String msg) {
        SettingsPanel box = new SettingsPanel(title, null, 400, 132, true);
        box.setLayout(null);
        JTextArea ta = new JTextArea(msg);
        ta.setFont(cjk(Font.PLAIN, 12));
        ta.setLineWrap(true); ta.setWrapStyleWord(true);
        ta.setEditable(false); ta.setOpaque(false);
        ta.setBounds(20, 70, 360, 42);
        box.add(ta);
        new SettingsDialog(title, box, new String[]{t("知道了", "OK")}, new int[]{0}).showDialog();
    }

    /** 结束 WinUI 进程页里选中的行：分组行结束整组，进程行结束单个 */
    private void endUi2SelectedProcess() {
        String key = ui2ProcSelKey;
        if (key == null) return;
        ProcRow row = null;
        for (ProcRow r : ui2ProcRows()) {
            if (r.key != null && r.key.equals(key)) { row = r; break; }
        }
        if (row == null) return;
        if (row.protectedProc) {
            // 受保护进程：给出明确原因，而不是静默无反应
            String why = (row.kind == 2 && row.proc != null && row.proc.shellHost)
                    ? t("Windows 资源管理器是桌面外壳进程，结束它会导致桌面崩溃，不能结束",
                        "Windows Explorer hosts the desktop; ending it would crash the shell")
                    : t("系统进程已受保护，不能结束", "System processes are protected");
            showNotice(t("结束进程", "End Task"), why);
            return;
        }
        if (row.kind == 2) {
            Proc p = row.proc;
            if (p == null) return;
            if (!confirmEndProcess(p)) return;
            String err = terminateProcess(p);
            if (err != null) {
                showNotice(t("结束进程", "End Task"), err);
                return;
            }
            ui2ProcSelKey = null;
            queryProcesses();
        } else if (row.kind == 1 && row.grp != null) {
            java.util.List<Proc> targets = new java.util.ArrayList<Proc>(row.grp.items);
            if (targets.isEmpty()) return;
            // 外壳宿主进程不能结束：分组里混进了它就要先剔除，
            // 否则「结束整组」会把桌面外壳一起杀掉。
            java.util.List<Proc> killList = new java.util.ArrayList<Proc>();
            boolean skippedShell = false;
            for (Proc p : targets) {
                if (p.shellHost || isShellHostProc(p, procByPid)) { skippedShell = true; continue; }
                killList.add(p);
            }
            if (killList.isEmpty()) {
                showNotice(t("结束进程", "End Task"),
                        t("Windows 资源管理器是桌面外壳进程，结束它会导致桌面崩溃，不能结束",
                          "Windows Explorer hosts the desktop; ending it would crash the shell"));
                return;
            }
            if (!confirmEndProcessGroup(row.grp.name, killList.size())) return;
            int ok = 0;
            String lastErr = null;
            for (Proc p : killList) {
                String err = terminateProcess(p);
                if (err == null) ok++; else lastErr = err;
            }
            ui2ProcSelKey = null;
            queryProcesses();
            if (skippedShell) {
                lastErr = t("已跳过 Windows 资源管理器（桌面外壳进程，不能结束）",
                            "Windows Explorer was skipped (it hosts the desktop)");
            }
            if (lastErr != null) {
                showNotice(t("结束进程", "End Task"),
                        t("已结束 " + ok + " 个进程。", ok + " processes ended.") + "\n" + lastErr);
            }
        }
    }

    /** 结束整个应用分组的确认框 */
    /**
     * 通用确认框：服务 / 用户页的破坏性操作（停止服务、注销、关机、重启）共用。
     * 返回 true 表示用户点了确认按钮。
     */
    private boolean confirmAction(String head, String sub, String msg, String okLabel) {
        SettingsPanel box = new SettingsPanel(head, sub, 440, 200, true);
        box.setLayout(null);
        JLabel l = new JLabel(msg);
        l.setFont(cjk(Font.PLAIN, 12));
        l.setBounds(20, 84, 400, 48);
        box.add(l);
        String[] opts = {t("取消", "Cancel"), okLabel};
        int r = new SettingsDialog(head, box, opts, new int[]{-1, 0}).showDialog();
        return r == 0;
    }

    /** 表格页动作后重新采集数据（放后台线程，服务页要开几百个句柄） */
    private void scheduleUiPageRefresh() {
        new Thread(this::refreshUiPages).start();
    }

    private boolean confirmEndProcessGroup(String app, int count) {
        SettingsPanel box = new SettingsPanel(
                t("结束进程", "End Task"),
                app + "  ·  " + count + " " + t("个进程", "processes"),
                440, 190, true);
        box.setLayout(null);
        JLabel msg = new JLabel(t("确定要结束这个应用的所有进程吗？未保存的数据会丢失。",
                "End all processes of this app? Unsaved data will be lost."));
        msg.setFont(cjk(Font.PLAIN, 12));
        msg.setBounds(20, 84, 400, 24);
        box.add(msg);
        String[] opts = {t("取消", "Cancel"), t("结束进程", "End task")};
        int r = new SettingsDialog(t("结束进程", "End Task"), box, opts, new int[]{-1, 0}).showDialog();
        return r == 0;
    }

    /** 结束进程前的确认框 */
    private boolean confirmEndProcess(Proc p) {        SettingsPanel box = new SettingsPanel(
                t("结束进程", "End Task"),
                p.name + "  ·  PID " + p.pid,
                430, 180, true);
        box.setLayout(null);
        JLabel msg = new JLabel(t("确定要结束这个进程吗？未保存的数据会丢失。",
                "End this process? Unsaved data will be lost."));
        msg.setFont(cjk(Font.PLAIN, 12));
        msg.setBounds(20, 84, 390, 24);
        box.add(msg);
        String[] opts = {t("取消", "Cancel"), t("结束进程", "End task")};
        int r = new SettingsDialog(t("结束进程", "End Task"), box, opts, new int[]{-1, 0}).showDialog();
        return r == 0;
    }

    /** 进程详情弹窗：展示该进程的 CPU/内存/线程数/路径等信息 */
    private void showProcessDetail(Proc p) {
        if (p == null) return;
        SettingsPanel box = new SettingsPanel(
                t("进程详情", "Process Details"), p.name, 470, 268, true);
        box.setLayout(null);

        String[][] rows = {
                {t("进程 ID", "PID"), String.valueOf(p.pid)},
                {t("CPU 占用", "CPU"), fmt("%.1f %%", p.cpu)},
                {t("内存占用", "Memory"), fmtMemMB(p.mem) + "  (" + fmtSize(p.mem) + ")"},
                {t("线程数", "Threads"), String.valueOf(p.threads)},
                {t("句柄数", "Handles"), p.handles > 0 ? String.valueOf(p.handles) : "--"},
                {t("映像路径", "Path"), processPath(p.pid)},
                {t("状态", "Status"), p.cpu > 0.05 ? t("正在占用资源", "Active") : t("空闲", "Idle")}
        };
        int y = 64;
        for (String[] r : rows) {
            JLabel k = new JLabel(r[0]);
            k.setFont(cjk(Font.PLAIN, 12));
            k.setBounds(20, y, 92, 22);
            box.add(k);
            JLabel v = new JLabel(r[1]);
            v.setFont(cjk(Font.PLAIN, 12));
            v.setBounds(120, y, 330, 22);
            box.add(v);
            y += 25;
        }
        JLabel tip = new JLabel(t("提示：滚轮可在进程列表中上下滚动查看更多程序",
                "Tip: use the mouse wheel to scroll the process list"));
        tip.setFont(cjk(Font.PLAIN, 10));
        tip.setForeground(theme.SUBTEXT);
        tip.setBounds(20, y + 4, 430, 20);
        box.add(tip);

        new SettingsDialog(t("进程详情", "Process Details"), box,
                new String[]{t("关闭", "Close")}, new int[]{0}).showDialog();
    }

    /** 查询进程可执行文件路径（原生 API，Win7+ 可用，不再启动 PowerShell） */
    private String processPath(int pid) {
        Pointer h = null;
        try {
            h = Kernel32Api.INSTANCE.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid);
            if (h != null && h != Pointer.NULL) {
                char[] buf = new char[1024];
                com.sun.jna.ptr.IntByReference sz = new com.sun.jna.ptr.IntByReference(buf.length);
                if (Kernel32Api.INSTANCE.QueryFullProcessImageNameW(h, 0, buf, sz)) {
                    String p = new String(buf, 0, sz.getValue());
                    if (!p.isEmpty()) return p;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (h != null && h != Pointer.NULL) {
                try { Kernel32Api.INSTANCE.CloseHandle(h); } catch (Throwable ignored) { }
            }
        }
        return t("无权限或已退出", "N/A or exited");
    }


    // ------------------------------------------------------------------
    // 硬件识别
    // ------------------------------------------------------------------
    private void loadHardwareInfo() {
        String cpu = "未知处理器", gpu = "未知显卡", memNameS = "", ddr = "未知";
        long vram = -1;

        String cpuKey = "HKLM\\HARDWARE\\DESCRIPTION\\System\\CentralProcessor\\0";
        String regCpu = regQueryValue(cpuKey, "ProcessorNameString");
        // 多源回退：部分精简系统或老机器上 ProcessorNameString 确实缺失。
        // 顺序：JNA/reg.exe 读注册表 -> 环境变量 PROCESSOR_IDENTIFIER -> CPUID 品牌串。
        if (regCpu == null || regCpu.trim().isEmpty()) {
            regCpu = readCpuNameViaCpuid();
        }
        if (regCpu == null || regCpu.trim().isEmpty()) {
            regCpu = System.getenv("PROCESSOR_IDENTIFIER");
        }
        if (regCpu != null && !regCpu.trim().isEmpty()) {
            String cleaned = regCpu.trim();
            // 最后兜底：PROCESSOR_IDENTIFIER 原始格式（如 "Intel64 Family 6 Model 37
            // Stepping 5, GenuineIntel"）对普通用户毫无意义，转成简短可读描述。
            if (cleaned.matches("(?i).*\\bFamily\\s+\\d+.*\\bModel\\s+\\d+.*")) {
                cleaned = humanizeProcessorIdentifier(cleaned);
            }
            cpu = cleaned;
        }

        // 型号名里常带频率后缀，如 "... i5-12400F CPU @ 2.50GHz"：
        // 频率单独提取出来显示（任务管理器风格），型号名去掉后缀更干净
        double nameFreq = 0;
        java.util.regex.Matcher nm = java.util.regex.Pattern
                .compile("@\\s*([\\d.]+)\\s*GHz", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(cpu);
        if (nm.find()) {
            try { nameFreq = Double.parseDouble(nm.group(1)); } catch (Exception ignored) { }
            cpu = cpu.substring(0, nm.start()).trim();
            // 去掉尾部残留的 "CPU" 字样
            cpu = cpu.replaceAll("\\s+CPU$", "").trim();
        }

        int threads = Runtime.getRuntime().availableProcessors();
        if (threads <= 0) threads = 1;
        // 物理核心数：优先用 Windows 的处理器拓扑 API（按物理核心分组，与超线程无关）
        int physical = detectPhysicalCores(threads);
        boolean coreRead = physical > 0;
        boolean reliable = coreRead;
        if (!coreRead) {
            // 兜底：注册表。注意 ~ProcessorCount / ProcessorCount 都是逻辑处理器数，
            // 用它们会把 2 核 4 线程显示成 4 核，故此处不再采用。
            for (String k : new String[]{"NumberOfCores"}) {
                int v = regQueryDword(cpuKey, k);
                if (v > 0 && v <= threads) { physical = v; coreRead = true; reliable = true; break; }
            }
        }
        // 探测不到可信的物理核心数时，只显示线程数（宁可少显示，也不要显示错的）
        if (!coreRead) physical = threads;
        final boolean fReliable = reliable;

        // CPU 主频（速度）：~MHz 当前频率、~MaxMHz 最高频率
        // 多路取数：JNA 直读注册表 → reg.exe 读注册表 → 从 CPU 名称解析（保底）
        double freqGHz = 0, maxFreqGHz = 0;
        Integer mhz = regDwordViaJna(cpuKey, "~MHz");
        Integer maxMhz = regDwordViaJna(cpuKey, "~MaxMHz");
        if (mhz == null || maxMhz == null) {
            // reg.exe 查询整个键的所有值（reg query key 不带 /v 时不列值，故逐个查）
            if (mhz == null) {
                int v = regQueryDword(cpuKey, "~MHz");
                if (v > 0) mhz = v;
            }
            if (maxMhz == null) {
                int v = regQueryDword(cpuKey, "~MaxMHz");
                if (v > 0) maxMhz = v;
            }
        }
        if (maxMhz != null && maxMhz > 0) maxFreqGHz = maxMhz / 1000.0;
        // ~MHz 是「当前」频率，仅在拿不到 ~MaxMHz 时作为标称值兜底
        // （实时主频由性能计数器 \Processor Information\Processor Frequency 提供）
        if (mhz != null && mhz > 0) freqGHz = mhz / 1000.0;
        // 型号名里的频率（如 "i5-12400F CPU @ 2.50GHz"）就是任务管理器显示的「基准速度」，优先级最高
        if (nameFreq > 0) maxFreqGHz = nameFreq;
        if (maxFreqGHz <= 0 && freqGHz > 0) maxFreqGHz = freqGHz;
        // cpuFreqGHz 留给实时频率采集器写（单位 MHz）；此处仅在没有采集数据时先填基准值
        if (cpuFreqGHz <= 0 && maxFreqGHz > 0) cpuFreqGHz = maxFreqGHz * 1000.0;
        cpuMaxFreqGHz = maxFreqGHz;

        String cpuSpec = coreRead
                ? physical + " cores / " + threads + " threads"
                : threads + " threads";

        java.util.List<String> gpuLines = gpuFromRegistry();
        if (gpuLines == null || gpuLines.isEmpty()) gpuLines = gpuFromPowerShell();
        String[] picked = pickBestGpu(gpuLines);
        if (picked != null) {
            gpu = picked[0];
            try { vram = Long.parseLong(picked[1]); } catch (NumberFormatException ignored) { }
        }
        String gpuSpec = vram > 0 ? "VRAM " + fmtSize(vram) : "shared memory";

        String[] mem = memoryFromRegistry();
        if (mem != null) { memNameS = mem[0]; ddr = mem[1]; }
        if ("未知".equals(ddr)) {
            String[] memPs = memoryFromPowerShell();
            if (memPs != null) {
                if (memNameS.isEmpty()) memNameS = memPs[0];
                ddr = memPs[1];
            }
        }
        final long memTotal = totalMemory();
        final String fCpu = cpu, fGpu = gpu, fMem = memNameS, fDdr = ddr;
        final int fCores = physical, fThreads = threads;
        final long fVram = vram;
        final boolean fShared = isIntegratedGpu(fGpu) || fVram <= 0;

        SwingUtilities.invokeLater(() -> {
            PerfMonitor.this.cpuModel = fCpu;
            PerfMonitor.this.cpuCores = fCores;
            PerfMonitor.this.cpuThreads = fThreads;
            PerfMonitor.this.coresReliable = fReliable;
            PerfMonitor.this.gpuModel = fGpu;
            PerfMonitor.this.vramBytes = fVram;
            PerfMonitor.this.memModel = fMem;
            PerfMonitor.this.ddrType = fDdr;
            PerfMonitor.this.memTotalBytes = memTotal;
            PerfMonitor.this.hwReady = true;
            gpuNameText = fGpu;
            gpuMemTotal = fVram;
            gpuShared = fShared;
            applyHardwareLang();
        });
    }

    /**
     * 探测物理核心数。
     *
     * 为什么不用注册表：
     *   - HKLM\HARDWARE\DESCRIPTION\System\CentralProcessor\0 下没有物理核心数
     *   - ~ProcessorCount / ProcessorCount 存的都是「逻辑处理器数」，
     *     2 核 4 线程会被误判成 4 核
     *   - NumberOfCores 是 WMI 的属性，注册表里根本没有
     *
     * 正确来源是 GetLogicalProcessorInformationEx(RelationProcessorCore)：
     * 它按「物理核心」分组返回，2 核 4 线程会得到 2 条记录。
     *
     * @param logicalCount 逻辑处理器数，用于校验返回值是否合理
     * @return 物理核心数；探测失败返回 0
     */
    private static int detectPhysicalCores(int logicalCount) {
        com.sun.jna.Memory buf = null;
        try {
            // LOGICAL_PROCESSOR_RELATIONSHIP 枚举是从 0 开始的：
            // RelationProcessorCore=0, RelationNumaNode=1, RelationCache=2,
            // RelationProcessorPackage=3, RelationGroup=4, RelationAll=0xFFFF
            final int RELATION_PROCESSOR_CORE = 0;
            int bufSize = 64 * 1024;
            buf = new com.sun.jna.Memory(bufSize);
            com.sun.jna.ptr.IntByReference len = new com.sun.jna.ptr.IntByReference(bufSize);
            if (!Kernel32Api.INSTANCE.GetLogicalProcessorInformationEx(RELATION_PROCESSOR_CORE, buf, len)) {
                // 缓冲区不足：按需要的尺寸重新分配再试一次
                int need = len.getValue();
                if (need <= 0 || need > 1024 * 1024) return 0;
                try { buf.close(); } catch (Throwable ignored) { }
                buf = new com.sun.jna.Memory(need);
                len.setValue(need);
                if (!Kernel32Api.INSTANCE.GetLogicalProcessorInformationEx(RELATION_PROCESSOR_CORE, buf, len)) {
                    return 0;
                }
            }
            int total = len.getValue();
            int offset = 0;
            int cores = 0;
            int maskThreads = 0;   // 所有核心记录里的逻辑线程总数，用于交叉验证
            while (offset + 8 <= total) {
                int relationship = buf.getInt(offset);
                int size = buf.getInt(offset + 4);
                if (size <= 0) break;          // 防御：避免异常数据导致死循环
                if (relationship == RELATION_PROCESSOR_CORE) {
                    cores++;
                    // PROCESSOR_RELATIONSHIP 位于记录 +8：
                    //   Flags(1) + EfficiencyClass(1) + Reserved[20] + GroupCount(2) + GroupMask[]
                    int groupCount = buf.getShort(offset + 8 + 22) & 0xFFFF;
                    for (int g = 0; g < groupCount; g++) {
                        // GROUP_AFFINITY 在 x64 上 16 字节（Mask 8 + Group 2 + Reserved 6）；
                        // x86 上 12 字节。按指针宽度区分。
                        int gaSize = com.sun.jna.Native.POINTER_SIZE == 8 ? 16 : 12;
                        long mask = com.sun.jna.Native.POINTER_SIZE == 8
                                ? buf.getLong(offset + 8 + 24 + g * gaSize)
                                : buf.getInt(offset + 8 + 24 + g * gaSize) & 0xFFFFFFFFL;
                        maskThreads += Long.bitCount(mask);
                    }
                }
                offset += size;
            }
            // 交叉验证：掩码统计的逻辑线程数若与 availableProcessors 不符，
            // 可能是 JVM 限制了可见 CPU（容器 / ActiveProcessorCount），此时
            // 核心数记录本身仍然可信，不因掩码不符而丢弃。仅作诊断参考。
            // 真正的硬校验：物理核心数不应超过逻辑处理器数。
            if (cores > 0 && logicalCount > 0 && cores <= logicalCount) return cores;
            return 0;
        } catch (Throwable ignored) {
            return 0;
        } finally {
            if (buf != null) { try { buf.close(); } catch (Throwable ignored) { } }
        }
    }

    /**
     * 读取实际的 UI 缩放比例。
     *
     * 用途：诊断「Windows 做了 DPI 缩放 + Java 又自己缩放」导致的
     * 双重缩放问题——那种情况下图表曲线与文字会整体发糊。
     * 比例不为 1.0 说明系统缩放与 Java 渲染的缩放叠加了。
     */
    private void detectUiScale() {
        try {
            java.awt.GraphicsConfiguration gc = getGraphicsConfiguration();
            if (gc == null) return;
            double sx = gc.getDefaultTransform().getScaleX();
            double sy = gc.getDefaultTransform().getScaleY();
            if (sx > 0 && sy > 0) uiScale = Math.max(sx, sy);
        } catch (Throwable ignored) { }
    }

    /**
     * 直接执行 CPUID 指令读取 CPU 品牌串。
     *
     * 注册表的 ProcessorNameString 就是系统开机时从 CPUID 抄进去的缓存，
     * 但精简系统/老机器上该键可能缺失，此时会退化成 PROCESSOR_IDENTIFIER
     * 的原始格式（如 "Intel64 Family 6 Model 37 Stepping 5, GenuineIntel"）。
     * 直接问 CPU 则不受注册表影响。
     *
     * 实现：用 VirtualAlloc 分配可执行内存，写入 4 段极短的机器码
     * （每段执行 CPUID 后把 EAX/EBX/ECX/EDX 之一移入 EAX 返回），
     * 对 leaf 0x80000002/03/04 各取 4 个寄存器，拼成 48 字节品牌串。
     * x64 调用约定：RCX=leaf；RBX 是非易失寄存器，故 shellcode 先 push/pop 保护。
     *
     * @return CPU 品牌串；不支持或非 x64 时返回 null
     */
    private static String readCpuNameViaCpuid() {
        if (com.sun.jna.Native.POINTER_SIZE != 8) return null;  // 仅 x64
        // 每段：push rbx; mov eax,ecx; xor ecx,ecx; cpuid; [mov eax,<reg>]; pop rbx; ret
        final byte[][] codes = {
            {(byte)0x53,(byte)0x8B,(byte)0xC1,0x31,(byte)0xC9,0x0F,(byte)0xA2,0x5B,(byte)0xC3},
            {(byte)0x53,(byte)0x8B,(byte)0xC1,0x31,(byte)0xC9,0x0F,(byte)0xA2,
             (byte)0x89,(byte)0xD8,0x5B,(byte)0xC3},   // mov eax,ebx
            {(byte)0x53,(byte)0x8B,(byte)0xC1,0x31,(byte)0xC9,0x0F,(byte)0xA2,
             (byte)0x89,(byte)0xC8,0x5B,(byte)0xC3},   // mov eax,ecx
            {(byte)0x53,(byte)0x8B,(byte)0xC1,0x31,(byte)0xC9,0x0F,(byte)0xA2,
             (byte)0x89,(byte)0xD0,0x5B,(byte)0xC3}    // mov eax,edx
        };
        com.sun.jna.Function[] fs = new com.sun.jna.Function[4];
        java.util.List<com.sun.jna.Pointer> allocs = new java.util.ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                com.sun.jna.Pointer p = Kernel32Api.INSTANCE.VirtualAlloc(null,
                        new com.sun.jna.NativeLong(codes[i].length), 0x1000 | 0x2000, 0x40);
                if (p == null) return null;
                allocs.add(p);
                p.write(0, codes[i], 0, codes[i].length);
                fs[i] = com.sun.jna.Function.getFunction(p);
            }
            StringBuilder sb = new StringBuilder();
            for (int leaf : new int[]{0x80000002, 0x80000003, 0x80000004}) {
                for (int r = 0; r < 4; r++) {
                    int v = (Integer) fs[r].invoke(Integer.class, new Object[]{leaf});
                    for (int b = 0; b < 4; b++) sb.append((char) ((v >>> (b * 8)) & 0xFF));
                }
            }
            String name = sb.toString().trim();
            return name.isEmpty() || name.indexOf('\0') >= 0 ? null : name;
        } catch (Throwable ignored) {
            return null;
        } finally {
            for (com.sun.jna.Pointer p : allocs) {
                try { Kernel32Api.INSTANCE.VirtualFree(p, new com.sun.jna.NativeLong(0), 0x8000); }
                catch (Throwable ignored) { }
            }
        }
    }

    /**
     * 把 PROCESSOR_IDENTIFIER 原始格式转成可读文本（最后的兜底）。
     * 例："Intel64 Family 6 Model 37 Stepping 5, GenuineIntel"
     *     -> "Intel Family 6 Model 37 Stepping 5"
     * 只做厂商识别和冗余词清理，不猜测具体型号（避免显示错误的 i3/i5）。
     */
    private static String humanizeProcessorIdentifier(String id) {
        if (id == null) return null;
        String s = id.trim();
        String vendor = "";
        if (s.toUpperCase(java.util.Locale.ROOT).contains("INTEL")) vendor = "Intel ";
        else if (s.toUpperCase(java.util.Locale.ROOT).contains("AMD")) vendor = "AMD ";
        StringBuilder out = new StringBuilder(vendor);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "(Family\\s+\\d+)\\s+(Model\\s+\\d+)\\s+(Stepping\\s+\\d+)",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(s);
        if (m.find()) {
            out.append(m.group(1)).append(' ').append(m.group(2)).append(' ').append(m.group(3));
        } else {
            return s;   // 解析不了就原样显示
        }
        return out.toString();
    }

    /** 按当前语言生成硬件显示文本（原始值已存，切换语言时无需重新检测） */
    private void applyHardwareLang() {
        if (!hwReady) {
            cpuName = gpuName = memName = t("检测中…", "Detecting…");
            cpuSpec = gpuSpec = memSpec = "";
            return;
        }
        cpuName = cpuModel;
        cpuSpec = coresReliable
                ? t(cpuCores + " 核 / " + cpuThreads + " 线程",
                    cpuCores + " cores / " + cpuThreads + " threads")
                : t(cpuThreads + " 线程", cpuThreads + " threads");
        gpuName = gpuModel;
        gpuSpec = vramBytes > 0
                ? t("显存 ", "VRAM ") + fmtSize(vramBytes)
                : t("共享内存", "shared memory");
        memName = memModel.isEmpty() ? t("内存模块", "Memory Module") : memModel;
        String ddrText = "未知".equals(ddrType) ? t("未知", "Unknown") : ddrType;
        memSpec = ddrText + (memTotalBytes > 0 ? " · " + fmtSize(memTotalBytes) : "");
        getContentPane().repaint();
    }

    // ------------------------------------------------------------------
    // GPU
    // ------------------------------------------------------------------
    /**
     * 引号感知的 CSV 行分割：typeperf 的实例名可能含逗号
     * （如 \Processor Information(0,0)），直接 split(",") 会把列切碎导致数据对不上。
     */
    private static java.util.List<String> splitCsvLine(String line) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (line == null) return out;
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (inQuote && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cur.append('"'); i++;
                } else {
                    inQuote = !inQuote;
                }
            } else if (ch == ',' && !inQuote) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        out.add(cur.toString());
        return out;
    }

    /**
     * 实时主频采集：用 Windows 性能计数器 \Processor Information(*)\Processor Frequency，
     * 这正是任务管理器「速度」的数据源（MHz，随负载动态波动，支持睿频）。
     * 该计数器部分老系统不支持，失败时静默忽略，继续用注册表的标称频率。
     */
    /**
     * 实时主频采集：常驻 typeperf 进程持续输出
     *   \Processor Information(*)\Processor Frequency        （基准/固定频率）
     *   \Processor Information(*)\% Processor Performance    （相对基准的百分比，睿频时 >100）
     *
     * 关键：Windows 的 Processor Frequency 计数器返回的是固定基准频率，不随睿频变化，
     * 所以任务管理器的「速度」是用 实际频率 = 基准频率 × Performance% / 100 算出来的。
     * 这里照搬该算法，才能显示会随负载跳动的实时速度（含睿频）。
     */
    private void startCpuFrequencyMonitor() {
        if (!isWindows()) return;
        // 最终兜底：无论首选 PDH 还是降级 typeperf，若连续 3 秒无有效数据，
        // 就用 CallNtPowerInformation(ProcessorInformation) 直读 CurrentMhz 顶上，
        // 保证「速度」至少显示真实当前频率而不是 0.00 GHz。
        // （注意：CurrentMhz 在部分 CPU 上恒等于基准频率，不反映睿频，故仅作最后兜底）
        Thread nativeTh = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(1500);
                    long gap = System.nanoTime() - lastFreqUpdateNs;
                    if (lastFreqUpdateNs > 0 && gap < 3_000_000_000L) continue;
                    double ghz = queryCpuFreqNative();
                    if (ghz > 0) {
                        // cpuFreqGHz 字段实际存 MHz，显示端统一除以 1000
                        cpuFreqGHz = ghz * 1000.0;
                        requestRepaint();
                    }
                } catch (InterruptedException ie) {
                    return;
                } catch (Throwable ignored) {
                }
            }
        }, "polarstar-freq-native");
        nativeTh.setDaemon(true);  // 关窗后不阻止 JVM 退出
        nativeTh.start();

        // 首选 PDH 直读（任务管理器同源，无需 typeperf 进程，免疫计数器本地化）：
        // 成功则直接返回；仅当 pdh.dll 或其计数器不可用时才降级到下面的 typeperf 方案。
        if (startPdhFrequencyMonitor()) return;

        Thread th = new Thread(() -> {
            Process p = null;
            try {
                p = Runtime.getRuntime().exec(new String[]{
                        "typeperf",
                        "\\Processor Information(*)\\Processor Frequency",
                        "\\Processor Information(*)\\% Processor Performance",
                        "-si", "1"
                });
                // 登记到子进程表，窗口关闭时统一清理，避免残留孤儿进程
                track(p);
                freqProcess = p;
                // 中文 Windows 的 typeperf 输出是本地 ANSI 编码，用 UTF-8 读会把中文计数器名变成乱码，
                // 导致「按列名归类」失效；与 execOutput 统一用系统默认编码，中英文列名都能正确匹配。
                BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), java.nio.charset.Charset.defaultCharset()));
                java.util.List<String> cols = null;
                java.util.List<Integer> freqCols = new java.util.ArrayList<>();
                java.util.List<Integer> perfCols = new java.util.ArrayList<>();
                String line;
                while ((line = r.readLine()) != null) {
                    if (cols == null) {
                        // Win11/中文系统兼容：计数器名会被本地化（Processor Frequency -> 处理器频率，
                        // % Processor Performance -> % 处理器性能）。旧代码只认英文 "Processor Frequency"
                        // 找表头，本地化后 cols 永远为 null，主频停在 loadHardwareInfo 写入的基准值，
                        // 表现为「只显示基准频率、没有睿频」。改用 typeperf 表头固定的 CSV 标记识别。
                        if (!line.contains("CSV") || !line.contains(",")) continue;
                        cols = splitCsvLine(line);
                        // 第一层：按列名归类，兼容英文与简体中文计数器名
                        for (int i = 0; i < cols.size(); i++) {
                            String c = cols.get(i).toLowerCase(java.util.Locale.ROOT);
                            if (c.contains("processor performance") || c.contains("处理器性能")) {
                                perfCols.add(i);
                            } else if (c.contains("processor frequency") || c.contains("处理器频率")) {
                                freqCols.add(i);
                            }
                        }
                        // 第二层：列名都不认识（其它语言/改名）时按请求顺序均分——
                        // typeperf 先输出全部频率列，再输出全部性能百分比列，两组实例数相同。
                        if (freqCols.isEmpty() || perfCols.isEmpty()) {
                            freqCols.clear(); perfCols.clear();
                            int dataN = cols.size() - 1;  // 第 0 列是时间戳
                            int half = dataN / 2;
                            for (int i = 1; i <= half; i++) freqCols.add(i);
                            for (int i = half + 1; i <= dataN; i++) perfCols.add(i);
                        }
                        continue;
                    }
                    java.util.List<String> vals = splitCsvLine(line);
                    if (vals.size() != cols.size() || cols.size() < 2) continue;

                    // ① % Processor Performance 的平均值 → 睿频比例
                    double perfSum = 0; int perfN = 0;
                    for (int i : perfCols) {
                        if (i >= vals.size()) continue;
                        try {
                            double v = parseLocaleNumber(vals.get(i).trim().replace("\"", ""));
                            if (v > 1 && v < 1000) { perfSum += v; perfN++; }
                        } catch (Exception ignored) { }
                    }
                    // ② Processor Frequency 的平均值 → 基准频率（MHz）
                    double freqSum = 0; int freqN = 0;
                    for (int i : freqCols) {
                        if (i >= vals.size()) continue;
                        try {
                            double v = parseLocaleNumber(vals.get(i).trim().replace("\"", ""));
                            if (v > 100 && v < 100000) { freqSum += v; freqN++; }
                        } catch (Exception ignored) { }
                    }
                    if (freqN == 0 && perfN == 0) continue;

                    double avgFreq = freqN > 0 ? freqSum / freqN : 0;   // MHz
                    double avgPerf = perfN > 0 ? perfSum / perfN : 0;   // 百分比
                    // 第三层量级校验：频率是几千 MHz，性能百分比通常是几十~几百。
                    // 若位置兜底把两组分反了（freq 反而小于 perf），交换回来，避免速度显示错乱。
                    if (avgFreq > 0 && avgPerf > 0 && avgFreq < avgPerf) {
                        double t = avgFreq; avgFreq = avgPerf; avgPerf = t;
                    }

                    // 基准频率优先用计数器，型号名 @ x.xxGHz 作为兜底
                    double baseMhz = avgFreq;
                    if (baseMhz <= 0 && cpuMaxFreqGHz > 0) baseMhz = cpuMaxFreqGHz * 1000.0;

                    double live = 0;
                    if (baseMhz > 0 && avgPerf > 0) {
                        // 任务管理器算法：实际频率 = 基准 × Performance%
                        live = baseMhz * (avgPerf / 100.0);
                    } else if (baseMhz > 0) {
                        live = baseMhz;
                    }
                    if (live > 0) {
                        cpuFreqGHz = live;
                        lastFreqUpdateNs = System.nanoTime();
                        if (baseMhz > 0) cpuMaxFreqGHz = baseMhz / 1000.0;  // 基准速度
                        requestRepaint();
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (p != null) { try { p.destroy(); } catch (Exception ignored) { } }
                freqProcess = null;
            }
        });
        th.setDaemon(true);
        th.start();
    }

    /**
     * 原生读取 CPU 实时主频，完全绕开 typeperf / Perflib。
     *
     * CallNtPowerInformation(ProcessorInformation=11) 返回每段
     * PROCESSOR_POWER_INFORMATION（24 字节，6 个 ULONG）：
     *   +0 Number, +4 MaxMhz, +8 CurrentMhz, +12 MhzLimit,
     *   +16 MaxIdleState, +20 CurrentIdleState
     * CurrentMhz 是当前 P-State 实际频率，睿频时高于 MaxMhz 基准倍频对应的频率。
     * 返回 GHz；失败返回 -1。
     */
    private double queryCpuFreqNative() {
        // JNA 的 native 内存不受堆压力约束，靠 Cleaner 回收。
        // 本方法每 1.5 秒调一次，不 close 会持续累积 native 内存，必须显式释放。
        com.sun.jna.Memory buf = null;
        try {
            // availableProcessors() 与 Windows 活动处理器数一致，优先于可能探测失败的 cpuThreads
            int n = Runtime.getRuntime().availableProcessors();
            if (n <= 0 || n > 1024) return -1;
            int len = n * 24;
            buf = new com.sun.jna.Memory(len);
            int st = PowerApi.INSTANCE.CallNtPowerInformation(11, null, 0, buf, len);
            // 个别系统处理器组计数与 JVM 报告略有出入，换 cpuThreads 再试一次
            if (st != 0 && cpuThreads > 0 && cpuThreads != n && cpuThreads <= 1024) {
                n = cpuThreads;
                len = n * 24;
                // 换缓冲区前先释放旧的，否则这次重试会再泄漏一块
                try { buf.close(); } catch (Throwable ignored) { }
                buf = new com.sun.jna.Memory(len);
                st = PowerApi.INSTANCE.CallNtPowerInformation(11, null, 0, buf, len);
            }
            if (st != 0) return -1;
            long curSum = 0, maxSum = 0;
            int curN = 0, maxN = 0;
            for (int i = 0; i < n; i++) {
                long cur = buf.getInt(i * 24 + 8) & 0xFFFFFFFFL;
                long max = buf.getInt(i * 24 + 4) & 0xFFFFFFFFL;
                if (cur > 100 && cur < 100000) { curSum += cur; curN++; }
                if (max > 100 && max < 100000) { maxSum += max; maxN++; }
            }
            // 仅在硬件信息尚未给出主频时兜底填写，不覆盖已读到的标称/睿频规格
            if (maxN > 0 && cpuMaxFreqGHz <= 0) cpuMaxFreqGHz = (maxSum / (double) maxN) / 1000.0;
            if (curN == 0) return -1;
            return (curSum / (double) curN) / 1000.0;
        } catch (Throwable ignored) {
            return -1;  // powrprof 缺失或调用失败时静默回退 typeperf
        } finally {
            if (buf != null) { try { buf.close(); } catch (Throwable ignored) { } }
        }
    }

    /**
     * 首选频率采集：pdh.dll 直读任务管理器同款计数器。
     *   实际频率(MHz) = Processor Frequency × % Processor Performance / 100
     * 用 PdhAddEnglishCounterW 强制英文路径，免疫中英文系统本地化；不启外部进程。
     * 返回 true 表示采集线程已启动，false 表示需降级到 typeperf。
     */
    private boolean startPdhFrequencyMonitor() {
        final int PDH_FMT_DOUBLE = 0x00000200;
        try {
            com.sun.jna.ptr.PointerByReference q = new com.sun.jna.ptr.PointerByReference();
            if (PdhApi.INSTANCE.PdhOpenQueryW(null, 0, q) != 0) return false;
            final Pointer query = q.getValue();
            if (query == null) return false;

            com.sun.jna.ptr.PointerByReference cp = new com.sun.jna.ptr.PointerByReference();
            com.sun.jna.ptr.PointerByReference cf = new com.sun.jna.ptr.PointerByReference();
            int sp = PdhApi.INSTANCE.PdhAddEnglishCounterW(query,
                    "\\Processor Information(_Total)\\% Processor Performance", 0, cp);
            int sf = PdhApi.INSTANCE.PdhAddEnglishCounterW(query,
                    "\\Processor Information(_Total)\\Processor Frequency", 0, cf);
            final Pointer pPerf = cp.getValue(), pFreq = cf.getValue();
            if (sp != 0 || sf != 0 || pPerf == null || pFreq == null) {
                try { PdhApi.INSTANCE.PdhCloseQuery(query); } catch (Throwable ignored) { }
                return false;
            }
            Thread th = new Thread(() -> {
                try {
                    int miss = 0;
                    while (true) {
                        Thread.sleep(1000);
                        if (PdhApi.INSTANCE.PdhCollectQueryData(query) != 0) continue;
                        double perf = pdhDouble(pPerf, PDH_FMT_DOUBLE);
                        double freq = pdhDouble(pFreq, PDH_FMT_DOUBLE);
                        if (perf <= 0 || freq <= 0) {
                            if (++miss > 10) return;  // 计数器持续失效，交由最终兜底
                            continue;
                        }
                        miss = 0;
                        double live = freq * (perf / 100.0);  // MHz
                        if (live > 100 && live < 100000) {
                            cpuFreqGHz = live;
                            lastFreqUpdateNs = System.nanoTime();
                            if (cpuMaxFreqGHz <= 0) cpuMaxFreqGHz = freq / 1000.0;
                            requestRepaint();
                        }
                    }
                } catch (InterruptedException ignored) {
                } catch (Throwable ignored) {
                } finally {
                    try { PdhApi.INSTANCE.PdhCloseQuery(query); } catch (Throwable ignored) { }
                }
            }, "polarstar-freq-pdh");
            th.setDaemon(true);
            th.start();
            return true;
        } catch (Throwable ignored) {
            return false;  // pdh.dll 缺失或调用失败，降级到 typeperf
        }
    }

    /** 读取 PDH_FMT_DOUBLE 计数器值；无效样本返回 -1 */
    private double pdhDouble(Pointer counter, int format) {
        // native 内存不受堆压力约束，靠 Cleaner 回收。
        // 本方法被采集线程反复调用，不 close 会持续累积，必须显式释放。
        com.sun.jna.Memory v = new com.sun.jna.Memory(16);
        try {
            int st = PdhApi.INSTANCE.PdhGetFormattedCounterValue(counter, format, null, v);
            if (st != 0 || v.getInt(0) != 0) return -1;  // CStatus 非 0 = 无有效数据（如首次采样）
            double d = v.getDouble(8);
            return (Double.isNaN(d) || Double.isInfinite(d)) ? -1 : d;
        } finally {
            try { v.close(); } catch (Throwable ignored) { }
        }
    }

    /**
     * 磁盘活动时间采集：pdh.dll 直读 \PhysicalDisk(_Total)\% Disk Time。
     * 与 CPU / GPU 一样走 PDH 英文计数器路径，免疫中英文系统本地化，
     * 失败时 diskVal 保持 -1（界面显示「--」，绝不合成假曲线）。
     */
    private void startPdhDiskMonitor() {
        final int PDH_FMT_DOUBLE = 0x00000200;
        try {
            com.sun.jna.ptr.PointerByReference q = new com.sun.jna.ptr.PointerByReference();
            if (PdhApi.INSTANCE.PdhOpenQueryW(null, 0, q) != 0) return;
            final Pointer query = q.getValue();
            if (query == null) return;
            com.sun.jna.ptr.PointerByReference cd = new com.sun.jna.ptr.PointerByReference();
            int st = PdhApi.INSTANCE.PdhAddEnglishCounterW(query,
                    "\\PhysicalDisk(_Total)\\% Disk Time", 0, cd);
            final Pointer pDisk = cd.getValue();
            if (st != 0 || pDisk == null) {
                try { PdhApi.INSTANCE.PdhCloseQuery(query); } catch (Throwable ignored) { }
                return;
            }
            Thread th = new Thread(() -> {
                try {
                    while (true) {
                        Thread.sleep(1000);
                        if (PdhApi.INSTANCE.PdhCollectQueryData(query) != 0) continue;
                        double d = pdhDouble(pDisk, PDH_FMT_DOUBLE);
                        if (d >= 0) {
                            // % Disk Time 在 Win7 等系统上可能因并发 IO 超过 100%，钳制到 100% 而不是丢弃样本
                            diskVal = Math.min(1.0, d / 100.0);
                            pushHistory(diskHistory, diskVal);
                            requestRepaint();
                        }
                    }
                } catch (InterruptedException ignored) {
                } catch (Throwable ignored) {
                } finally {
                    try { PdhApi.INSTANCE.PdhCloseQuery(query); } catch (Throwable ignored) { }
                }
            }, "polarstar-disk-pdh");
            th.setDaemon(true);
            th.start();
        } catch (Throwable ignored) { }
    }

    /**
     * 进程级磁盘 IO 采集：PDH \Process(*)\IO Read/Write Bytes/sec + \Process(*)\ID Process。
     * 三个通配符计数器一次采样即可把实例名映射到 PID，无需逐个进程开句柄。
     */
    private void startProcIoMonitor() {
        final int PDH_FMT_DOUBLE = 0x00000200;
        try {
            com.sun.jna.ptr.PointerByReference q = new com.sun.jna.ptr.PointerByReference();
            if (PdhApi.INSTANCE.PdhOpenQueryW(null, 0, q) != 0) return;
            final Pointer query = q.getValue();
            if (query == null) return;
            com.sun.jna.ptr.PointerByReference cr = new com.sun.jna.ptr.PointerByReference();
            com.sun.jna.ptr.PointerByReference cw = new com.sun.jna.ptr.PointerByReference();
            com.sun.jna.ptr.PointerByReference cp = new com.sun.jna.ptr.PointerByReference();
            int s1 = PdhApi.INSTANCE.PdhAddEnglishCounterW(query,
                    "\\Process(*)\\IO Read Bytes/sec", 0, cr);
            int s2 = PdhApi.INSTANCE.PdhAddEnglishCounterW(query,
                    "\\Process(*)\\IO Write Bytes/sec", 0, cw);
            int s3 = PdhApi.INSTANCE.PdhAddEnglishCounterW(query,
                    "\\Process(*)\\ID Process", 0, cp);
            if (s1 != 0 || s2 != 0 || s3 != 0) {
                PdhApi.INSTANCE.PdhCloseQuery(query);
                return;
            }
            final Pointer pRead = cr.getValue(), pWrite = cw.getValue(), pPid = cp.getValue();
            PdhApi.INSTANCE.PdhCollectQueryData(query);   // 建立基线
            Thread th = new Thread(() -> {
                try {
                    while (true) {
                        Thread.sleep(1500);
                        if (PdhApi.INSTANCE.PdhCollectQueryData(query) != 0) continue;
                        java.util.Map<String, Double> rd = pdhCounterArray(pRead);
                        java.util.Map<String, Double> wr = pdhCounterArray(pWrite);
                        java.util.Map<String, Double> pids = pdhCounterArray(pPid);
                        if (pids.isEmpty()) continue;
                        java.util.Map<Integer, double[]> agg = new java.util.HashMap<>();
                        for (java.util.Map.Entry<String, Double> e : pids.entrySet()) {
                            int pid = (int) Math.round(e.getValue());
                            if (pid <= 0) continue;
                            double r = rd.containsKey(e.getKey()) ? rd.get(e.getKey()) : 0;
                            double w = wr.containsKey(e.getKey()) ? wr.get(e.getKey()) : 0;
                            double[] cur = agg.get(pid);
                            if (cur == null) agg.put(pid, new double[]{r, w});
                            else { cur[0] += r; cur[1] += w; }
                        }
                        procIoRates = agg;
                    }
                } catch (InterruptedException ignored) {
                } catch (Throwable ignored) {
                } finally {
                    try { PdhApi.INSTANCE.PdhCloseQuery(query); } catch (Throwable ignored) { }
                }
            }, "polarstar-proc-io");
            th.setDaemon(true);
            th.start();
        } catch (Throwable ignored) { }
    }

    /** 读一个通配符 PDH 计数器全部实例 -> {实例名: 数值} */
    private static java.util.Map<String, Double> pdhCounterArray(Pointer ctr) {
        java.util.Map<String, Double> m = new java.util.HashMap<>();
        final int PDH_FMT_DOUBLE = 0x00000200, PDH_MORE_DATA = 0x800007D2;
        try {
            com.sun.jna.ptr.IntByReference size = new com.sun.jna.ptr.IntByReference();
            com.sun.jna.ptr.IntByReference cnt = new com.sun.jna.ptr.IntByReference();
            int st = PdhApi.INSTANCE.PdhGetFormattedCounterArrayW(
                    ctr, PDH_FMT_DOUBLE, size, cnt, null);
            if ((st != PDH_MORE_DATA && st != 0) || size.getValue() <= 0) return m;
            com.sun.jna.Memory buf = new com.sun.jna.Memory(size.getValue());
            try {
                st = PdhApi.INSTANCE.PdhGetFormattedCounterArrayW(
                        ctr, PDH_FMT_DOUBLE, size, cnt, buf);
                if (st == PDH_MORE_DATA && size.getValue() > buf.size()) {
                    buf.close();
                    buf = new com.sun.jna.Memory(size.getValue());
                    st = PdhApi.INSTANCE.PdhGetFormattedCounterArrayW(
                            ctr, PDH_FMT_DOUBLE, size, cnt, buf);
                }
                if (st != 0) return m;
                final int ptr = com.sun.jna.Native.POINTER_SIZE;
                final int itemSize = ptr + (ptr == 8 ? 16 : 12);
                final int offDbl = ptr + (ptr == 8 ? 8 : 4);
                final int total = (int) buf.size();
                int n = Math.min(cnt.getValue(), total / itemSize);
                byte[] raw = new byte[256];
                for (int i = 0; i < n; i++) {
                    long off = (long) i * itemSize;
                    if (buf.getInt(off + ptr) != 0) continue;
                    double v = buf.getDouble(off + offDbl);
                    if (Double.isNaN(v) || Double.isInfinite(v) || v < 0) continue;
                    Pointer np = buf.getPointer(off);
                    if (np == null) continue;
                    long rel = com.sun.jna.Pointer.nativeValue(np)
                            - com.sun.jna.Pointer.nativeValue(buf);
                    if (rel < 0 || rel >= total) continue;
                    int rlen = (int) Math.min(raw.length, total - rel);
                    buf.read(rel, raw, 0, rlen);
                    StringBuilder sb = new StringBuilder();
                    for (int j = 0; j + 1 < rlen; j += 2) {
                        char ch = (char) ((raw[j + 1] & 0xFF) << 8 | (raw[j] & 0xFF));
                        if (ch == 0) break;
                        sb.append(ch);
                    }
                    if (sb.length() > 0) m.put(sb.toString(), v);
                }
            } finally {
                buf.close();
            }
        } catch (Throwable ignored) { }
        return m;
    }

    /** 按 PID 统计 TCP 连接数（IPv4 + IPv6），作为「网络活动」的可靠归因指标 */
    private static java.util.Map<Integer, Integer> queryProcTcpConns() {
        java.util.Map<Integer, Integer> m = new java.util.HashMap<>();
        // AF_INET=2 / AF_INET6=23，TCP_TABLE_OWNER_PID_ALL=5
        // MIB_TCPROW_OWNER_PID=24 字节（PID@20）；
        // MIB_TCP6ROW_OWNER_PID=56 字节（PID@52，之前写成 48/44 会读错 IPv6 连接归属）。
        int[] afs = {2, 23};
        int[] strides = {24, 56};
        int[] pidOffs = {20, 52};
        for (int k = 0; k < afs.length; k++) {
            com.sun.jna.Memory buf = null;
            try {
                com.sun.jna.ptr.IntByReference size = new com.sun.jna.ptr.IntByReference();
                int st = IpHelperApi.INSTANCE.GetExtendedTcpTable(null, size, false, afs[k], 5, 0);
                int need = size.getValue();
                if (need <= 4 || need > 4 * 1024 * 1024) continue;
                buf = new com.sun.jna.Memory(need);
                st = IpHelperApi.INSTANCE.GetExtendedTcpTable(buf, size, false, afs[k], 5, 0);
                if (st != 0) continue;
                int n = Math.min(buf.getInt(0), (need - 4) / strides[k]);
                for (int i = 0; i < n; i++) {
                    int pid = buf.getInt(4 + i * strides[k] + pidOffs[k]);
                    if (pid > 0) {
                        Integer c = m.get(pid);
                        m.put(pid, c == null ? 1 : c + 1);
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (buf != null) buf.close();
            }
        }
        return m;
    }

    /** 常驻的 typeperf 进程（采集 CPU 实时频率） */
    private volatile Process freqProcess = null;

    /**
     * 清理本程序启动的所有外部命令进程。
     *
     * 背景：主频采集使用常驻 typeperf（-si 1 持续输出），若窗口关闭时
     * 不显式结束，该进程会成为孤儿并永久占用 CPU 与句柄。
     * 这里统一登记所有启动过的子进程，退出时逐一销毁。
     */
    private final java.util.Set<Process> childProcesses =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<Process, Boolean>());

    /** 登记子进程，便于退出时统一清理 */
    private Process track(Process p) {
        if (p != null) {
            childProcesses.add(p);
            // 后台等待其结束，结束后移出集合（不阻塞调用方）
            Thread w = new Thread(() -> {
                try { p.waitFor(); } catch (InterruptedException ignored) { }
                catch (Exception ignored) { }
                childProcesses.remove(p);
            });
            w.setDaemon(true);
            w.start();
        }
        return p;
    }

    /** 结束所有已登记的子进程 */
    private void cleanupChildProcesses() {
        for (Process p : childProcesses) {
            try { if (p.isAlive()) p.destroy(); } catch (Exception ignored) { }
        }
        childProcesses.clear();
        Process fp = freqProcess;
        if (fp != null) {
            try { fp.destroyForcibly(); } catch (Exception ignored) { }
        }
        // 常驻网络采集进程同样需要强制结束，否则会残留孤儿 typeperf
        Process np = netProcess;
        if (np != null) {
            try { np.destroyForcibly(); } catch (Exception ignored) { }
        }
        closeGpuPdh();
    }

    // ------------------------------------------------------------------
    // 外部命令执行（统一入口）
    // ------------------------------------------------------------------
    /**
     * 安全执行外部命令并读取其标准输出。
     *
     * 相比直接 Runtime.exec 的改进：
     *  1) redirectErrorStream(true)：把 stderr 合并进 stdout 一起读，
     *     否则子进程往 stderr 写满 4KB 管道缓冲时会永久阻塞、readLine 永不返回；
     *  2) 读取完毕后显式关闭流并 waitFor，避免句柄泄漏；
     *  3) 超时强制销毁，避免子进程挂死时拖住采集线程；
     *  4) 统一 UTF-8 解码（Windows 上 reg/tasklist 中文输出会乱码）。
     *
     * @param cmd 命令与参数
     * @param timeoutMs 超时毫秒
     * @return 输出文本；失败或超时返回 null
     */
    /** 外部命令输出的读取上限：Win11 上 \GPU Engine(*) 可有上千实例，输出可达数 MB */
    private static final int MAX_EXEC_OUTPUT = 4 * 1024 * 1024;

    private static String execOutput(String[] cmd, int timeoutMs) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            String out;
            // 用平台默认编码而非硬编码 UTF-8：中文 Windows 上命令行工具
            // （typeperf / netstat / nvidia-smi）输出的是 ANSI(GBK)。
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), java.nio.charset.Charset.defaultCharset()))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) {
                    sb.append(line).append('\n');
                    if (sb.length() > MAX_EXEC_OUTPUT) break;
                }
                out = sb.toString();
            }
            // 读取完毕后再等待，避免管道满时死锁
            if (!p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                return null;
            }
            return out;
        } catch (Exception e) {
            return null;
        } finally {
            if (p != null) { try { p.destroy(); } catch (Exception ignored) { } }
        }
    }

    /** 安全执行外部命令并读取输出（默认 8 秒超时） */
    private static String execOutput(String[] cmd) {
        return execOutput(cmd, 8000);
    }

    // ------------------------------------------------------------------
    // GPU
    // ------------------------------------------------------------------
    /**
     * 根据 GPU 采集的实际耗时自适应调整采集间隔。
     *
     * 耗时短（Win10 常见，几十毫秒）-> 保持 2 秒，保证负载曲线跟手；
     * 耗时长（Win11 实例爆炸时可达数秒）-> 自动拉长到 5 秒，
     * 避免后台线程长期占用 CPU，把图表刷新拖慢。
     */
    private void adaptGpuInterval(long costMs) {
        if (gpuTimer == null) return;
        int want = costMs > 800 ? 5000 : 2000;
        if (gpuTimer.getDelay() != want) gpuTimer.setDelay(want);
    }

    private void queryGpuLoad() {
        // GPU 传感器：先走 D3DKMT（WDDM 标准项，跨 NVIDIA/AMD/Intel 通用），
        // 再用 nvidia-smi 补齐功耗与核心频率（N 卡独有信息）。
        // 两者互不覆盖：D3DKMT 负责温度/风扇/显存频率，nvidia-smi 负责功耗/核心频率。
        try { queryGpuSensorsD3dk(); } catch (Throwable ignored) { }
        try { queryNvidiaSensors(); } catch (Throwable ignored) { }
        try { queryGpuSensorsAdl(); } catch (Throwable ignored) { }
        try { queryGpuSensorsIgcl(); } catch (Throwable ignored) { }

        // 原生 PDH 直读优先：\GPU Engine(*) 是 Windows 10 1709 起才提供的计数器。
        // Win7 / Win8 / 旧版 Win10 没有该计数器，改用 D3DKMTQueryStatistics 节点运行时间
        // 计算 GPU 引擎占用率（WDDM 1.1 接口，Win7 起可用），再退化到 NVIDIA nvidia-smi。
        // 全部取不到时界面显示 "--"，绝不合成假数据。
        GpuResult r = null;
        String model = gpuModel == null ? "" : gpuModel.toLowerCase();
        boolean isNvidia = model.contains("nvidia") || model.contains("geforce")
                || model.contains("quadro") || model.contains("tesla");
        // 诊断开关：-Dpolarstar.gpu.d3dkmt=true 可强制走 D3DKMT 统计路径，便于在 Win10/11 上验证 Win7 备用逻辑
        boolean forceD3dkmt = "true".equalsIgnoreCase(System.getProperty("polarstar.gpu.d3dkmt"));
        if (supportsGpuEngineCounters() && !forceD3dkmt) {
            r = queryGpuPdh();
            if (r == null && isNvidia) r = queryNvidia();
            if (r == null) r = queryTypeperf();
            if (r == null) r = gpuResultFromD3dkmtStats();
        } else {
            r = gpuResultFromD3dkmtStats();
            if (r == null && isNvidia) r = queryNvidia();
        }
        final GpuResult res = r;
        gpuCollectOk = (r != null && r.load >= 0);
        // 传感器读数可能先于负载计数器就绪（或负载计数器始终不可用），
        // 因此单独记一个标记，变化时同样触发重绘，避免温度/风扇显示不刷新。
        final String sensorSig = sensorSignature();
        SwingUtilities.invokeLater(() -> {
            // 无可用 GPU 计数器时 res 可能为 null，必须判空，否则每 2 秒抛一次 NPE
            if (res == null) {
                if (!sensorSig.equals(sensorSignature())) repaint();
                return;
            }
            if (res.load >= 0) {
                gpuVal = res.load;
                animGpu.target = res.load;
                animGpu.shown = res.load;
                pushHistory(gpuHistory, gpuVal);
                String vramLbl = t("显存 ", "vram ");
                if (res.memTotal > 0) {
                    gpuMemTotal = res.memTotal;
                    gpuDetail = vramLbl + fmtSize(res.memFree) + " / " + fmtSize(res.memTotal);
                } else if (gpuMemTotal > 0) {
                    gpuDetail = vramLbl + fmtSize(gpuMemTotal)
                            + (gpuShared ? t(" · 共享", " · shared") : "");
                } else {
                    gpuDetail = vramLbl + "--";
                }
                if (res.name != null && !res.name.isEmpty()) gpuNameText = res.name;
                repaint();
            }
        });
    }

    static class GpuResult {
        String name;
        double load = -1;
        long memTotal = -1, memFree = -1;
    }

    /** 常驻 GPU 引擎 PDH 查询，退出时统一关闭 */
    private Pointer gpuPdhQuery = null, gpuPdhCounter = null;

    private void closeGpuPdh() {
        Pointer q = gpuPdhQuery;
        gpuPdhQuery = null;
        gpuPdhCounter = null;
        if (q != null) {
            try { PdhApi.INSTANCE.PdhCloseQuery(q); } catch (Throwable ignored) { }
        }
    }

    /**
     * 原生读取 GPU 占用率：pdh.dll 直读 \GPU Engine(*)\Utilization Percentage。
     *
     * 这是 WDDM 标准计数器，由 Windows 内核的 GPU 调度器提供，
     * AMD / Intel / NVIDIA 显卡只要装了正常 WDDM 驱动就都有，
     * 与厂商专属命令行工具无关（nvidia-smi 仅支持 N 卡）。
     * 用 PdhAddEnglishCounterW 强制英文路径，免疫中英文系统本地化；
     * 常驻查询不启动任何外部进程，比每次 spawn typeperf 快一个数量级。
     *
     * 实例名格式为 pid_N_luid_0x..._0x..._phys_N_eng_N_engtype_XXX，
     * 按 luid + engtype 分组后取活跃适配器的最大引擎利用率，
     * 与任务管理器「GPU 利用率」口径一致。任一步异常返回 null 交由上层降级。
     */
    private GpuResult queryGpuPdh() {
        if (!isWindows() || !supportsGpuEngineCounters()) return null;
        final int PDH_FMT_DOUBLE = 0x00000200;
        final int PDH_MORE_DATA = 0x800007D2;
        long t0 = System.currentTimeMillis();
        try {
            if (gpuPdhQuery == null) {
                com.sun.jna.ptr.PointerByReference q = new com.sun.jna.ptr.PointerByReference();
                if (PdhApi.INSTANCE.PdhOpenQueryW(null, 0, q) != 0) return null;
                Pointer query = q.getValue();
                if (query == null) return null;
                com.sun.jna.ptr.PointerByReference c = new com.sun.jna.ptr.PointerByReference();
                int st = PdhApi.INSTANCE.PdhAddEnglishCounterW(query,
                        "\\GPU Engine(*)\\Utilization Percentage", 0, c);
                if (st != 0 || c.getValue() == null) {
                    PdhApi.INSTANCE.PdhCloseQuery(query);
                    return null;
                }
                gpuPdhQuery = query;
                gpuPdhCounter = c.getValue();
                // 首次 collect 建立基线，下次采样才有利用率差值
                PdhApi.INSTANCE.PdhCollectQueryData(query);
                gpuCollectMs = System.currentTimeMillis() - t0;
                adaptGpuInterval(gpuCollectMs);
                return null;
            }
            if (PdhApi.INSTANCE.PdhCollectQueryData(gpuPdhQuery) != 0) {
                closeGpuPdh();
                return null;
            }
            com.sun.jna.ptr.IntByReference size = new com.sun.jna.ptr.IntByReference();
            com.sun.jna.ptr.IntByReference count = new com.sun.jna.ptr.IntByReference();
            int st = PdhApi.INSTANCE.PdhGetFormattedCounterArrayW(
                    gpuPdhCounter, PDH_FMT_DOUBLE, size, count, null);
            if ((st != PDH_MORE_DATA && st != 0)
                    || size.getValue() <= 0 || count.getValue() <= 0) {
                closeGpuPdh();
                return null;
            }
            com.sun.jna.Memory buf = new com.sun.jna.Memory(size.getValue());
            try {
                st = PdhApi.INSTANCE.PdhGetFormattedCounterArrayW(
                        gpuPdhCounter, PDH_FMT_DOUBLE, size, count, buf);
                if (st == PDH_MORE_DATA && size.getValue() > buf.size()) {
                    // 新进程启动导致实例数增长，按新尺寸重分配重试一次
                    buf.close();
                    buf = new com.sun.jna.Memory(size.getValue());
                    st = PdhApi.INSTANCE.PdhGetFormattedCounterArrayW(
                            gpuPdhCounter, PDH_FMT_DOUBLE, size, count, buf);
                }
                if (st != 0) { closeGpuPdh(); return null; }
                gpuCollectMs = System.currentTimeMillis() - t0;
                adaptGpuInterval(gpuCollectMs);

                // PDH_FMT_COUNTERVALUE_ITEM_W: szName(ptr) + PDH_FMT_COUNTERVALUE(CStatus+double)
                final int ptr = com.sun.jna.Native.POINTER_SIZE;
                final int itemSize = ptr + (ptr == 8 ? 16 : 12);
                final int offDbl = ptr + (ptr == 8 ? 8 : 4);
                final int totalBytes = size.getValue();
                final int n = Math.min(count.getValue(), totalBytes / itemSize);
                java.util.regex.Pattern pLuid = java.util.regex.Pattern.compile(
                        "luid_(0x[0-9A-Fa-f]+_0x[0-9A-Fa-f]+(?:_0x[0-9A-Fa-f]+)?)");
                java.util.regex.Pattern pType = java.util.regex.Pattern.compile(
                        "engtype_([A-Za-z0-9_]+)");
                java.util.Map<String, Double> byType = new java.util.HashMap<>();
                java.util.Set<String> luids = new java.util.HashSet<>();
                byte[] raw = new byte[256];
                for (int i = 0; i < n; i++) {
                    long off = (long) i * itemSize;
                    if (buf.getInt(off + ptr) != 0) continue;  // CStatus!=0：实例无有效样本
                    double v = buf.getDouble(off + offDbl);
                    if (!(v > 0) || v > 100000) continue;
                    Pointer np = buf.getPointer(off);
                    if (np == null) continue;
                    // PDH 把实例名字符串紧跟在 ITEM 数组之后，szName 是指向缓冲区内的指针。
                    // 手动按 UTF-16LE 解码，不依赖 JDK 字符集别名，精简运行时同样可靠。
                    long rel = Pointer.nativeValue(np) - Pointer.nativeValue(buf);
                    if (rel < 0 || rel >= totalBytes) continue;
                    int rlen = (int) Math.min(raw.length, totalBytes - rel);
                    buf.read(rel, raw, 0, rlen);
                    StringBuilder sb = new StringBuilder();
                    for (int j = 0; j + 1 < rlen; j += 2) {
                        char ch = (char) ((raw[j] & 0xFF) | ((raw[j + 1] & 0xFF) << 8));
                        if (ch == 0) break;
                        sb.append(ch);
                    }
                    String name = sb.toString();
                    java.util.regex.Matcher ml = pLuid.matcher(name);
                    java.util.regex.Matcher mt = pType.matcher(name);
                    if (!ml.find() || !mt.find()) continue;
                    String luid = ml.group(1).toLowerCase(java.util.Locale.ROOT);
                    String key = luid + "|" + mt.group(1);
                    luids.add(luid);
                    Double prev = byType.get(key);
                    byType.put(key, (prev == null ? 0.0 : prev) + v);
                }
                double best = bestGpuLoad(byType, luids);
                if (best < 0) return null;
                GpuResult g = new GpuResult();
                g.name = gpuNameText;
                g.load = best;
                return g;
            } finally {
                try { buf.close(); } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) {
            closeGpuPdh();
            return null;
        }
    }

    /** 按 luid|engtype 聚合结果求活跃适配器的最大引擎利用率（0~1）；无有效数据返回 -1 */
    private static double bestGpuLoad(java.util.Map<String, Double> byType,
                                      java.util.Set<String> luids) {
        if (byType.isEmpty() || luids.isEmpty()) return -1;
        double best = -1;
        for (String luid : luids) {
            String prefix = luid + "|";
            double gpuMax = 0;
            for (java.util.Map.Entry<String, Double> e : byType.entrySet()) {
                if (e.getKey().startsWith(prefix) && e.getValue() > gpuMax) gpuMax = e.getValue();
            }
            if (gpuMax > best) best = gpuMax;
        }
        return best < 0 ? -1 : Math.min(best / 100.0, 1.0);
    }

    // ------------------------------------------------------------------
    // GPU 传感器：D3DKMT（WDDM 层，跨 NVIDIA / AMD / Intel 通用）
    // ------------------------------------------------------------------
    /**
     * gdi32：D3DKMT 查询接口。
     *
     * D3DKMTQueryAdapterInfo + KMTQAITYPE_ADAPTERPERFDATA 是 Windows 显示
     * 驱动模型（WDDM）的标准查询项：温度 / 风扇 / 功耗 / 显存频率由**显示驱动
     * 自己上报**给内核，Windows 再原样透出给应用。Windows 11 任务管理器显示
     * 的 GPU 温度走的正是这条路径。
     *
     * 因此这一套代码对 NVIDIA、AMD、Intel 完全通用——不需要 nvidia-smi、
     * 不需要 ADL / IGCL 厂商私有 SDK、不需要装任何第三方软件，
     * 也不需要管理员权限（纯用户态查询）。
     *
     * 前提是驱动实现了该查询项：独显通常都有；核显多数只报 0（读不到就显示 --）。
     */
    private interface Gdi32Api extends Library {
        Gdi32Api INSTANCE = Native.load("gdi32", Gdi32Api.class);
        int D3DKMTEnumAdapters2(Pointer pEnumAdapters2);
        int D3DKMTQueryAdapterInfo(Pointer pQueryAdapterInfo);
        /** 通过 GDI 显示设备名（\\.\DISPLAY1）打开适配器，Win7 起可用 */
        int D3DKMTOpenAdapterFromGdiDisplayName(Pointer pOpenAdapter);
        int D3DKMTCloseAdapter(Pointer pCloseAdapter);
        /** 查询 WDDM 统计（节点运行时间等），Win7 上可作为 GPU 占用率来源 */
        int D3DKMTQueryStatistics(Pointer pQueryStatistics);
        Pointer CreateRoundRectRgn(int x1, int y1, int x2, int y2, int w, int h);
    }

    /** DISPLAY_DEVICEW（EnumDisplayDevicesW 用） */
    @Structure.FieldOrder({"cb", "DeviceName", "DeviceString", "StateFlags", "DeviceID", "DeviceKey"})
    public static final class DisplayDeviceW extends Structure {
        public int cb;
        public char[] DeviceName = new char[32];
        public char[] DeviceString = new char[128];
        public int StateFlags;
        public char[] DeviceID = new char[128];
        public char[] DeviceKey = new char[128];
    }

    /** D3DKMT_OPENADAPTERFROMGDIDISPLAYNAME */
    @Structure.FieldOrder({"DeviceName", "hAdapter", "luidLow", "luidHigh"})
    public static final class D3dkOpenAdapterFromGdiName extends Structure {
        public char[] DeviceName = new char[32];
        public int hAdapter;
        public int luidLow;
        public int luidHigh;
    }

    /** D3DKMT_CLOSEADAPTER */
    @Structure.FieldOrder({"hAdapter"})
    public static final class D3dkCloseAdapter extends Structure {
        public int hAdapter;
    }

    /** KMTQAITYPE_ADAPTERPERFDATA 的枚举值（实测确认，非猜测） */
    private static final int KMTQAITYPE_ADAPTERPERFDATA = 62;

    /** D3DKMT_ADAPTERINFO：适配器句柄 + LUID（用于与 PDH 的 GPU 实例对应） */
    @Structure.FieldOrder({"hAdapter", "luidLow", "luidHigh", "NumOfSources", "bPrecise"})
    public static final class D3dkAdapterInfo extends Structure {
        public int hAdapter;
        public int luidLow;
        public int luidHigh;
        public int NumOfSources;
        public int bPrecise;

        /** 老版 JNA 的 useMemory 是 protected，这里包一层公开入口 */
        public D3dkAdapterInfo at(Pointer p, int offset) { useMemory(p, offset); return this; }
    }

    /** D3DKMT_ADAPTER_PERFDATA：驱动上报的每适配器性能数据 */
    @Structure.FieldOrder({"PhysicalAdapterIndex", "MemoryFrequency", "MaxMemoryFrequency",
            "MaxMemoryFrequencyOC", "MemoryBandwidth", "PCIEBandwidth",
            "FanRPM", "Power", "Temperature", "PowerStateOverride"})
    public static final class D3dkPerfData extends Structure {
        public int PhysicalAdapterIndex;
        public long MemoryFrequency;
        public long MaxMemoryFrequency;
        public long MaxMemoryFrequencyOC;
        public long MemoryBandwidth;
        public long PCIEBandwidth;
        public int FanRPM;
        public int Power;
        public int Temperature;
        public byte PowerStateOverride;
    }

    /** D3DKMT_QUERYADAPTERINFO */
    @Structure.FieldOrder({"hAdapter", "Type", "pPrivateDriverData", "PrivateDriverDataSize"})
    public static final class D3dkQueryInfo extends Structure {
        public int hAdapter;
        public int Type;
        public Pointer pPrivateDriverData;
        public int PrivateDriverDataSize;
    }

    /** D3DKMT_ENUMADAPTERS2 */
    @Structure.FieldOrder({"NumAdapters", "pAdapters"})
    public static final class D3dkEnumAdapters extends Structure {
        public int NumAdapters;
        public Pointer pAdapters;
    }

    /** 已枚举的适配器句柄缓存（句柄在本次进程生命周期内有效） */
    private final java.util.List<Integer> d3dkAdapters = new java.util.ArrayList<Integer>();
    private volatile boolean d3dkEnumDone = false;

    /**
     * 枚举显示适配器句柄。
     *
     * D3DKMTEnumAdapters2 返回的 hAdapter 是内核句柄，
     * 之后每轮采样用 D3DKMTQueryAdapterInfo 逐个查询即可。
     * 枚举只需做一次，之后复用缓存。
     */
    private synchronized void ensureD3dkAdapters() {
        if (d3dkEnumDone) return;
        d3dkEnumDone = true;
        com.sun.jna.Memory buf = null;
        try {
            int max = 16;
            int stride = new D3dkAdapterInfo().size();
            buf = new com.sun.jna.Memory(max * stride);
            D3dkEnumAdapters ea = new D3dkEnumAdapters();
            ea.NumAdapters = max;
            ea.pAdapters = buf;
            ea.write();
            int st = Gdi32Api.INSTANCE.D3DKMTEnumAdapters2(ea.getPointer());
            if (st != 0) return;
            ea.read();
            int n = Math.min(ea.NumAdapters, max);
            for (int i = 0; i < n; i++) {
                D3dkAdapterInfo ai = new D3dkAdapterInfo().at(buf, i * stride);
                ai.read();
                if (ai.hAdapter != 0) d3dkAdapters.add(ai.hAdapter);
            }
        } catch (Throwable ignored) {
            // 老系统 / 受限环境枚举失败：后续查询自然取不到值，显示 "--"
        } finally {
            if (buf != null) { try { buf.close(); } catch (Throwable ignored) { } }
        }
    }

    // ------------------------------------------------------------------
    // GPU 占用率备用方案：D3DKMTQueryStatistics 节点运行时间（Win7 起可用）
    // ------------------------------------------------------------------
    private volatile boolean d3dkmtStatsInitDone = false;
    private volatile boolean d3dkmtStatsAvailable = false;
    private volatile int d3dkmtLuidLow = 0, d3dkmtLuidHigh = 0;
    private volatile long d3dkmtLastRunTime = -1;
    private volatile long d3dkmtLastSampleNs = 0;
    private volatile boolean d3dkmtQueryFailLogged = false;
    private volatile boolean d3dkmtSuccessLogged = false;

    private static String cstr(char[] a) {
        if (a == null) return "";
        int n = 0;
        while (n < a.length && a[n] != 0) n++;
        return new String(a, 0, n).trim();
    }

    /**
     * 初始化 D3DKMTQueryStatistics 所需的适配器 LUID。
     * 用 EnumDisplayDevicesW 取 \\.\DISPLAY1，再调用 D3DKMTOpenAdapterFromGdiDisplayName。
     * 该接口在 Win7/8/10/11 都存在，不依赖 Win8+ 的 D3DKMTEnumAdapters2。
     */
    private void ensureD3dkmtStatsAdapter() {
        if (d3dkmtStatsInitDone) return;
        d3dkmtStatsInitDone = true;
        try {
            for (int i = 0; i < 16; i++) {
                DisplayDeviceW dd = new DisplayDeviceW();
                dd.cb = dd.size();
                if (!User32WinApi.INSTANCE.EnumDisplayDevicesW(null, i, dd, 0)) break;
                dd.read();
                String name = cstr(dd.DeviceName);
                if (name.isEmpty()) continue;
                if ((dd.StateFlags & 0x1) == 0) continue;   // DISPLAY_DEVICE_ACTIVE
                D3dkOpenAdapterFromGdiName oa = new D3dkOpenAdapterFromGdiName();
                char[] ncs = name.toCharArray();
                System.arraycopy(ncs, 0, oa.DeviceName, 0, Math.min(ncs.length, 31));
                oa.write();
                int st = Gdi32Api.INSTANCE.D3DKMTOpenAdapterFromGdiDisplayName(oa.getPointer());
                if (st != 0) continue;
                oa.read();
                int h = oa.hAdapter, lo = oa.luidLow, hi = oa.luidHigh;
                try {
                    D3dkCloseAdapter ca = new D3dkCloseAdapter();
                    ca.hAdapter = h;
                    ca.write();
                    Gdi32Api.INSTANCE.D3DKMTCloseAdapter(ca.getPointer());
                } catch (Throwable ignored) { }
                if (lo != 0 || hi != 0) {
                    d3dkmtLuidLow = lo;
                    d3dkmtLuidHigh = hi;
                    d3dkmtStatsAvailable = true;
                    logStartupLine("D3DKMT stats adapter: " + name
                            + " luid=" + Integer.toHexString(lo) + ":" + Integer.toHexString(hi));
                    return;
                }
            }
            logStartupLine("D3DKMT stats: no active adapter found");
        } catch (Throwable t) {
            logStartupLine("D3DKMT stats init failed: " + t);
        }
    }

    /**
     * 读取 GPU 节点 0（通常是 3D 引擎）的累计运行时间并换算占用率。
     * RunningTime 单位为 100ns，两次采样差值 / 经过的 100ns 数 = 占用比例。
     * 首次调用只建立基线，返回 -1；后续调用返回 0~1，失败返回 -1。
     */
    private double queryGpuD3dkmtStats() {
        ensureD3dkmtStatsAdapter();
        if (!d3dkmtStatsAvailable) return -1;
        com.sun.jna.Memory buf = null;
        try {
            final int ptr = com.sun.jna.Native.POINTER_SIZE;
            buf = new com.sun.jna.Memory(1024);
            buf.clear();
            buf.setInt(0, 5);                    // D3DKMT_QUERYSTATISTICS_NODE
            buf.setInt(4, d3dkmtLuidLow);
            buf.setInt(8, d3dkmtLuidHigh);
            if (ptr == 8) buf.setLong(16, -1L);  // hProcess = GetCurrentProcess()
            else buf.setInt(12, -1);
            int st = Gdi32Api.INSTANCE.D3DKMTQueryStatistics(buf);
            if (st != 0) {
                if (!d3dkmtQueryFailLogged) {
                    d3dkmtQueryFailLogged = true;
                    logStartupLine("D3DKMT stats query failed: 0x" + Integer.toHexString(st));
                }
                return -1;
            }
            int qOff = ptr == 8 ? 24 : 16;
            long run = buf.getLong(qOff);
            long now = System.nanoTime();
            if (!d3dkmtSuccessLogged) {
                d3dkmtSuccessLogged = true;
                logStartupLine("D3DKMT stats runningTime=" + run);
            }
            double util = -1;
            if (d3dkmtLastRunTime >= 0 && d3dkmtLastSampleNs > 0) {
                long dtNs = now - d3dkmtLastSampleNs;
                long dr = run - d3dkmtLastRunTime;
                if (dtNs > 100_000_000L && dr >= 0) {
                    util = dr / (dtNs / 100.0);
                    if (util < 0) util = 0;
                    if (util > 1) util = 1;
                }
            }
            d3dkmtLastRunTime = run;
            d3dkmtLastSampleNs = now;
            return util;
        } catch (Throwable t) {
            if (!d3dkmtQueryFailLogged) {
                d3dkmtQueryFailLogged = true;
                logStartupLine("D3DKMT stats query error: " + t);
            }
            return -1;
        } finally {
            if (buf != null) { try { buf.close(); } catch (Throwable ignored) { } }
        }
    }

    private GpuResult gpuResultFromD3dkmtStats() {
        double u = queryGpuD3dkmtStats();
        if (u < 0) return null;
        GpuResult g = new GpuResult();
        g.name = gpuNameText;
        g.load = u;
        return g;
    }

    /**
     * 读取 GPU 传感器（温度 / 风扇转速 / 显存频率）。
     *
     * 单位换算（依据微软 D3DKMT_ADAPTER_PERFDATA 文档）：
     * - Temperature：以 0.1°C 为单位，1 = 0.1°C  → 除以 10
     * - FanRPM：直接是 rpm
     * - Power：以 0.1% 为单位（相对适配器功耗上限）
     * - MemoryFrequency：Hz → 除以 1e6 得 MHz
     *
     * 驱动不支持时返回 0（而非负数），上层据此判定"读不到"，显示 "--"，
     * 绝不用估算值充数。
     */
    private void queryGpuSensorsD3dk() {
        // D3DKMTEnumAdapters2 / KMTQAITYPE_ADAPTERPERFDATA 从 Windows 8 (WDDM 1.2) 起提供，
        // Windows 7 的 gdi32 没有这些导出，直接跳过（温度/风扇显示 "--"）。
        if (!isWindows8OrLater()) return;
        ensureD3dkAdapters();
        if (d3dkAdapters.isEmpty()) return;
        for (int h : d3dkAdapters) {
            try {
                D3dkPerfData perf = new D3dkPerfData();
                D3dkQueryInfo q = new D3dkQueryInfo();
                q.hAdapter = h;
                q.Type = KMTQAITYPE_ADAPTERPERFDATA;
                q.pPrivateDriverData = perf.getPointer();
                q.PrivateDriverDataSize = perf.size();
                q.write();
                int st = Gdi32Api.INSTANCE.D3DKMTQueryAdapterInfo(q.getPointer());
                if (st != 0) continue;
                perf.read();
                // 温度：0.1°C 单位；驱动未上报时为 0
                if (perf.Temperature > 0 && perf.Temperature < 2000) {
                    gpuTempC = perf.Temperature / 10.0;
                }
                if (perf.FanRPM > 0) {
                    gpuFanRpm = perf.FanRPM;
                }
                if (perf.MemoryFrequency > 0) {
                    gpuMemClockMHz = (int) (perf.MemoryFrequency / 1000000L);
                }
            } catch (Throwable ignored) { }
        }
    }

    // ------------------------------------------------------------------
    // GPU 温度厂商兜底：AMD ADL（Win7 起可用）与 Intel IGCL（ControlLib.dll）
    // ------------------------------------------------------------------
    private interface AdlMallocCallback extends com.sun.jna.Callback {
        Pointer invoke(int size);
    }

    private static final java.util.List<com.sun.jna.Memory> ADL_KEEP = new java.util.ArrayList<>();
    private static final AdlMallocCallback ADL_MALLOC = size -> {
        com.sun.jna.Memory m = new com.sun.jna.Memory(Math.max(1, size));
        synchronized (ADL_KEEP) { ADL_KEEP.add(m); }
        return m;
    };

    private interface AdlApi extends Library {
        int ADL2_Main_Control_Create(AdlMallocCallback callback, int enumConnectedAdapters,
                                     PointerByReference context);
        int ADL2_Main_Control_Destroy(Pointer context);
        int ADL2_Adapter_NumberOfAdapters_Get(Pointer context,
                                              com.sun.jna.ptr.IntByReference numAdapters);
        int ADL2_Overdrive5_Temperature_Get(Pointer context, int adapterIndex,
                                            int thermalControllerIndex, Pointer lpTemperature);
        int ADL2_Overdrive6_Temperature_Get(Pointer context, int adapterIndex,
                                            com.sun.jna.ptr.IntByReference lpTemperature);
    }

    private AdlApi adlApi;
    private boolean adlInitTried = false;
    private Pointer adlContext = null;
    private int adlAdapterCount = 0;
    private boolean adlTempLogged = false;
    private boolean adlFailLogged = false;

    private synchronized AdlApi getAdlApi() {
        if (adlApi == null) {
            String sysRoot = System.getenv("SystemRoot");
            if (sysRoot == null || sysRoot.isEmpty()) sysRoot = "C:\\Windows";
            String[] libs = {"atiadlxx", sysRoot + "\\System32\\atiadlxx.dll", "atiadlxy"};
            for (String lib : libs) {
                try {
                    adlApi = Native.load(lib, AdlApi.class);
                    if (adlApi != null) break;
                } catch (Throwable ignored) { }
            }
        }
        return adlApi;
    }

    private void logAdlFail(String msg) {
        if (!adlFailLogged) {
            adlFailLogged = true;
            logStartupLine(msg);
        }
    }

    private synchronized boolean ensureAdl() {
        if (adlInitTried) return adlContext != null;
        adlInitTried = true;
        AdlApi api = getAdlApi();
        if (api == null) {
            logAdlFail("ADL library not found");
            return false;
        }
        try {
            PointerByReference ref = new PointerByReference();
            int st = api.ADL2_Main_Control_Create(ADL_MALLOC, 1, ref);
            if (st != 0 || ref.getValue() == null) {
                logAdlFail("ADL init status=" + st);
                return false;
            }
            adlContext = ref.getValue();
            try {
                com.sun.jna.ptr.IntByReference n = new com.sun.jna.ptr.IntByReference(0);
                if (api.ADL2_Adapter_NumberOfAdapters_Get(adlContext, n) == 0 && n.getValue() > 0) {
                    adlAdapterCount = n.getValue();
                }
            } catch (Throwable ignored) { }
            if (adlAdapterCount <= 0) adlAdapterCount = 4;
            logStartupLine("ADL ready adapters=" + adlAdapterCount);
            return true;
        } catch (Throwable t) {
            logAdlFail("ADL init error: " + t);
            return false;
        }
    }

    private static double normalizeAdlTemp(int raw) {
        if (raw <= 0) return -1;
        double t = raw >= 1000 ? raw / 1000.0 : raw;   // 多数返回 1/1000 °C
        return (t >= 10 && t <= 130) ? t : -1;
    }

    private void queryGpuSensorsAdl() {
        String model = gpuModel == null ? "" : gpuModel.toLowerCase();
        boolean isAmd = model.contains("amd") || model.contains("radeon")
                || model.contains("ati ") || model.startsWith("ati");
        if (!isAmd || gpuTempC > 0) return;
        if (!ensureAdl()) return;
        AdlApi api = adlApi;
        Pointer ctx = adlContext;
        if (api == null || ctx == null) return;
        int count = Math.max(1, adlAdapterCount);
        for (int i = 0; i < count; i++) {
            double t = -1;
            try {
                com.sun.jna.ptr.IntByReference temp = new com.sun.jna.ptr.IntByReference(0);
                if (api.ADL2_Overdrive6_Temperature_Get(ctx, i, temp) == 0) {
                    t = normalizeAdlTemp(temp.getValue());
                }
            } catch (Throwable ignored) { }
            if (t <= 0) {
                com.sun.jna.Memory m = null;
                try {
                    m = new com.sun.jna.Memory(8);
                    m.clear();
                    m.setInt(0, 8);   // sizeof(ADLTemperature)
                    m.setInt(4, 0);
                    if (api.ADL2_Overdrive5_Temperature_Get(ctx, i, 0, m) == 0) {
                        t = normalizeAdlTemp(m.getInt(4));
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (m != null) { try { m.close(); } catch (Throwable ignored) { } }
                }
            }
            if (t > 0) {
                gpuTempC = t;
                if (!adlTempLogged) {
                    adlTempLogged = true;
                    logStartupLine("ADL GPU temp=" + fmt("%.1f", t) + " C adapter=" + i);
                }
                return;
            }
        }
        logAdlFail("ADL temperature unavailable");
    }

    // ---- Intel IGCL（ControlLib.dll） ----
    @Structure.FieldOrder({"Data1", "Data2", "Data3", "Data4"})
    public static final class CtlApplicationId extends Structure {
        public int Data1;
        public short Data2;
        public short Data3;
        public byte[] Data4 = new byte[8];
    }

    @Structure.FieldOrder({"Size", "Version", "AppVersion", "flags", "SupportedVersion", "ApplicationUID"})
    public static final class CtlInitArgs extends Structure {
        public int Size;
        public byte Version;
        public int AppVersion;
        public int flags;
        public int SupportedVersion;
        public CtlApplicationId ApplicationUID = new CtlApplicationId();
    }

    @Structure.FieldOrder({"Size", "Version", "type", "maxTemperature"})
    public static final class CtlTempProperties extends Structure {
        public int Size;
        public byte Version;
        public int type;
        public double maxTemperature;
    }

    private interface IgclApi extends Library {
        int ctlInit(CtlInitArgs pInitDesc, PointerByReference phAPIHandle);
        int ctlClose(Pointer hAPIHandle);
        int ctlEnumerateDevices(Pointer hAPIHandle, com.sun.jna.ptr.IntByReference pCount, Pointer phDevices);
        int ctlEnumTemperatureSensors(Pointer hDAhandle, com.sun.jna.ptr.IntByReference pCount, Pointer phTemperature);
        int ctlTemperatureGetProperties(Pointer hTemperature, CtlTempProperties pProperties);
        int ctlTemperatureGetState(Pointer hTemperature, com.sun.jna.ptr.DoubleByReference pTemperature);
    }

    private IgclApi igclApi;
    private Pointer igclHandle = null;
    private Pointer igclSensorHandle = null;
    private boolean igclInitTried = false;
    private boolean igclTempLogged = false;
    private boolean igclFailLogged = false;

    private synchronized IgclApi getIgclApi() {
        if (igclApi == null) {
            String sysRoot = System.getenv("SystemRoot");
            if (sysRoot == null || sysRoot.isEmpty()) sysRoot = "C:\\Windows";
            String[] libs = {"ControlLib", sysRoot + "\\System32\\ControlLib.dll",
                    "ControlLib32", sysRoot + "\\System32\\ControlLib32.dll"};
            for (String lib : libs) {
                try {
                    igclApi = Native.load(lib, IgclApi.class);
                    if (igclApi != null) break;
                } catch (Throwable ignored) { }
            }
        }
        return igclApi;
    }

    private void logIgclFail(String msg) {
        if (!igclFailLogged) {
            igclFailLogged = true;
            logStartupLine(msg);
        }
    }

    private synchronized boolean ensureIgcl() {
        if (igclInitTried) return igclHandle != null;
        igclInitTried = true;
        IgclApi api = getIgclApi();
        if (api == null) {
            logIgclFail("IGCL ControlLib not found");
            return false;
        }
        try {
            CtlInitArgs args = new CtlInitArgs();
            args.Size = args.size();
            args.Version = 0;
            args.AppVersion = (1 << 16) | 1;
            args.flags = 0;
            PointerByReference ref = new PointerByReference();
            int st = api.ctlInit(args, ref);
            if (st != 0 || ref.getValue() == null) {
                logIgclFail("IGCL init status=0x" + Integer.toHexString(st));
                return false;
            }
            igclHandle = ref.getValue();
            logStartupLine("IGCL ready");
            return true;
        } catch (Throwable t) {
            logIgclFail("IGCL init error: " + t);
            return false;
        }
    }

    private static double readIgclTemp(IgclApi api, Pointer sensor) {
        try {
            com.sun.jna.ptr.DoubleByReference ref = new com.sun.jna.ptr.DoubleByReference(0);
            if (api.ctlTemperatureGetState(sensor, ref) == 0) {
                double t = ref.getValue();
                if (t >= 10 && t <= 130) return t;
            }
        } catch (Throwable ignored) { }
        return -1;
    }

    private void applyIgclTemp(double t) {
        if (t <= 0 || t >= 150) return;
        gpuTempC = t;
        if (!igclTempLogged) {
            igclTempLogged = true;
            logStartupLine("IGCL GPU temp=" + fmt("%.1f", t) + " C");
        }
    }

    private void queryGpuSensorsIgcl() {
        String model = gpuModel == null ? "" : gpuModel.toLowerCase();
        if (!model.contains("intel") || gpuTempC > 0) return;
        if (!ensureIgcl()) return;
        IgclApi api = igclApi;
        Pointer h = igclHandle;
        if (api == null || h == null) return;
        try {
            if (igclSensorHandle != null) {
                double t = readIgclTemp(api, igclSensorHandle);
                if (t > 0) { applyIgclTemp(t); return; }
                igclSensorHandle = null;
            }
            com.sun.jna.ptr.IntByReference dc = new com.sun.jna.ptr.IntByReference(0);
            if (api.ctlEnumerateDevices(h, dc, null) != 0 || dc.getValue() <= 0) {
                logIgclFail("IGCL no devices");
                return;
            }
            int nDev = dc.getValue();
            com.sun.jna.Memory devs = new com.sun.jna.Memory((long) nDev * com.sun.jna.Native.POINTER_SIZE);
            try {
                dc.setValue(nDev);
                if (api.ctlEnumerateDevices(h, dc, devs) != 0) {
                    logIgclFail("IGCL enum devices failed");
                    return;
                }
                int actual = Math.min(nDev, dc.getValue());
                double best = -1;
                int bestType = -1;
                Pointer bestHandle = null;
                for (int i = 0; i < actual; i++) {
                    Pointer dev = devs.getPointer((long) i * com.sun.jna.Native.POINTER_SIZE);
                    if (dev == null) continue;
                    com.sun.jna.ptr.IntByReference sc = new com.sun.jna.ptr.IntByReference(0);
                    if (api.ctlEnumTemperatureSensors(dev, sc, null) != 0 || sc.getValue() <= 0) continue;
                    int nSensors = sc.getValue();
                    com.sun.jna.Memory sensors = new com.sun.jna.Memory((long) nSensors * com.sun.jna.Native.POINTER_SIZE);
                    try {
                        sc.setValue(nSensors);
                        if (api.ctlEnumTemperatureSensors(dev, sc, sensors) != 0) continue;
                        int sa = Math.min(nSensors, sc.getValue());
                        for (int j = 0; j < sa; j++) {
                            Pointer sensor = sensors.getPointer((long) j * com.sun.jna.Native.POINTER_SIZE);
                            if (sensor == null) continue;
                            int stype = -1;
                            try {
                                CtlTempProperties p = new CtlTempProperties();
                                p.Size = p.size();
                                p.Version = 0;
                                if (api.ctlTemperatureGetProperties(sensor, p) == 0) {
                                    p.read();
                                    stype = p.type;
                                }
                            } catch (Throwable ignored) { }
                            double t = readIgclTemp(api, sensor);
                            if (t <= 0) continue;
                            boolean better = best < 0
                                    || (stype == 1 && bestType != 1)
                                    || (stype == 0 && bestType > 0);
                            if (better) {
                                best = t;
                                bestType = stype;
                                bestHandle = sensor;
                            }
                        }
                    } finally {
                        try { sensors.close(); } catch (Throwable ignored) { }
                    }
                }
                if (best > 0 && bestHandle != null) {
                    igclSensorHandle = bestHandle;
                    applyIgclTemp(best);
                } else {
                    logIgclFail("IGCL temperature unavailable");
                }
            } finally {
                try { devs.close(); } catch (Throwable ignored) { }
            }
        } catch (Throwable t) {
            logIgclFail("IGCL query error: " + t);
        }
    }

    /**
     * 传感器读数指纹：用于判断读数是否变化，进而决定要不要重绘。
     * 只取一位小数即可，避免浮点抖动导致每轮都触发重绘。
     */
    private String sensorSignature() {
        return String.valueOf(Math.round(gpuTempC * 10)) + "|"
                + gpuFanRpm + "|" + gpuFanPct + "|" + Math.round(gpuPowerW * 10) + "|"
                + Math.round(gpuClockMHz) + "|" + gpuMemClockMHz;
    }

    // ------------------------------------------------------------------
    // 传感器显示格式化（读不到一律显示 "--"，绝不用估算值充数）
    // ------------------------------------------------------------------

    /** 是否为 Intel 核显（HD / UHD / Iris / GMA / Intel Graphics 等集成显卡） */
    private boolean isIntelIntegratedGraphics() {
        String model = gpuModel == null ? "" : gpuModel.toLowerCase(java.util.Locale.ROOT);
        if (!model.contains("intel")) return false;
        if (model.contains("arc")) return false;   // Arc 独显不按核显处理
        return model.contains("hd graphics") || model.contains("uhd graphics")
                || model.contains("iris") || model.contains("gma")
                || model.contains("hd family") || model.contains("intel(r) graphics")
                || model.contains("intel graphics");
    }

    /** GPU 温度文本，如 "42 °C"；读不到返回 "--" */
    private String gpuTempText() {
        return gpuTempC > 0 ? fmt("%.0f °C", gpuTempC) : "--";
    }

    /**
     * GPU 风扇转速文本。
     * D3DKMT 给的是真实 rpm（跨厂商可用），nvidia-smi 给的是百分比。
     * 优先用 rpm——百分比没有绝对意义，rpm 才能和其他工具横向比较。
     */
    private String gpuFanText() {
        if (gpuFanRpm > 0) return gpuFanRpm + " rpm";
        if (gpuFanPct >= 0) return fmt("%.0f%%", gpuFanPct);
        return "--";
    }

    /** GPU 功耗文本（W）；只有 nvidia-smi 能给绝对瓦特数 */
    private String gpuPowerText() {
        return gpuPowerW >= 0 ? fmt("%.1f W", gpuPowerW) : "--";
    }

    /** 是否拿到了任何一项 GPU 传感器读数 */
    private boolean hasGpuSensors() {
        return gpuTempC > 0 || gpuFanRpm > 0 || gpuFanPct >= 0
                || gpuPowerW >= 0 || gpuClockMHz > 0 || gpuMemClockMHz > 0;
    }

    /**
     * nvidia-smi 补充采集：功耗（W）与核心频率（MHz）。
     *
     * D3DKMT 的 Power 字段是「相对适配器功耗上限的百分比」，不是瓦特；
     * 想显示真实瓦特数只有 nvidia-smi 能给。这两个值在 NVIDIA 上是独有的，
     * AMD / Intel 显卡没有对应命令，因此只作为补充，缺失时显示 "--"。
     *
     * nvidia-smi 是外部进程，2 秒一次太重（每秒 spawn 进程会拖慢界面），
     * 因此这里节流到 5 秒一次；温度/风扇走 D3DKMT，不受此节流影响。
     */
    private long nvidiaSensorAt = 0;

    private void queryNvidiaSensors() {
        String model = gpuModel == null ? "" : gpuModel.toLowerCase();
        boolean isNvidia = model.contains("nvidia") || model.contains("geforce")
                || model.contains("quadro") || model.contains("tesla");
        if (!isNvidia) return;
        long now = System.currentTimeMillis();
        if (now - nvidiaSensorAt < 10000) return;
        nvidiaSensorAt = now;
        String out = execNvidiaSmi(new String[]{
                "--query-gpu=power.draw,clocks.current.graphics,fan.speed,temperature.gpu",
                "--format=csv,noheader,nounits"
        }, 4000);
        if (out == null) return;
        String line = null;
        for (String ln : out.split("\n")) {
            if (ln.trim().isEmpty()) continue;
            line = ln;
            break;
        }
        if (line == null) return;
        String[] a = line.split(",");
        if (a.length < 2) return;
        try {
            double pw = Double.parseDouble(a[0].trim());
            if (pw >= 0) gpuPowerW = pw;
            double clk = Double.parseDouble(a[1].trim());
            if (clk > 0) gpuClockMHz = clk;
            if (a.length >= 3) {
                // 风扇百分比：仅在 D3DKMT 拿不到 rpm 时作为备用显示
                double fan = Double.parseDouble(a[2].trim().replace("%", ""));
                if (fan >= 0) gpuFanPct = fan;
            }
            if (a.length >= 4) {
                double temp = Double.parseDouble(a[3].trim());
                if (temp > 0 && temp < 200) gpuTempC = temp;
            }
        } catch (Exception ignored) { }
    }

    /**
     * 执行 nvidia-smi：Win7 时代驱动常把 NVSMI 装在 System32 或 Program Files 下，
     * 不一定在 PATH 中，这里依次尝试多个常见位置。
     */
    private static String execNvidiaSmi(String[] args, int timeoutMs) {
        String sysRoot = System.getenv("SystemRoot");
        if (sysRoot == null || sysRoot.isEmpty()) sysRoot = "C:\\Windows";
        String[] exes = {
                "nvidia-smi",
                sysRoot + "\\System32\\nvidia-smi.exe",
                "C:\\Program Files\\NVIDIA Corporation\\NVSMI\\nvidia-smi.exe",
                "C:\\Program Files\\NVIDIA Corporation\\NVSMI\\nvidia-smi"
        };
        for (String exe : exes) {
            if (exe == null || exe.isEmpty()) continue;
            String[] cmd = new String[args.length + 1];
            cmd[0] = exe;
            System.arraycopy(args, 0, cmd, 1, args.length);
            String out = execOutput(cmd, timeoutMs);
            if (out != null && !out.trim().isEmpty()) return out;
        }
        return null;
    }

    private GpuResult queryNvidia() {
        String out = execNvidiaSmi(new String[]{
                "--query-gpu=name,utilization.gpu,memory.used,memory.total",
                "--format=csv,noheader,nounits"
        }, 6000);
        if (out == null) return null;
        String line = null;
        for (String ln : out.split("\n")) {
            if (ln.trim().isEmpty()) continue;
            line = ln;
            break;
        }
        if (line == null) return null;
        String[] a = line.split(",");
        if (a.length < 4) return null;
        try {
            GpuResult g = new GpuResult();
            g.name = a[0].trim();
            g.load = Double.parseDouble(a[1].replace("%", "").trim()) / 100.0;
            long used = (long) (Double.parseDouble(a[2].trim()) * 1048576L);
            long total = (long) (Double.parseDouble(a[3].trim()) * 1048576L);
            if (total > 0) { g.memTotal = total; g.memFree = Math.max(0, total - used); }
            return g;
        } catch (Exception e) {
            return null;
        }
    }

    private GpuResult queryTypeperf() {
        if (!isWindows() || !supportsGpuEngineCounters()) return null;
        // 安全执行：合并 stderr、限时、显式关闭流
        long t0 = System.currentTimeMillis();
        String out = execOutput(new String[]{
                "typeperf", "\\GPU Engine(*)\\Utilization Percentage", "-sc", "1"
        }, 6000);
        long cost = System.currentTimeMillis() - t0;
        gpuCollectMs = cost;
        adaptGpuInterval(cost);
        if (out == null) return null;
        java.util.List<String> allLines = java.util.Arrays.asList(out.split("\n"));
        String header = null;
        String data = null;
        for (String line : allLines) {
            if (header == null) {
                if (line.contains("luid_")) header = line;
                continue;
            }
            java.util.List<String> v = splitCsvLine(line);
            if (v.size() > 1) {
                try { parseLocaleNumber(v.get(1).trim().replace("\"", "")); data = line; }
                catch (NumberFormatException ignored) { }
            }
        }
        if (header == null || data == null) return null;
        {
            java.util.List<String> cols = splitCsvLine(header);
            java.util.List<String> vals = splitCsvLine(data);            // Win11 的 GPU Engine 实例名是三段 luid（luid_<适配器>_<设备>_<子设备>），
            // Win10 只有两段。若只匹配前两段，Win11 上不同显卡的前缀可能相同，
            // 会把多张卡的负载错误合并到一起。
            java.util.regex.Pattern pLuid = java.util.regex.Pattern.compile(
                    "luid_(0x[0-9A-Fa-f]+_0x[0-9A-Fa-f]+(?:_0x[0-9A-Fa-f]+)?)");
            java.util.regex.Pattern pType = java.util.regex.Pattern.compile(
                    "engtype_([A-Za-z0-9_]+)");
            java.util.Map<String, Double> byType = new java.util.HashMap<>();
            java.util.Set<String> luids = new java.util.HashSet<>();
            int n = Math.min(cols.size(), vals.size());
            for (int i = 1; i < n; i++) {
                java.util.regex.Matcher ml = pLuid.matcher(cols.get(i));
                java.util.regex.Matcher mt = pType.matcher(cols.get(i));
                if (!ml.find() || !mt.find()) continue;
                String luid = ml.group(1).toLowerCase();
                String type = mt.group(1);
                luids.add(luid);
                double v;
                try { v = parseLocaleNumber(vals.get(i).trim().replace("\"", "")); }
                catch (NumberFormatException e) { continue; }
                String key = luid + "|" + type;
                Double prev = byType.get(key);
                byType.put(key, (prev == null ? 0.0 : prev) + v);
            }
            double best = bestGpuLoad(byType, luids);
            if (best < 0) return null;
            GpuResult g = new GpuResult();
            g.name = gpuNameText;
            g.load = best;
            return g;
        }
    }

    // ------------------------------------------------------------------
    // 系统数据
    // ------------------------------------------------------------------
    private void initMXBean() {
        osBean = ManagementFactory.getOperatingSystemMXBean();
        try {
            Class<?> c = Class.forName("com.sun.management.OperatingSystemMXBean");
            mTotalMem = c.getMethod("getTotalPhysicalMemorySize");
            mFreeMem = c.getMethod("getFreePhysicalMemorySize");
            mCpuLoad = c.getMethod("getSystemCpuLoad");
        } catch (Exception e) {
            mTotalMem = mFreeMem = mCpuLoad = null;
        }
    }

    /**
     * CPU 利用率（0~1）：原生 kernel32!GetSystemTimes 优先。
     *
     * 两次采样的 (total-idle)/total 即利用率，不启子进程、不依赖 Perflib，
     * 也不依赖 com.sun.management 模块（精简运行时缺 jdk.management 时 MXBean 会失效）。
     * 首帧或原生调用失败时回退 MXBean，保证第一帧就有数据。
     */
    private long prevIdle = -1, prevKernel = -1, prevUser = -1;

    private double cpuLoad() {
        if (isWindows()) {
            // native 内存不受堆压力约束，靠 Cleaner 回收。
            // 本方法每秒调用一次，三个缓冲区都必须显式释放。
            com.sun.jna.Memory idle = null, kernel = null, user = null;
            try {
                idle = new com.sun.jna.Memory(8);
                kernel = new com.sun.jna.Memory(8);
                user = new com.sun.jna.Memory(8);
                if (Kernel32Api.INSTANCE.GetSystemTimes(idle, kernel, user)) {
                    long i = idle.getLong(0), k = kernel.getLong(0), u = user.getLong(0);
                    double load = -1;
                    if (prevIdle >= 0) {
                        long dIdle = i - prevIdle, dTotal = (k - prevKernel) + (u - prevUser);
                        if (dTotal > 0) load = 1.0 - dIdle / (double) dTotal;
                    }
                    prevIdle = i; prevKernel = k; prevUser = u;
                    if (load >= 0 && load <= 1) return load;
                }
            } catch (Throwable ignored) {
            } finally {
                if (idle != null) { try { idle.close(); } catch (Throwable ignored) { } }
                if (kernel != null) { try { kernel.close(); } catch (Throwable ignored) { } }
                if (user != null) { try { user.close(); } catch (Throwable ignored) { } }
            }
        }
        if (mCpuLoad != null && osBean != null) {
            try {
                double v = ((Number) mCpuLoad.invoke(osBean)).doubleValue();
                if (!Double.isNaN(v) && v >= 0) return Math.min(v, 1.0);
            } catch (Exception ignored) { }
        }
        return -1;
    }

    /**
     * 原生内存状态：kernel32!GlobalMemoryStatusEx（优先于 MXBean）。
     * MEMORYSTATUSEX：dwLength(0,4) dwMemoryLoad(4,4) ullTotalPhys(8,8) ullAvailPhys(16,8)
     * 注意结构体尺寸随指针宽度变化：x64 = 64 字节，x86 = 56 字节，
     * dwLength 必须填对，否则 API 直接失败。
     * @return {总物理内存, 可用物理内存}，失败返回 null
     */
    private long[] memStatusNative() {
        if (!isWindows()) return null;
        // native 内存不受堆压力约束，靠 Cleaner 回收。
        // 本方法每秒被 totalMemory/freeMemory 调用，必须显式释放。
        com.sun.jna.Memory buf = null;
        try {
            int len = com.sun.jna.Native.POINTER_SIZE == 8 ? 64 : 56;
            buf = new com.sun.jna.Memory(len);
            buf.clear();
            buf.setInt(0, len);   // dwLength
            if (!Kernel32Api.INSTANCE.GlobalMemoryStatusEx(buf)) return null;
            return new long[]{buf.getLong(8), buf.getLong(16)};
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (buf != null) { try { buf.close(); } catch (Throwable ignored) { } }
        }
    }

    private long totalMemory() {
        long[] ms = memStatusNative();
        if (ms != null && ms[0] > 0) return ms[0];
        if (mTotalMem != null && osBean != null) {
            try { return (Long) mTotalMem.invoke(osBean); } catch (Exception ignored) { }
        }
        return ms == null ? 0 : ms[0];
    }

    private long freeMemory() {
        long[] ms = memStatusNative();
        if (ms != null) return ms[1];
        if (mFreeMem != null && osBean != null) {
            try { return (Long) mFreeMem.invoke(osBean); } catch (Exception ignored) { }
        }
        return 0;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    /**
     * Windows 构建号（Win7=7601 / Win8=9200 / Win8.1=9600 / Win10·11=10240+），未知返回 0。
     *
     * 优先读注册表 CurrentBuildNumber（JNA 直读，无子进程）；读取失败时按 os.version 兜底。
     * Windows 7 上没有 CurrentMajorVersionNumber 等新值，因此统一以构建号判断功能可用性，
     * 避免在 Win7 上调用 Win10+ 专属 API 导致异常或界面异常。
     */
    private static volatile int winBuildCache = -1;

    private static int windowsBuild() {
        int b = winBuildCache;
        if (b >= 0) return b;
        b = 0;
        try {
            String s = regStringViaJna("HKLM\\SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion",
                    "CurrentBuildNumber");
            if (s != null && !s.trim().isEmpty()) b = Integer.parseInt(s.trim());
        } catch (Throwable ignored) { }
        if (b <= 0) {
            try {
                String v = System.getProperty("os.version", "");
                if (v.startsWith("6.1")) b = 7601;       // Windows 7
                else if (v.startsWith("6.2")) b = 9200;  // Windows 8
                else if (v.startsWith("6.3")) b = 9600;  // Windows 8.1
                else if (v.startsWith("10.")) b = 10240; // Windows 10 / 11
            } catch (Throwable ignored) { }
        }
        winBuildCache = b;
        return b;
    }

    /** 是否 Windows 7（6.1 / build 7601 及以下） */
    private static boolean isWindows7() {
        int b = windowsBuild();
        return b > 0 && b < 9200;
    }

    /** Windows 8 及以上（D3DKMTEnumAdapters2 / ADAPTER_PERFDATA 从 Win8 起可用） */
    private static boolean isWindows8OrLater() {
        return windowsBuild() >= 9200;
    }

    /** Windows 10 及以上（DWM 深色标题栏 / 系统深浅色开关从 Win10 起提供） */
    private static boolean isWindows10OrLater() {
        return windowsBuild() >= 10240;
    }

    /** \GPU Engine(*) 计数器从 Windows 10 1709 (build 16299) 开始提供，Win7/8 没有 */
    private static boolean supportsGpuEngineCounters() {
        return windowsBuild() >= 16299;
    }

    private long[] readNetCounters() {
        if (!isWindows()) { netRateMode = false; return linuxNet(); }
        // 常驻 PDH / typeperf 已在后台持续更新 netRecv/netSent，这里无需再取数。
        // 只有常驻采集不可用（进程启动失败）时，才退回一次性 netstat 兜底。
        if (netRateMode && (netProcess != null || netPdhActive)) return null;
        netRateMode = false;
        return windowsNetNetstat();
    }

    /**
     * Windows 网络速率采集（主方案）。
     *
     * 为什么不用 netstat -e：它给的是「累计字节数」，必须自己做差值换算速率。
     * 而累计计数器在网卡重连、接口禁用/启用、VPN 切换、网卡驱动重置后会归零，
     * 此时差值为负，旧实现用 Math.max(0, ..) 抹成 0，表现为「上下行一直是 0 / 不显示」。
     * 这正是 Win11 用户反馈「网络上下行不显示」的主要原因。
     *
     * 改用 typeperf 的 \Network Interface(*) 计数器：它直接输出「每秒速率」，
     * 无累计值、无差值、无回绕问题，且与本程序 GPU/线程采集用的是同一套机制。
     *
     * 注意：typeperf 输出里的中文提示会因默认字符集是 UTF-8 而变成乱码，
     * 但我们只匹配英文计数器名（Bytes Received/sec / Bytes Sent/sec）与纯数字，
     * 不依赖任何中文标签，因此不受影响。
     */
    /**
     * 常驻 typeperf 采集网络速率。
     *
     * 为什么常驻而不是每次重启进程：实测 typeperf 每次启动有约 1.2 秒的固定初始化开销
     * （与采样间隔无关），而本程序刷新周期是 1 秒，每次重启会持续堆积进程。
     * 常驻模式（-si 1）启动一次后，每个采样点只需读一行文本，几乎零开销——
     * 与本程序 CPU 实时主频监控用的是同一套模式。
     */
    /** 原生 PDH 网络采集是否已启动（与 typeperf 的 netProcess 二选一） */
    private volatile boolean netPdhActive = false;

    private void startNetMonitor() {
        if (!isWindows()) return;
        // 首选 pdh.dll 直读：\Network Interface(*) 计数器 Win7 就有，英文计数器路径
        // 免疫系统本地化，也不启外部进程；失败才降级到 typeperf / netstat。
        if (startPdhNetMonitor()) return;
        Thread th = new Thread(() -> {
            Process p = null;
            try {
                p = Runtime.getRuntime().exec(new String[]{
                        "typeperf",
                        "\\Network Interface(*)\\Bytes Received/sec",
                        "\\Network Interface(*)\\Bytes Sent/sec",
                        "-si", "1"
                });
                track(p);
                netProcess = p;
                BufferedReader r = new BufferedReader(
                        new InputStreamReader(p.getInputStream(), "UTF-8"));
                java.util.List<String> cols = null;
                java.util.List<Integer> recvCols = new java.util.ArrayList<>();
                java.util.List<Integer> sentCols = new java.util.ArrayList<>();
                String line;
                while ((line = r.readLine()) != null) {
                    if (cols == null) {
                        if (line.contains("Network Interface")) {
                            cols = splitCsvLine(line);
                            // 按列名精确归类（两个计数器的列会混在一起，不能顺序扫）
                            for (int i = 0; i < cols.size(); i++) {
                                String c = cols.get(i);
                                if (c.contains("Bytes Received")) recvCols.add(i);
                                else if (c.contains("Bytes Sent")) sentCols.add(i);
                            }
                        }
                        continue;
                    }
                    java.util.List<String> vals = splitCsvLine(line);
                    if (vals.size() != cols.size() || cols.size() < 2) continue;

                    double recv = 0, sent = 0;
                    for (int i : recvCols) {
                        if (i >= vals.size()) continue;
                        try { recv += parseLocaleNumber(vals.get(i).trim().replace("\"", "")); }
                        catch (Exception ignored) { }
                    }
                    for (int i : sentCols) {
                        if (i >= vals.size()) continue;
                        try { sent += parseLocaleNumber(vals.get(i).trim().replace("\"", "")); }
                        catch (Exception ignored) { }
                    }
                    if (recvCols.isEmpty() && sentCols.isEmpty()) continue;

                    long r2 = (long) recv, s2 = (long) sent;
                    if (r2 < 0 || s2 < 0) continue;
                    netRateMode = true;
                    netRecvRate = r2;
                    netSentRate = s2;
                    netRecv = fmtRate(r2);
                    netSent = fmtRate(s2);
                    requestRepaint();
                }
            } catch (Exception ignored) {
            } finally {
                if (p != null) { try { p.destroy(); } catch (Exception ignored) { } }
                netProcess = null;
            }
        });
        th.setDaemon(true);
        th.start();
    }

    /**
     * 首选网络速率采集：pdh.dll 直读 \Network Interface(*)\Bytes Received/Sent/sec。
     * 使用 PdhAddEnglishCounterW 强制英文计数器路径，免疫中英文系统本地化；
     * Windows 7 起即提供该计数器，不启动 typeperf 子进程。
     * 返回 true 表示采集线程已启动；false 表示需降级到 typeperf / netstat。
     */
    private boolean startPdhNetMonitor() {
        try {
            com.sun.jna.ptr.PointerByReference q = new com.sun.jna.ptr.PointerByReference();
            if (PdhApi.INSTANCE.PdhOpenQueryW(null, 0, q) != 0) return false;
            final Pointer query = q.getValue();
            if (query == null) return false;
            com.sun.jna.ptr.PointerByReference cr = new com.sun.jna.ptr.PointerByReference();
            com.sun.jna.ptr.PointerByReference cs = new com.sun.jna.ptr.PointerByReference();
            int sr = PdhApi.INSTANCE.PdhAddEnglishCounterW(query,
                    "\\Network Interface(*)\\Bytes Received/sec", 0, cr);
            int ss = PdhApi.INSTANCE.PdhAddEnglishCounterW(query,
                    "\\Network Interface(*)\\Bytes Sent/sec", 0, cs);
            final Pointer pRecv = cr.getValue(), pSent = cs.getValue();
            if (sr != 0 || ss != 0 || pRecv == null || pSent == null) {
                try { PdhApi.INSTANCE.PdhCloseQuery(query); } catch (Throwable ignored) { }
                return false;
            }
            PdhApi.INSTANCE.PdhCollectQueryData(query);   // 建立基线
            netPdhActive = true;
            Thread th = new Thread(() -> {
                int fail = 0;
                try {
                    while (true) {
                        Thread.sleep(1000);
                        if (PdhApi.INSTANCE.PdhCollectQueryData(query) != 0) {
                            if (++fail > 10) return;
                            continue;
                        }
                        fail = 0;
                        java.util.Map<String, Double> rm = pdhCounterArray(pRecv);
                        java.util.Map<String, Double> sm = pdhCounterArray(pSent);
                        if (rm.isEmpty() && sm.isEmpty()) continue;
                        double recv = 0, sent = 0;
                        for (double v : rm.values()) if (v > 0) recv += v;
                        for (double v : sm.values()) if (v > 0) sent += v;
                        long r2 = (long) recv, s2 = (long) sent;
                        netRateMode = true;
                        netRecvRate = r2;
                        netSentRate = s2;
                        netRecv = fmtRate(r2);
                        netSent = fmtRate(s2);
                        requestRepaint();
                    }
                } catch (InterruptedException ignored) {
                } catch (Throwable ignored) {
                } finally {
                    netPdhActive = false;
                    try { PdhApi.INSTANCE.PdhCloseQuery(query); } catch (Throwable ignored) { }
                }
            }, "polarstar-net-pdh");
            th.setDaemon(true);
            th.start();
            return true;
        } catch (Throwable ignored) {
            netPdhActive = false;
            return false;
        }
    }

    /** 常驻的 typeperf 进程（采集网络速率） */
    private volatile Process netProcess = null;

    /**
     * netstat -e 兜底：累计字节数，靠差值换算速率。
     *
     * Win11 上 netstat -e 的输出可能因区域格式出现三种变化，原解析（固定列号 a[1]/a[2]
     * + 严格 \d+）遇到任一种都会返回 null，导致上下行一直显示 "--"：
     *   1) 大数字带千位分隔符（1,198,171,792）
     *   2) 对齐空格是全角 U+3000，Java 的 \s 不匹配，整行变成一个 token
     *   3) 精简 runtime 缺 jdk.charsets 时中文标签「字节」解码成 U+FFFD 乱码
     * 统一归一化后，优先找「字节/Bytes」行，取行内前两个纯数字；找不到就兜底取
     * 第一个含两个数字的行。超时也放宽到 8s（Win11 首次执行 netstat 可能偏慢）。
     */
    private long[] windowsNetNetstat() {
        String out = execOutput(new String[]{"netstat", "-e"}, 8000);
        if (out == null) return null;

        long[] fallback = null;
        for (String raw : out.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            String norm = line.replace('\u3000', ' ')   // 全角空格 → 半角
                              .replace(",", "")         // 千位分隔符
                              .replace('\uFFFD', ' ');  // 乱码替换字符 → 空格
            boolean byteLine = norm.contains("字节") || norm.toLowerCase().contains("bytes");
            java.util.List<Long> nums = new java.util.ArrayList<>();
            for (String tok : norm.trim().split("\\s+")) {
                if (tok.matches("\\d+")) {
                    try { nums.add(Long.parseLong(tok)); } catch (NumberFormatException ignored) { }
                }
            }
            if (nums.size() < 2) continue;
            long[] v = new long[]{nums.get(0), nums.get(1)};
            if (byteLine) return v;              // 命中「字节 / Bytes」行，直接采用
            if (fallback == null) fallback = v;  // 兜底：首个含两个数字的行
        }
        return fallback;
    }

    private long[] linuxNet() {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader("/proc/net/dev"));
            r.readLine(); r.readLine();
            String line;
            long recv = 0, sent = 0;
            while ((line = r.readLine()) != null) {
                int colon = line.indexOf(':');
                if (colon < 0) continue;
                if (line.substring(0, colon).trim().equals("lo")) continue;
                String[] a = line.substring(colon + 1).trim().split("\\s+");
                if (a.length >= 10) {
                    recv += Long.parseLong(a[0]);
                    sent += Long.parseLong(a[8]);
                }
            }
            return new long[]{recv, sent};
        } catch (Exception ignored) { return null; }
        finally { if (r != null) try { r.close(); } catch (IOException ignored) {} }
    }

    // ------------------------------------------------------------------
    // 注册表 / WMI 硬件识别（保留已验证的全部逻辑）
    // ------------------------------------------------------------------
    private static java.util.List<String> regQuery(String... args) {
        Process p = null;
        try {
            String windir = System.getenv("WINDIR");
            if (windir == null || windir.isEmpty()) windir = "C:\\Windows";
            java.util.List<String> cmd = new java.util.ArrayList<>();
            cmd.add(windir + "\\System32\\reg.exe");
            for (String a : args) cmd.add(a);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            if (!p.waitFor(8, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "ISO-8859-1"));
            java.util.List<String> lines = new java.util.ArrayList<>();
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.trim().isEmpty()) lines.add(line.trim());
            }
            return lines;
        } catch (Exception e) { return null; }
        finally { if (p != null) p.destroy(); }
    }

    private static String regQueryValue(String key, String valueName) {
        // 优先 JNA 直读（微秒级、无子进程）；失败再退回 reg.exe
        String v = regStringViaJna(key, valueName);
        if (v != null && !v.trim().isEmpty()) return v;
        // 注意：JNA 库可用 != 该键值读取成功。RegQueryValueExW 可能因类型异常、
        // 权限或宽字符编码问题失败，此时必须回退 reg.exe，否则会误判为「值不存在」
        // 而让上层退化到 PROCESSOR_IDENTIFIER（显示成 Family/Model 原始串）。
        java.util.List<String> lines = regQuery("query", key, "/v", valueName);
        return regValue(lines, valueName);
    }


    /** 用 JNA 直接读注册表 DWORD 值（不依赖外部 reg.exe） */
    private static Integer regDwordViaJna(String subKey, String valueName) {
        // 自动识别 "HKLM\..." / "HKCU\..." 前缀
        Object[] parts = splitRegPath(subKey);
        return regDwordViaJna((Pointer) parts[0], (String) parts[1], valueName);
    }

    /** 从指定根键读取 DWORD 值（REG_DWORD = 4） */
    private static Integer regDwordViaJna(Pointer rootKey, String subKey, String valueName) {
        try {
            // 能执行到这里说明 JNA 库可用（与键是否存在无关）
            jnaRegVerified = true;
            com.sun.jna.ptr.IntByReference hk = new com.sun.jna.ptr.IntByReference();
            if (AdvapiApi.INSTANCE.RegOpenKeyExW(rootKey, subKey, 0, KEY_READ, hk) != 0) return null;
            Pointer h = new Pointer(hk.getValue());
            try {
                com.sun.jna.ptr.IntByReference type = new com.sun.jna.ptr.IntByReference();
                com.sun.jna.ptr.IntByReference size = new com.sun.jna.ptr.IntByReference();
                AdvapiApi.INSTANCE.RegQueryValueExW(h, valueName, null, type, null, size);
                int cb = size.getValue();
                if (cb <= 0) return null;
                com.sun.jna.Memory buf = new com.sun.jna.Memory(cb + 8);
                try {
                    buf.clear();
                    size.setValue(cb + 8);
                    if (AdvapiApi.INSTANCE.RegQueryValueExW(h, valueName, null, type, buf, size) != 0) return null;
                    if (type.getValue() != 4) return null;   // REG_DWORD
                    return buf.getInt(0);
                } finally {
                    try { buf.close(); } catch (Throwable ignored) { }
                }
            } finally {
                AdvapiApi.INSTANCE.RegCloseKey(h);
            }
        } catch (Throwable ignored) { return null; }
    }

    /**
     * 用 JNA 直接读注册表字符串值（REG_SZ / REG_EXPAND_SZ）。
     *
     * 为什么不走 reg.exe：每 spawn 一次外部进程约 100~300ms，
     * 硬件信息要查十几个键值，累积下来启动后侧栏会空白十几秒。
     * JNA 直读是微秒级，且不产生子进程。
     */
    private static String regStringViaJna(String subKey, String valueName) {
        // 自动识别 "HKLM\..." / "HKCU\..." 前缀，避免路径格式错误导致静默回退 reg.exe
        Object[] parts = splitRegPath(subKey);
        return regStringViaJna((Pointer) parts[0], (String) parts[1], valueName);
    }

    /** 从指定根键读取字符串值（REG_SZ / REG_EXPAND_SZ） */
    private static String regStringViaJna(Pointer rootKey, String subKey, String valueName) {
        try {
            // 能执行到这里说明 JNA 库可用（与键是否存在无关）
            jnaRegVerified = true;
            com.sun.jna.ptr.IntByReference hk = new com.sun.jna.ptr.IntByReference();
            if (AdvapiApi.INSTANCE.RegOpenKeyExW(rootKey, subKey, 0, KEY_READ, hk) != 0) return null;
            Pointer h = new Pointer(hk.getValue());
            com.sun.jna.Memory buf = null;
            try {
                com.sun.jna.ptr.IntByReference type = new com.sun.jna.ptr.IntByReference();
                com.sun.jna.ptr.IntByReference size = new com.sun.jna.ptr.IntByReference();
                AdvapiApi.INSTANCE.RegQueryValueExW(h, valueName, null, type, null, size);
                int cb = size.getValue();
                if (cb <= 0 || cb > 65536) return null;
                buf = new com.sun.jna.Memory(cb + 8);
                buf.clear();
                size.setValue(cb + 8);
                if (AdvapiApi.INSTANCE.RegQueryValueExW(h, valueName, null, type, buf, size) != 0) return null;
                int t = type.getValue();
                if (t != 1 && t != 2) return null;   // REG_SZ / REG_EXPAND_SZ
                // 长度为 UTF-16 字符数（含结尾 0），转字节数
                byte[] raw = buf.getByteArray(0, cb);
                String s = new String(raw, "UTF-16LE");
                int end = s.indexOf('\0');
                if (end >= 0) s = s.substring(0, end);
                return s.trim();
            } finally {
                if (buf != null) { try { buf.close(); } catch (Throwable ignored) { } }
                AdvapiApi.INSTANCE.RegCloseKey(h);
            }
        } catch (Throwable ignored) { return null; }
    }


    /**
     * JNA 直读注册表 REG_BINARY 的 4/8 字节小端整数。
     * 部分 Windows 7 时代的老显卡驱动把 HardwareInformation.MemorySize 存成 REG_BINARY，
     * regQwordViaJna 只接受 REG_QWORD，这里补一条二进制兜底。
     */
    private static Long regBinaryQwordViaJna(String subKey, String valueName) {
        Object[] parts = splitRegPath(subKey);
        try {
            jnaRegVerified = true;
            com.sun.jna.ptr.IntByReference hk = new com.sun.jna.ptr.IntByReference();
            if (AdvapiApi.INSTANCE.RegOpenKeyExW((Pointer) parts[0], (String) parts[1], 0, KEY_READ, hk) != 0) return null;
            Pointer h = new Pointer(hk.getValue());
            com.sun.jna.Memory buf = null;
            try {
                com.sun.jna.ptr.IntByReference type = new com.sun.jna.ptr.IntByReference();
                com.sun.jna.ptr.IntByReference size = new com.sun.jna.ptr.IntByReference();
                AdvapiApi.INSTANCE.RegQueryValueExW(h, valueName, null, type, null, size);
                int cb = size.getValue();
                if (cb <= 0 || cb > 16) return null;
                buf = new com.sun.jna.Memory(cb + 8);
                buf.clear();
                size.setValue(cb + 8);
                if (AdvapiApi.INSTANCE.RegQueryValueExW(h, valueName, null, type, buf, size) != 0) return null;
                if (type.getValue() != 3) return null;   // REG_BINARY
                if (cb >= 8) return buf.getLong(0);
                if (cb >= 4) return buf.getInt(0) & 0xFFFFFFFFL;
                return null;
            } finally {
                if (buf != null) { try { buf.close(); } catch (Throwable ignored) { } }
                AdvapiApi.INSTANCE.RegCloseKey(h);
            }
        } catch (Throwable ignored) { return null; }
    }

    /** JNA 直读注册表 QWORD 值（REG_QWORD = 11） */
    private static Long regQwordViaJna(String subKey, String valueName) {
        Object[] parts = splitRegPath(subKey);
        try {
            // 能执行到这里说明 JNA 库可用（与键是否存在无关）
            jnaRegVerified = true;
            com.sun.jna.ptr.IntByReference hk = new com.sun.jna.ptr.IntByReference();
            if (AdvapiApi.INSTANCE.RegOpenKeyExW((Pointer) parts[0], (String) parts[1], 0, KEY_READ, hk) != 0) return null;
            Pointer h = new Pointer(hk.getValue());
            com.sun.jna.Memory buf = null;
            try {
                com.sun.jna.ptr.IntByReference type = new com.sun.jna.ptr.IntByReference();
                com.sun.jna.ptr.IntByReference size = new com.sun.jna.ptr.IntByReference();
                AdvapiApi.INSTANCE.RegQueryValueExW(h, valueName, null, type, null, size);
                int cb = size.getValue();
                if (cb <= 0 || cb > 65536) return null;
                buf = new com.sun.jna.Memory(cb + 8);
                buf.clear();
                size.setValue(cb + 8);
                if (AdvapiApi.INSTANCE.RegQueryValueExW(h, valueName, null, type, buf, size) != 0) return null;
                if (type.getValue() != 11) return null;  // REG_QWORD
                return buf.getLong(0);
            } finally {
                if (buf != null) { try { buf.close(); } catch (Throwable ignored) { } }
                AdvapiApi.INSTANCE.RegCloseKey(h);
            }
        } catch (Throwable ignored) { return null; }
    }

    private static String regValue(java.util.List<String> lines, String valueName) {
        if (lines == null) return null;
        for (String line : lines) {
            String t = line.trim();
            if (!t.startsWith(valueName)) continue;
            if (t.length() <= valueName.length() || !Character.isWhitespace(t.charAt(valueName.length()))) continue;
            String rest = t.substring(valueName.length()).trim();
            String[] parts = rest.split("\\s+", 2);
            if (parts.length >= 2) return parts[1].trim();
        }
        return null;
    }

    private static int regQueryDword(String key, String valueName) {
        // 优先 JNA 直读 DWORD（微秒级、无子进程）；JNA 已验证可用时不再 spawn reg.exe
        Integer jna = regDwordViaJna(key, valueName);
        if (jna != null) return jna;
        if (jnaRegVerified) return -1;
        String s = regQueryValue(key, valueName);
        if (s == null || s.trim().isEmpty()) return -1;
        String v = s.trim();
        try {
            if (v.startsWith("0x")) return Integer.parseInt(v.substring(2), 16);
            return Integer.parseInt(v);
        } catch (Exception e) { return -1; }
    }

    private static long regQueryQword(String key, String valueName) {
        // 优先 JNA 直读（REG_QWORD = 11）
        Long jna = regQwordViaJna(key, valueName);
        if (jna != null) return jna;
        if (jnaRegVerified) return -1;   // JNA 可用 -> 该值确实不存在
        java.util.List<String> lines = regQuery("query", key, "/v", valueName);
        if (lines == null) return -1;
        for (String line : lines) {
            String t = line.trim();
            if (!t.startsWith(valueName)) continue;
            if (t.length() <= valueName.length() || !Character.isWhitespace(t.charAt(valueName.length()))) continue;
            String rest = t.substring(valueName.length()).trim();
            String[] parts = rest.split("\\s+", 2);
            if (parts.length < 2) continue;
            String hex = parts[1].replace("0x", "").trim();
            try { return Long.parseLong(hex, 16); } catch (Exception ignored) { }
        }
        return -1;
    }

    /**
     * 枚举显卡设备。
     *
     * 显卡在注册表 Class 键下以编号子键存在（0000、0001 ...），
     * 但**编号与设备的对应关系不固定**——本机真实显卡是 0001，
     * 而 0000 可能是个没有 DriverDesc 的空壳键，0002 则是基础显示适配器。
     * 因此这里直接遍历编号并读取 DriverDesc，不依赖子键枚举。
     *
     * 全程走 JNA 直读（微秒级），不 spawn 任何外部进程。
     */
    private static java.util.List<String> gpuFromRegistry() {
        java.util.List<String> out = new java.util.ArrayList<>();
        String base = "HKLM\\SYSTEM\\CurrentControlSet\\Control\\Class\\{4d36e968-e325-11ce-bfc1-08002be10318}";
        for (int i = 0; i < 16; i++) {
            String key = base + "\\" + String.format("%04d", i);
            String name = regQueryValue(key, "DriverDesc");
            if (name == null || name.trim().isEmpty()) continue;
            // 过滤掉 Microsoft 基础显示适配器等虚拟设备
            String t = name.trim();
            if (t.contains("Basic Display Adapter") || t.contains("Remote Display")) continue;
            long vram = gpuVramFromRegistry(key);
            out.add("GPU|" + t + "|" + vram);
        }
        return out;
    }

    /**
     * 读取显卡显存容量（多厂商键名兼容）。
     * 候选键：
     *  HardwareInformation.qwMemorySize —— NVIDIA / Intel Arc / 多数现代驱动（字节）
     *  HardwareInformation.MbSize       —— 部分 AMD 驱动（单位 MB）
     *  HardwareInformation.MemorySize   —— 另一些驱动（字节）
     *  AdapterRAM                       —— 旧驱动（32 位字节数）
     */
    private static long gpuVramFromRegistry(String key) {
        // 1) qwMemorySize：字节
        long vram = regQueryQword(key, "HardwareInformation.qwMemorySize");
        if (vram > 0) return vram;
        // 2) MemorySize：字节（老驱动可能用 REG_BINARY）
        vram = regQueryQword(key, "HardwareInformation.MemorySize");
        if (vram > 0) return vram;
        Long memBin = regBinaryQwordViaJna(key, "HardwareInformation.MemorySize");
        if (memBin != null && memBin > 0) return memBin;
        // 3) MbSize：单位 MB（AMD 驱动常见）
        int mb = regQueryDword(key, "HardwareInformation.MbSize");
        if (mb > 0) return (long) mb * 1024L * 1024L;
        // 4) AdapterRAM：旧驱动，32 位
        Integer a32 = regDwordViaJna(key, "AdapterRAM");
        if (a32 != null && a32 > 0) return a32.longValue() & 0xFFFFFFFFL;
        return -1;
    }

    private static String[] memoryFromRegistry() {
        String base = "HKLM\\HARDWARE\\SYSTEM\\Memory\\Array";
        // 内存条信息位于固定的 MemoryArray 子键下，无需枚举
        java.util.List<String> subKeys = new java.util.ArrayList<>();
        subKeys.add(base + "\\MemoryArray");
        for (String key : subKeys) {
            String pn = regQueryValue(key, "PartNumber");
            String maker = regQueryValue(key, "Manufacturer");
            String speedS = regQueryValue(key, "Speed");
            int clock = 0;
            if (speedS != null) {
                try { clock = Integer.parseInt(speedS.replaceAll("\\D", "")); } catch (Exception ignored) { }
            }
            String ddr = detectDdr(pn, clock, -1);
            String name = ((maker == null ? "" : maker.trim() + " ")
                    + (pn == null ? "" : pn.trim())).trim();
            return new String[]{name, ddr};
        }
        return null;
    }

    private static String powershellPath() {
        String windir = System.getenv("WINDIR");
        if (windir == null || windir.isEmpty()) windir = "C:\\Windows";
        String p = windir + "\\System32\\WindowsPowerShell\\v1.0\\powershell.exe";
        return new File(p).exists() ? p : "powershell";
    }

    private static java.util.List<String> psLines(String script) {
        Process p = null;
        try {
            String wrapped = "[Console]::OutputEncoding=[System.Text.Encoding]::UTF8;"
                    + "$OutputEncoding=[System.Text.Encoding]::UTF8;" + script;
            ProcessBuilder pb = new ProcessBuilder(powershellPath(), "-NoProfile",
                    "-WindowStyle", "Hidden", "-Command", wrapped);
            pb.redirectErrorStream(true);
            p = pb.start();
            if (!p.waitFor(12, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            java.util.List<String> lines = new java.util.ArrayList<>();
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.trim().isEmpty()) lines.add(line.trim());
            }
            return lines;
        } catch (Exception e) { return null; }
        finally { if (p != null) p.destroy(); }
    }

    private static java.util.List<String> gpuFromPowerShell() {
        java.util.List<String> out = new java.util.ArrayList<>();
        // 用 Get-WmiObject 而不是 Get-CimInstance：Win7 自带 PowerShell 2.0 没有 Cim cmdlet，
        // Get-WmiObject 在 PowerShell 2.0 ~ 5.1 都能用，兼容 Win7 ~ Win11。
        String script = "$ErrorActionPreference='SilentlyContinue';"
                + "Get-WmiObject Win32_VideoController|ForEach-Object{"
                + "Write-Output ('GPU|'+$_.Name+'|'+$_.AdapterRAM)}";
        java.util.List<String> lines = psLines(script);
        if (lines == null) return out;
        for (String line : lines) if (line.startsWith("GPU|")) out.add(line);
        return out;
    }

    private static String[] memoryFromPowerShell() {
        String script = "$ErrorActionPreference='SilentlyContinue';"
                + "$m=Get-WmiObject Win32_PhysicalMemory|Where-Object{$_.PartNumber -and "
                + "$_.PartNumber.Trim() -ne ''}|Select-Object -First 1;"
                + "if($m){Write-Output ('MEM|'+$m.Manufacturer+'|'+$m.PartNumber+'|'+$m.Speed+'|'"
                + "+$m.ConfiguredClockSpeed+'|'+$m.SMBIOSMemoryType)}";
        java.util.List<String> lines = psLines(script);
        if (lines == null) return null;
        for (String line : lines) {
            if (!line.startsWith("MEM|")) continue;
            String[] a = line.split("\\|");
            String maker = a.length > 1 ? a[1].trim() : "";
            String pn = a.length > 2 ? a[2].trim() : "";
            int speed = 0, configured = 0, smbios = -1;
            try { if (a.length > 3) speed = Integer.parseInt(a[3].trim()); } catch (Exception ignored) {}
            try { if (a.length > 4) configured = Integer.parseInt(a[4].trim()); } catch (Exception ignored) {}
            try { if (a.length > 5) smbios = Integer.parseInt(a[5].trim()); } catch (Exception ignored) {}
            int clock = configured > 0 ? configured : speed;
            String ddr = detectDdr(pn, clock, smbios);
            String name = (maker.isEmpty() ? "" : maker + " ") + pn;
            return new String[]{name.trim(), ddr};
        }
        return null;
    }

    private static boolean isIntegratedGpu(String name) {
        if (name == null) return false;
        String s = name.toLowerCase();
        if (s.contains("arc")) return false;
        if (s.contains("geforce") || s.contains("rtx") || s.contains("gtx")
                || s.contains("quadro") || s.contains("radeon rx") || s.contains("radeon pro")) return false;
        return s.contains("uhd graphics") || s.contains("hd graphics") || s.contains("iris")
                || s.contains("vega") || s.contains("radeon graphics") || s.contains("graphics");
    }

    private static String[] pickBestGpu(java.util.List<String> lines) {
        String bestName = null;
        long bestVram = -1;
        int bestScore = Integer.MIN_VALUE;
        if (lines == null) return null;
        for (String line : lines) {
            String[] a = line.split("\\|");
            if (a.length < 2) continue;
            String name = a[1].trim();
            if (name.isEmpty()) continue;
            String low = name.toLowerCase();
            long v = -1;
            if (a.length > 2) {
                try {
                    long parsed = Long.parseLong(a[2].trim());
                    if (parsed > 0) v = parsed;
                } catch (NumberFormatException ignored) { }
            }
            int score = 0;
            if (low.contains("virtual") || low.contains("vmware") || low.contains("virtualbox")
                    || low.contains("vbox") || low.contains("qemu") || low.contains("qxl")
                    || low.contains("cirrus") || low.contains("parallels") || low.contains("hyper-v")
                    || low.contains("remote display") || low.contains("remote desktop")
                    || low.contains("basic display") || low.contains("basic render")
                    || low.contains("microsoft") || low.contains("warp") || low.contains("software")
                    || low.contains("d3d") || low.contains("svga") || low.contains("vmx")) score -= 100;
            if (low.contains("nvidia") || low.contains("geforce") || low.contains("quadro")
                    || low.contains("radeon") || low.contains("amd") || low.contains("arc")) score += 50;
            else if (low.contains("intel") || low.contains("hd graphics") || low.contains("uhd graphics")
                    || low.contains("iris")) score += 20;
            if (v > 0) score += 2;
            if (score > bestScore) { bestScore = score; bestName = name; bestVram = v; }
        }
        return bestName == null ? null : new String[]{bestName, String.valueOf(bestVram)};
    }

    private static String detectDdr(String partNumber, int clock, int smbios) {
        String pn = partNumber == null ? "" : partNumber.toUpperCase();
        if (pn.contains("DDR5")) return "DDR5";
        if (pn.contains("DDR4")) return "DDR4";
        if (pn.contains("DDR3")) return "DDR3";
        if (pn.contains("DDR2")) return "DDR2";
        if (clock >= 4800) return "DDR5";
        if (clock >= 2133) return "DDR4";
        if (clock >= 800) return "DDR3";
        if (clock >= 400) return "DDR2";
        return ddrType(smbios);
    }

    private static String ddrType(int t) {
        switch (t) {
            case 17: case 20: return "DDR";
            case 18: case 19: case 21: return "DDR2";
            case 22: return "DDR3";
            case 24: return "DDR4";
            case 25: return "LPDDR";
            case 26: return "LPDDR2";
            case 27: return "LPDDR3";
            case 28: return "LPDDR4";
            case 29: return "LPDDR5";
            case 34: case 38: return "DDR5";
            default: return "未知";
        }
    }

    // ------------------------------------------------------------------
    // 语言：true=中文 / false=英文
    // ------------------------------------------------------------------
    private static final String LANG_KEY = "uiLang";

    private boolean loadLang() {
        try {
            return !"en".equals(Preferences.userNodeForPackage(PerfMonitor.class).get(LANG_KEY, "zh"));
        } catch (Exception e) { return true; }
    }

    private void saveLang() {
        try { Preferences.userNodeForPackage(PerfMonitor.class).put(LANG_KEY, langZh ? "zh" : "en"); }
        catch (Exception ignored) { }
    }

    /** 按当前语言取文案：t("中文", "English") */
    private String t(String zh, String en) { return langZh ? zh : en; }

    private void toggleLang() {
        langZh = !langZh;
        langZhStatic = langZh;
        setTitle(langZh ? "PolarStar 任务管理器" : "PolarStar Task Manager");
        saveLang();
        applyHardwareLang();
        getContentPane().repaint();
    }

    // ------------------------------------------------------------------
    // 主题
    // ------------------------------------------------------------------
    private static final String PREFS_KEY = "themeMode";

    private String loadThemeMode() {
        try {
            String v = Preferences.userNodeForPackage(PerfMonitor.class).get(PREFS_KEY, "auto");
            return ("dark".equals(v) || "light".equals(v)) ? v : "auto";
        } catch (Exception e) { return "auto"; }
    }

    private void saveThemeMode() {
        try { Preferences.userNodeForPackage(PerfMonitor.class).put(PREFS_KEY, themeMode); }
        catch (Exception ignored) { }
    }

    /**
     * 读取 Windows 系统浅色主题设置。
     * 该查询需要执行 reg.exe（阻塞约几十毫秒），不能在绘制路径上直接调用，
     * 否则每次重绘都会启动外部进程导致界面卡顿。这里做 3 秒缓存。
     */
    private static volatile Boolean sysLightCache = null;
    private static volatile long sysLightCacheAt = 0;

    private static boolean windowsLightTheme() {
        long now = System.currentTimeMillis();
        Boolean c = sysLightCache;
        if (c != null && now - sysLightCacheAt < 3000) return c;
        boolean v = queryWindowsLightTheme();
        sysLightCache = v;
        sysLightCacheAt = now;
        return v;
    }

    private static boolean queryWindowsLightTheme() {
        if (!isWindows()) return false;
        // Windows 7 / 8 / 8.1 没有「应用深色模式」开关（AppsUseLightTheme 是 Win10 才有的值），
        // 这些系统默认是浅色窗口，不能因为注册表值不存在就误判成深色主题。
        if (!isWindows10OrLater()) return true;
        // JNA 直读 HKCU（微秒级、无子进程）。
        // 原先用 reg.exe 查询，每次要 spawn 外部进程约 100~300ms，
        // 而主题检测会在绘制路径上被反复触发，是界面卡顿的来源之一。
        Integer v = regDwordViaJna(HKEY_CURRENT_USER,
                "Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                "AppsUseLightTheme");
        if (v != null) return v != 0;
        if (jnaRegVerified) return false;   // JNA 可用 -> 该值不存在（视为深色）
        // JNA 读取失败时退回 reg.exe 兜底
        String out = execOutput(new String[]{
                "reg", "query",
                "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                "/v", "AppsUseLightTheme"
        }, 5000);
        if (out != null) {
            for (String line : out.split("\\n")) {
                if (!line.contains("AppsUseLightTheme")) continue;
                if (line.contains("0x1")) return true;
                if (line.contains("0x0")) return false;
            }
        }
        return false;
    }

    private static final String PALETTE_KEY = "paletteId";
    private static final String ACCENT_KEY = "customAccent";

    private String loadPaletteId() {
        try {
            String v = Preferences.userNodeForPackage(PerfMonitor.class).get(PALETTE_KEY, "mono");
            for (String id : PALETTE_IDS) if (id.equals(v)) return v;
        } catch (Exception ignored) { }
        return "mono";
    }

    private int loadCustomAccent() {
        try { return Preferences.userNodeForPackage(PerfMonitor.class).getInt(ACCENT_KEY, 0x4A90D9); }
        catch (Exception e) { return 0x4A90D9; }
    }

    private void savePalette() {
        try {
            Preferences p = Preferences.userNodeForPackage(PerfMonitor.class);
            p.put(PALETTE_KEY, paletteId);
            p.putInt(ACCENT_KEY, customAccent);
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------------
    // 字体：字体族 + 文本平滑开关（右上角「字体」按钮）
    // ------------------------------------------------------------------
    private static final String FONT_FAMILY_KEY = "fontFamily";
    private static final String FONT_AA_KEY = "fontAntialias";
    private static final String GLOW_KEY = "textGlow";

    /** 应用字体族：西文直接用所选字体；不含中文字形的字体，中文回退微软雅黑 */
    private static void applyFontFamily(String family) {
        MONO = family;
        boolean hasCjk = false;
        for (String[] c : FONT_CHOICES) {
            if (c[2].equals(family)) { hasCjk = "1".equals(c[3]); break; }
        }
        CJK = hasCjk ? family : "Microsoft YaHei";
        // 缓存键含 family，清空只为释放旧字体实例，避免常驻无用对象
        FONT_CACHE.clear();
    }

    private void loadFontPrefs() {
        try {
            Preferences p = Preferences.userNodeForPackage(PerfMonitor.class);
            String f = p.get(FONT_FAMILY_KEY, "Microsoft YaHei");
            boolean known = false;
            for (String[] c : FONT_CHOICES) if (c[2].equals(f)) { known = true; break; }
            // 尊重用户在「字体设置」里的选择；未设置过时默认 Segoe UI
            applyFontFamily(known ? f : "Segoe UI");
            textAntialias = p.getBoolean(FONT_AA_KEY, false);
            // 文字发光已整体停用：任何历史设置一律按 0 处理，避免重新引入辉光位图开销
            textGlow = 0;
            // 卡片透明度已固定为 100%（纯透）：历史偏好里的旧值一律忽略
            restoreBackgroundImage(p.get(BG_FILE_KEY, null));
            userFont = known ? f : "Segoe UI";
        } catch (Exception e) {
            applyFontFamily("Segoe UI");
            textAntialias = false;
            textGlow = 0;
        }
    }

    /**
     * 启动时按已保存的路径还原自定义壁纸。
     *
     * 为什么必须持久化：图片只保存在内存 sourceImage 里，
     * 退出即丢，用户每次重启都要重新选一遍。这里把路径写进 Preferences，
     * 下次启动直接读盘还原。路径失效（图片被移动/删除）时静默退回纯色壁纸，
     * 不能弹窗打断启动流程。
     */
    private void restoreBackgroundImage(String path) {
        if (path == null || path.isEmpty()) return;
        try {
            java.io.File f = new java.io.File(path);
            if (!f.isFile()) return;
            BufferedImage img = ImageIO.read(f);
            if (img == null) return;
            sourceImage = img;
            bgDirty = true;
        } catch (Exception ignored) { }
    }

    private void saveFontPrefs() {
        try {
            Preferences p = Preferences.userNodeForPackage(PerfMonitor.class);
            p.put(FONT_FAMILY_KEY, userFont);
            p.putBoolean(FONT_AA_KEY, textAntialias);
            p.putInt(GLOW_KEY, 0);
            // 卡片透明度已固定 100%，GLASS_KEY 不再读写；
            // 历史残留值在 loadFontPrefs 里被忽略，无需清理。
        } catch (Exception ignored) { }
    }

    private boolean isLightMode() {
        if ("dark".equals(themeMode)) return false;
        if ("light".equals(themeMode)) return true;
        return windowsLightTheme();
    }

    private Theme resolveTheme() {
        boolean light = isLightMode();
        // 应用用户在「主题设置」里选择的配色方案（mono 默认 = 中性黑 + 低饱和点缀色）
        String pid = paletteId;
        boolean ok = false;
        for (String id : PALETTE_IDS) if (id.equals(pid)) { ok = true; break; }
        if (!ok) pid = "mono";
        return new Theme(light, buildPalette(pid, light));
    }

    /** 由方案 ID + 明暗模式生成配色；自定义主色走 HSL 派生 */
    private Palette buildPalette(String id, boolean light) {
        if ("custom".equals(id)) return accentPalette(new Color(customAccent), light);
        if ("winui".equals(id)) {
            // 中性黑灰底 + 低饱和点缀色：避免霓虹蓝紫的 AI 味，接近系统原生设置/任务管理器观感
            return light
                ? new Palette(new Color(245, 245, 246), new Color(250, 250, 250),
                    new Color(0, 0, 0, 28), new Color(0, 0, 0, 16),
                    new Color(24, 24, 24), new Color(88, 88, 88), new Color(128, 128, 128),
                    new Color(72, 130, 180), new Color(130, 112, 170), new Color(170, 110, 140),
                    new Color(96, 146, 104), new Color(180, 80, 80), new Color(90, 130, 170))
                : new Palette(new Color(18, 18, 18), new Color(26, 26, 26),
                    new Color(255, 255, 255, 26), new Color(255, 255, 255, 14),
                    new Color(240, 240, 240), new Color(170, 170, 170), new Color(118, 118, 118),
                    new Color(98, 160, 214), new Color(154, 136, 196), new Color(196, 128, 158),
                    new Color(118, 166, 126), new Color(210, 96, 96), new Color(126, 160, 196));
        }
        if ("amber".equals(id)) {
            return light
                ? new Palette(new Color(250,246,236), new Color(253,250,242), new Color(176,140,70), new Color(120,84,20,24),
                    new Color(66,44,8), new Color(106,76,24), new Color(148,116,56),
                    new Color(128,84,8), new Color(158,108,18), new Color(186,132,34), new Color(150,96,16), new Color(176,58,30), new Color(128,84,8))
                : new Palette(new Color(10,8,4), new Color(16,12,6), new Color(92,64,18), new Color(255,176,0,15),
                    new Color(255,193,71), new Color(214,150,40), new Color(150,104,24),
                    new Color(255,190,60), new Color(214,138,30), new Color(166,112,22), new Color(255,200,80), new Color(240,96,48), new Color(255,176,0));
        }
        if ("phosphor".equals(id)) {
            return light
                ? new Palette(new Color(240,250,242), new Color(248,253,249), new Color(150,190,160), new Color(30,110,50,22),
                    new Color(12,60,28), new Color(40,100,58), new Color(90,140,102),
                    new Color(18,110,48), new Color(46,140,74), new Color(80,168,104), new Color(120,130,20), new Color(160,52,40), new Color(18,110,48))
                : new Palette(new Color(0,8,3), new Color(6,16,9), new Color(30,90,48), new Color(51,255,102,14),
                    new Color(120,255,150), new Color(80,215,118), new Color(52,150,82),
                    new Color(102,255,140), new Color(70,205,105), new Color(45,155,78), new Color(200,240,90), new Color(255,110,80), new Color(51,255,102));
        }
        if ("classic".equals(id)) {
            return light
                ? new Palette(new Color(244,247,252), new Color(255,255,255), new Color(203,212,226), new Color(24,42,74,20),
                    new Color(24,32,48), new Color(88,100,120), new Color(128,138,154),
                    new Color(42,106,214), new Color(16,138,82), new Color(176,104,16), new Color(170,116,16), new Color(200,62,62), new Color(78,92,208))
                : new Palette(new Color(12,16,22), new Color(18,22,29), new Color(42,50,62), new Color(255,255,255,13),
                    new Color(255,255,255), new Color(224,224,224), new Color(184,184,184),
                    new Color(86,148,222), new Color(62,190,122), new Color(206,146,58), new Color(224,164,56), new Color(224,96,96), new Color(104,128,232));
        }
        if ("ocean".equals(id)) {
            return light
                ? new Palette(new Color(240,248,255), new Color(250,253,255), new Color(180,205,230), new Color(40,100,160,20),
                    new Color(16,42,72), new Color(56,90,128), new Color(110,140,170),
                    new Color(30,110,190), new Color(20,150,150), new Color(90,100,200), new Color(160,110,30), new Color(190,60,60), new Color(30,110,190))
                : new Palette(new Color(4,10,20), new Color(8,18,32), new Color(30,60,96), new Color(100,180,255,14),
                    new Color(200,230,255), new Color(150,190,225), new Color(100,140,180),
                    new Color(120,190,255), new Color(90,215,220), new Color(150,150,255), new Color(255,200,100), new Color(255,110,110), new Color(100,180,255));
        }
        if ("paper".equals(id)) {
            return light
                ? new Palette(new Color(250,244,230), new Color(253,249,238), new Color(198,180,148), new Color(120,90,40,20),
                    new Color(60,45,25), new Color(100,80,50), new Color(140,120,88),
                    new Color(120,80,30), new Color(90,100,50), new Color(140,70,40), new Color(150,100,20), new Color(170,60,45), new Color(120,80,30))
                : new Palette(new Color(26,20,14), new Color(34,27,18), new Color(90,72,48), new Color(230,200,150,14),
                    new Color(240,225,195), new Color(204,186,150), new Color(150,132,104),
                    new Color(235,205,160), new Color(190,200,140), new Color(215,165,120), new Color(240,200,120), new Color(220,120,90), new Color(230,200,150));
        }
        // 默认方案：中性黑灰底 + 低饱和点缀色（避免霓虹蓝紫的 AI 味）
        return light
            ? new Palette(new Color(245, 245, 246), new Color(250, 250, 250),
                new Color(0, 0, 0, 28), new Color(0, 0, 0, 16),
                new Color(24, 24, 24), new Color(70, 70, 70), new Color(104, 104, 104),
                new Color(72, 130, 180), new Color(130, 112, 170), new Color(170, 110, 140),
                new Color(96, 146, 104), new Color(180, 80, 80), new Color(90, 130, 170))
            : new Palette(new Color(18, 18, 18), new Color(26, 26, 26),
                new Color(255, 255, 255, 26), new Color(255, 255, 255, 14),
                new Color(240, 240, 240), new Color(170, 170, 170), new Color(118, 118, 118),
                new Color(98, 160, 214), new Color(154, 136, 196), new Color(196, 128, 158),
                new Color(118, 166, 126), new Color(210, 96, 96), new Color(126, 160, 196));
    }

    /** 自定义主色：色相旋转派生三个指标色，背景/文字从主色调和 */
    private Palette accentPalette(Color base, boolean light) {
        float[] hsb = Color.RGBtoHSB(base.getRed(), base.getGreen(), base.getBlue(), null);
        float h = hsb[0], s = hsb[1];
        Color cpu = base;
        Color mem = Color.getHSBColor((h + 0.11f) % 1f, Math.max(0.35f, s * 0.9f), light ? 0.48f : 0.82f);
        Color gpu = Color.getHSBColor((h + 0.62f) % 1f, Math.max(0.35f, s * 0.85f), light ? 0.50f : 0.78f);
        Color accent = Color.getHSBColor(h, Math.max(0.3f, s), light ? 0.42f : 0.9f);
        Color warn = Color.getHSBColor((h + 0.14f) % 1f, 0.7f, light ? 0.45f : 0.85f);
        Color danger = Color.getHSBColor((h + 0.53f) % 1f, 0.72f, light ? 0.42f : 0.85f);
        if (light) {
            Color bg = Color.getHSBColor(h, Math.min(0.12f, s * 0.12f), 0.98f);
            Color panel = Color.getHSBColor(h, Math.min(0.08f, s * 0.08f), 1.0f);
            Color border = Color.getHSBColor(h, Math.min(0.3f, s * 0.35f), 0.78f);
            Color grid = Color.getHSBColor(h, s, 0.5f);
            Color text = Color.getHSBColor(h, Math.min(0.5f, s * 0.5f), 0.10f);
            Color sub = Color.getHSBColor(h, Math.min(0.4f, s * 0.4f), 0.30f);
            Color hint = Color.getHSBColor(h, Math.min(0.3f, s * 0.3f), 0.50f);
            return new Palette(bg, panel, border, grid, text, sub, hint, cpu, mem, gpu, warn, danger, accent);
        } else {
            Color bg = Color.getHSBColor(h, Math.min(0.25f, s * 0.25f), 0.045f);
            Color panel = Color.getHSBColor(h, Math.min(0.22f, s * 0.22f), 0.075f);
            Color border = Color.getHSBColor(h, Math.min(0.5f, s * 0.5f), 0.30f);
            Color grid = Color.getHSBColor(h, s, 0.6f);
            Color text = Color.getHSBColor(h, Math.min(0.35f, s * 0.35f), 0.95f);
            Color sub = Color.getHSBColor(h, Math.min(0.3f, s * 0.3f), 0.76f);
            Color hint = Color.getHSBColor(h, Math.min(0.28f, s * 0.28f), 0.55f);
            return new Palette(bg, panel, border, grid, text, sub, hint, cpu, mem, gpu, warn, danger, accent);
        }
    }

    private void chooseTheme() {
        // 统一风格外壳：标题区占上方 62px，内容整体下移
        SettingsPanel panel = new SettingsPanel(
                t("主题设计", "Theme Designer"), t("明暗模式 · 配色方案 · 界面样式 · 自定义主色", "Mode / palette / UI style / custom accent"), 560, 416, true);
        panel.setLayout(null);
        Font lab = cjk(Font.BOLD, 12);
        Font reg = cjk(Font.PLAIN, 12);

        JLabel modeLab = new JLabel(t("明暗模式", "Mode"));
        modeLab.setFont(lab); modeLab.setBounds(20, 76, 120, 24); panel.add(modeLab);
        String[] modes = {t("跟随系统", "System"), t("深色", "Dark"), t("浅色", "Light")};
        UiComboBox modeBox = new UiComboBox(modes,
                "auto".equals(themeMode) ? 0 : "dark".equals(themeMode) ? 1 : 2, 180);
        modeBox.setBounds(150, 74, 180, 30); panel.add(modeBox);

        JLabel palLab = new JLabel(t("配色方案", "Palette"));
        palLab.setFont(lab); palLab.setBounds(20, 114, 120, 24); panel.add(palLab);
        UiComboBox palBox = new UiComboBox(langZh ? PALETTE_ZH : PALETTE_EN, 0, 180);
        int cur = 0;
        for (int i = 0; i < PALETTE_IDS.length; i++) if (PALETTE_IDS[i].equals(paletteId)) cur = i;
        palBox.setSelectedIndex(cur);
        palBox.setBounds(150, 112, 180, 30); panel.add(palBox);

        // 界面样式：经典外观已整体移除，WinUI · 云母是唯一主题，这里只做说明不给选项
        JLabel styleLab = new JLabel(t("界面样式", "UI style"));
        styleLab.setFont(lab); styleLab.setBounds(20, 152, 120, 24); panel.add(styleLab);
        JLabel styleNote = new JLabel(t("WinUI · 云母（已固定，经典外观已移除）",
                "WinUI - Mica (fixed; the classic look has been removed)"));
        styleNote.setFont(reg); styleNote.setBounds(150, 154, 300, 24); panel.add(styleNote);

        // 配色预览（当前方案的 4 个色块）
        JPanel preview = new JPanel() {
            @Override public Dimension getPreferredSize() { return new Dimension(160, 54); }
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                int pid = palBox.getSelectedIndex();
                boolean lite = modeBox.getSelectedIndex() == 2
                        || (modeBox.getSelectedIndex() == 0 && windowsLightTheme());
                Palette p = buildPalette(PALETTE_IDS[pid], lite);
                Color[] cs = {p.bg, p.panel, p.cpu, p.mem, p.gpu};
                int w = getWidth() / cs.length, h = getHeight();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                java.awt.Shape old = g.getClip();
                g.clip(new java.awt.geom.RoundRectangle2D.Float(0, 0, getWidth(), h, 10, 10));
                for (int i = 0; i < cs.length; i++) {
                    g.setColor(cs[i]); g.fillRect(i * w, 0, w, h);
                    g.setColor(new Color(0, 0, 0, 55)); g.drawRect(i * w, 0, w - 1, h - 1);
                }
                g.setClip(old);
                g.setColor(theme.BORDER);
                g.drawRoundRect(0, 0, getWidth() - 1, h - 1, 10, 10);
                g.dispose();
            }
        };
        preview.setBounds(350, 76, 190, 54); panel.add(preview);
        java.util.function.IntConsumer refresh = v -> preview.repaint();
        modeBox.addActionListener(e -> refresh.accept(0));
        palBox.addActionListener(e -> refresh.accept(0));

        // 自定义主色取色器
        JLabel cusLab = new JLabel(t("自定义主色（选「自定义主色」方案后生效）", "Custom accent (used with Custom palette)"));
        cusLab.setFont(reg); cusLab.setBounds(20, 192, 520, 24); panel.add(cusLab);
        final int[] picked = {customAccent};
        final JPanel[] swatchRef = new JPanel[1];
        JPanel swatch = new JPanel() {
            @Override public Dimension getPreferredSize() { return new Dimension(48, 28); }
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(new Color(picked[0]));
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                g.setColor(theme.BORDER);
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
                g.dispose();
            }
        };
        swatchRef[0] = swatch;
        swatch.setBounds(160, 221, 48, 30); panel.add(swatch);
        UiButton colorBtn = new UiButton(t("选择颜色...", "Pick color..."), () -> {
            Color c = JColorChooser.showDialog(PerfMonitor.this,
                    t("选择主色", "Choose accent"), new Color(picked[0]));
            if (c != null) {
                picked[0] = c.getRGB();
                swatchRef[0].repaint();
                palBox.setSelectedIndex(6);
                preview.repaint();
            }
        }, 130, 30);
        colorBtn.setBounds(20, 221, 130, 30); panel.add(colorBtn);

        // 说明
        JTextArea tip = new JTextArea(t(
                "提示：PolarStar 任务管理器统一采用 WinUI · 云母外观——背景是你当前的壁纸做深度模糊后的材质，配一层强调色薄纱；配色方案与明暗模式仍可自定义，字体自动切换为 Segoe UI。所有选择都会被记住。",
                "Tip: PolarStar Task Manager now uses a single WinUI - Mica look: the backdrop is your current wallpaper, deeply blurred into a material surface with a thin accent veil. Palette and light/dark mode stay customizable; the typeface switches to Segoe UI automatically. Your choice is remembered."));
        tip.setFont(cjk(Font.PLAIN, 11));
        tip.setLineWrap(true); tip.setWrapStyleWord(true); tip.setEditable(false); tip.setOpaque(false);
        tip.setBounds(20, 264, 520, 66); panel.add(tip);

        String[] tOpts = {t("取消", "Cancel"), t("应用", "Apply")};
        int r = new SettingsDialog(t("主题设计", "Theme Designer"), panel,
                tOpts, new int[]{-1, 0}).showDialog();
        if (r != 0) return;
        themeMode = modeBox.getSelectedIndex() == 0 ? "auto" : modeBox.getSelectedIndex() == 1 ? "dark" : "light";
        paletteId = PALETTE_IDS[palBox.getSelectedIndex()];
        customAccent = picked[0];
        bgDirty = true;
        saveThemeMode();
        savePalette();
        saveFontPrefs();
        applyTheme();
        getContentPane().repaint();
    }

    /** 字体设置：切换字体族与文本平滑，带实时预览 */
    private void chooseFont() {
        SettingsPanel panel = new SettingsPanel(
                t("字体设置", "Font Settings"), t("字体族 · 平滑 · 发光 · 实时预览", "Typeface / smoothing / glow / live preview"), 560, 446, true);
        panel.setLayout(null);
        Font lab = cjk(Font.BOLD, 12);
        Font reg = cjk(Font.PLAIN, 12);

        JLabel fontLab = new JLabel(t("显示字体", "Typeface"));
        fontLab.setFont(lab); fontLab.setBounds(20, 76, 120, 26); panel.add(fontLab);

        String[] names = new String[FONT_CHOICES.length];
        int cur = 0;
        for (int i = 0; i < FONT_CHOICES.length; i++) {
            names[i] = langZh ? FONT_CHOICES[i][0] : FONT_CHOICES[i][1];
            if (FONT_CHOICES[i][2].equals(MONO)) cur = i;
        }
        UiComboBox fontBox = new UiComboBox(names, cur, 250);
        fontBox.setBounds(150, 74, 250, 30); panel.add(fontBox);

        JLabel aaLab = new JLabel(t("字体平滑", "Text smoothing"));
        aaLab.setFont(lab); aaLab.setBounds(20, 114, 120, 26); panel.add(aaLab);
        String[] aaNames = {t("关闭 · 硬边缘（最锐利）", "Off - crisp hard edges"),
                            t("开启 · 抗锯齿（边缘柔和）", "On - antialiased softer edges")};
        UiComboBox aaBox = new UiComboBox(aaNames, textAntialias ? 1 : 0, 320);
        aaBox.setBounds(150, 112, 320, 30); panel.add(aaBox);

        JLabel aaNote = new JLabel(t("提示：开启字体平滑需要更换字体",
                "Note: enabling text smoothing requires changing the typeface"));
        aaNote.setFont(cjk(Font.PLAIN, 11));
        aaNote.setForeground(theme.HINT);
        aaNote.setBounds(150, 144, 380, 16);
        panel.add(aaNote);

        // 文字发光（2307 起停用：动态数值会持续生成辉光位图，是主界面卡顿来源）
        JLabel glowLab = new JLabel(t("文字发光（已停用）", "Text glow (disabled)"));
        glowLab.setFont(lab); glowLab.setBounds(20, 166, 200, 26); panel.add(glowLab);
        String[] glowNames = {t("关闭 · 性能优先", "Off - best performance"),
                              t("停用 · 不再提供", "Disabled - not offered")};
        int[] glowVals = {0, 0};
        int gcur = 0;
        UiComboBox glowBox = new UiComboBox(glowNames, gcur, 320);
        glowBox.setBounds(150, 164, 320, 30); panel.add(glowBox);
        glowBox.setEnabled(false);

        // 实时预览：同一段文字分别画在深/浅底色上，关/开平滑的差异一眼可见
        JPanel preview = new JPanel() {
            @Override public Dimension getPreferredSize() { return new Dimension(520, 110); }
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                int w = getWidth(), h = getHeight();
                int idx = fontBox.getSelectedIndex();
                String family = FONT_CHOICES[idx][2];
                boolean hasCjk = "1".equals(FONT_CHOICES[idx][3]);
                boolean aa = aaBox.getSelectedIndex() == 1;
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                        aa ? RenderingHints.VALUE_TEXT_ANTIALIAS_ON : RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);

                String en = "POLARSTAR 0123456789 ABC";
                String zh = "任务管理器字体平滑";
                Font big = new Font(family, Font.PLAIN, 18);
                Font zhBig = hasCjk ? big : new Font("Microsoft YaHei", Font.PLAIN, 18);
                Font small = hasCjk ? new Font(family, Font.PLAIN, 12)
                                    : new Font("Microsoft YaHei", Font.PLAIN, 12);
                int half = h / 2;
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                java.awt.Shape oldClip = g.getClip();
                g.clip(new java.awt.geom.RoundRectangle2D.Float(0, 0, w, h, 10, 10));
                // 深色背景
                g.setColor(new Color(24, 24, 24)); g.fillRect(0, 0, w, half);
                // 文字发光已停用（textGlow 恒为 0），glowDraw 退化为普通绘制
                g.setFont(big); g.setColor(Color.WHITE); glowDraw(g, en, 12, 36, big, Color.WHITE);
                int zhX = 12 + g.getFontMetrics().stringWidth(en) + 10;
                g.setFont(zhBig); glowDraw(g, zh, zhX, 36, zhBig, Color.WHITE);
                g.setFont(small); g.setColor(new Color(190, 190, 190));
                glowDraw(g, t("预览 · 深色背景", "Preview - dark"), 12, 56, small, new Color(190, 190, 190));
                // 浅色背景
                g.setColor(new Color(246, 246, 246)); g.fillRect(0, half, w, h - half);
                g.setFont(big); g.setColor(new Color(20, 20, 20)); glowDraw(g, en, 12, half + 36, big, new Color(20, 20, 20));
                g.setFont(zhBig); glowDraw(g, zh, zhX, half + 36, zhBig, new Color(20, 20, 20));
                g.setFont(small); g.setColor(new Color(90, 90, 90));
                glowDraw(g, t("预览 · 浅色背景", "Preview - light"), 12, half + 56, small, new Color(90, 90, 90));
                g.setClip(oldClip);
                g.setColor(theme.BORDER);
                g.drawRoundRect(0, 0, w - 1, h - 1, 10, 10);
                g.dispose();
            }
        };
        preview.setBounds(20, 204, 520, 110); panel.add(preview);
        java.util.function.IntConsumer refresh = v -> preview.repaint();
        fontBox.addActionListener(e -> refresh.accept(0));
        aaBox.addActionListener(e -> refresh.accept(0));
        glowBox.addActionListener(e -> refresh.accept(0));

        JTextArea tip = new JTextArea(t(
                "提示：开启字体平滑需要更换字体。字体立即应用到整块面板。「字体平滑」关闭时文字边缘硬而锐利，开启时边缘柔和。「文字发光」模拟 Win7 Aero 的发光文字。选纯西文字体（如 Consolas）时，中文自动回退微软雅黑，不会出现方块。设置会被记住。",
                "Tip: enabling text smoothing requires changing the typeface. The typeface applies to the whole dashboard instantly. Smoothing off = crisp hard edges; on = softer antialiased edges. Text glow mimics the Win7 Aero look. With a Western-only font (e.g. Consolas), Chinese falls back to Microsoft YaHei - no boxes. Your choice is remembered."));
        tip.setFont(cjk(Font.PLAIN, 11));
        tip.setLineWrap(true); tip.setWrapStyleWord(true); tip.setEditable(false); tip.setOpaque(false);
        tip.setBounds(20, 324, 520, 78); panel.add(tip);

        String[] fOpts = {t("取消", "Cancel"), t("应用", "Apply")};
        int r = new SettingsDialog(t("字体设置", "Font Settings"), panel,
                fOpts, new int[]{-1, 0}).showDialog();
        if (r != 0) return;
        // 字体面板里用户显式选择的字体优先于样式默认值（WinUI 的 Segoe UI 只是默认）
        userFont = FONT_CHOICES[fontBox.getSelectedIndex()][2];
        applyFontFamily(userFont);
        textAntialias = aaBox.getSelectedIndex() == 1;
        // 文字发光已整体停用：glowBox 被禁用且 glowVals 全为 0，这里恒为 0
        textGlow = glowVals[Math.max(0, Math.min(glowVals.length - 1, glowBox.getSelectedIndex()))];
        saveFontPrefs();
        getContentPane().repaint();
    }

    /** 预览面板用：与主面板一致地绘制文字。
     *  2307 起文字发光已整体停用（高成本特效），这里只画文字本体。 */
    private void glowDraw(Graphics2D g, String s, int x, int y, Font f, Color c) {
        g.setFont(f); g.setColor(c);
        g.drawString(s, x, y);
    }

    private void applyTheme() {
        theme = resolveTheme();
        applyTitleBarTheme();
        // 主题变了，渐变壁纸的底色也要跟着变（尺寸没变时同样必须重建）
        bgDirty = true;
        rebuildBackground();
        getContentPane().repaint();
    }

    /** 是否支持原生亚克力：Windows 10 1803 (build 17134) 及以上，含 Win11；Win7/8 回退纯色 */
    private static boolean supportsNativeAcrylic() {
        return windowsBuild() >= 17134;
    }

    /** Win32 dwmapi：设置标题栏深色模式 */
    private interface DwmApi extends Library {
        DwmApi INSTANCE = Native.load("dwmapi", DwmApi.class);
        int DwmSetWindowAttribute(Pointer hwnd, int attr, int[] value, int size);
    }

    private interface User32Api extends Library {
        User32Api INSTANCE = Native.load("user32", User32Api.class);
        boolean SetWindowPos(Pointer hwnd, Pointer after, int x, int y,
                             int cx, int y2, int flags);
        /** 系统级亚克力 / 模糊（WCA_ACCENT_POLICY） */
        int SetWindowCompositionAttribute(Pointer hwnd, Pointer data);
        long GetWindowLongPtrW(Pointer hwnd, int index);
        long SetWindowLongPtrW(Pointer hwnd, int index, long value);
        /** 32 位 Windows 上 GetWindowLongPtrW/SetWindowLongPtrW 是宏，实际导出的是 W 版 */
        int GetWindowLongW(Pointer hwnd, int index);
        int SetWindowLongW(Pointer hwnd, int index, int value);
        int SetWindowRgn(Pointer hwnd, Pointer hrgn, boolean redraw);
    }

    /** 给窗口设置原生圆角 Region（直径 d）；DWM 的模糊层会被一并裁掉，圆角外不再有模糊暗边 */
    private static void applyRoundRegion(Window win, int w, int h, int d) {
        if (!isWindows() || win == null) return;
        try {
            Pointer hwnd = Native.getComponentPointer(win);
            if (hwnd == null || w <= 0 || h <= 0) return;
            Pointer hrgn = Gdi32Api.INSTANCE.CreateRoundRectRgn(0, 0, w + 1, h + 1, d, d);
            if (hrgn != null) User32Api.INSTANCE.SetWindowRgn(hwnd, hrgn, true);
        } catch (Throwable ignored) { }
    }

    /**
     * 去掉窗口的 SYSMENU / THICKFRAME / MIN / MAX 样式位，彻底关闭 DWM 给矩形窗口加的阴影。
     * 窗口本身已用 Region 裁成圆角，只关 NCRENDERING_POLICY 还不够，矩形阴影仍会在圆角外露黑影。
     */
    private static void stripWindowShadow(Window win) {
        if (!isWindows() || win == null) return;
        try {
            Pointer hwnd = Native.getComponentPointer(win);
            if (hwnd == null) return;
            boolean x64 = Native.POINTER_SIZE == 8;
            long style = x64 ? User32Api.INSTANCE.GetWindowLongPtrW(hwnd, -16)
                    : (User32Api.INSTANCE.GetWindowLongW(hwnd, -16) & 0xFFFFFFFFL);
            long ns = style & ~0x000F0000L;
            if (ns != style) {
                if (x64) User32Api.INSTANCE.SetWindowLongPtrW(hwnd, -16, ns);
                else User32Api.INSTANCE.SetWindowLongW(hwnd, -16, (int) ns);
                User32Api.INSTANCE.SetWindowPos(hwnd, null, 0, 0, 0, 0, 0x27);
            }
        } catch (Throwable ignored) { }
    }

    /**
     * WinUI 性能中心：切换选中的设备（瞬时切页，无过渡动画）。
     *
     * 曾实现过交叉淡化 / 推挤式过渡（ui2Transition 驱动），用户最终选择
     * 不要动画，改为直接切页。指示条 ui2SelPos 也直接落位不滑动。
     * 保留 ui2Transition 字段与按 idx 参数化的绘制方法：
     * 前者初始值 shown=1 保证旧渲染路径判断无害，后者供历史记录等视图复用。
     */
    private void selectUi2Device(int i) {
        if (i < 0 || i > 8) return;   // 0~4 设备, 5 进程, 6 启动应用, 7 服务, 8 用户
        if (i == ui2Selected) return;
        ui2From = ui2Selected;
        ui2Selected = i;
        // 切换页面时重置表格滚动与选中，避免从 600+ 行服务页切到 4 行启动页后空白
        ui2TblScroll = 0;
        ui2TblSel = -1;
        // 切页过渡：新页淡入 + 轻微右移回正，左侧指示条平滑滑到新位置。
        // 收敛式 AnimValue，16ms 帧循环在收敛后自动停止，静止时零开销。
        ui2Transition.shown = 0;
        ui2Transition.target = 1;
        ui2Transition.rate = 0.16;
        ui2SelPos.target = i;
        ensureAnimating();
        getContentPane().repaint();
    }

    /**
     * Win32 advapi32：直读注册表（云母模式取系统壁纸路径）。
     * 用 JNA 直调而不跑 reg.exe：无子进程开销，也不会被安全策略拦截。
     */
    private interface Advapi32 extends Library {
        // 必须用 W32APIOptions.DEFAULT_OPTIONS，否则 W 版 API 的字符串会按 ANSI 传入，
        // 导致 RegCreateKeyExW / RegSetValueExW 全部失败（返回错误码）。
        Advapi32 INSTANCE = Native.load("advapi32", Advapi32.class,
                com.sun.jna.win32.W32APIOptions.DEFAULT_OPTIONS);
        int RegOpenKeyExW(Pointer hKey, String subKey, int options, int sam, PointerByReference phk);
        int RegQueryValueExW(Pointer hKey, String valueName, int[] reserved,
                             int[] type, byte[] data, int[] cb);
        int RegCreateKeyExW(Pointer hKey, String subKey, int reserved, Pointer cls,
                            int options, int samDesired, Pointer sec,
                            PointerByReference phk, int[] disp);
        int RegSetValueExW(Pointer hKey, String valueName, int reserved, int type,
                           byte[] data, int cbData);
        int RegDeleteValueW(Pointer hKey, String valueName);
        int RegCloseKey(Pointer hKey);
    }


    /**
     * Win32 kernel32：查询逻辑处理器与物理核心的拓扑关系。
     *
     * GetLogicalProcessorInformationEx 的 RelationProcessorCore 关系，
     * 每个「物理核心」返回一条记录（同核的多个超线程线程合并在同一条里），
     * 因此记录条数就是物理核心数，与是否开启超线程无关。
     */
    private interface Kernel32Api extends Library {
        Kernel32Api INSTANCE = Native.load("kernel32", Kernel32Api.class);
        boolean GetLogicalProcessorInformationEx(int relationship, Pointer buffer,
                                                 com.sun.jna.ptr.IntByReference returnedLength);
        /** 内存状态（MEMORYSTATUSEX，x64 下 64 字节） */
        boolean GlobalMemoryStatusEx(Pointer buffer);
        /** 系统 CPU 时间（FILETIME ×3：idle / kernel / user） */
        boolean GetSystemTimes(Pointer idle, Pointer kernel, Pointer user);
        /** 自系统启动以来的毫秒数（含待机时间，仅作兜底） */
        long GetTickCount64();
        /** 打开进程句柄（PROCESS_TERMINATE=0x1 / PROCESS_QUERY_LIMITED_INFORMATION=0x1000） */
        Pointer OpenProcess(int desiredAccess, boolean inheritHandle, int pid);
        /** 强制结束进程 */
        boolean TerminateProcess(Pointer process, int exitCode);
        /** 关闭句柄 */
        boolean CloseHandle(Pointer h);
        /** 当前进程 PID */
        int GetCurrentProcessId();
        /** 查进程完整路径（需 PROCESS_QUERY_LIMITED_INFORMATION 句柄） */
        boolean QueryFullProcessImageNameW(Pointer process, int flags, char[] buffer,
                                           com.sun.jna.ptr.IntByReference size);
        /** 进程时间（FILETIME ×4：creation / exit / kernel / user） */
        boolean GetProcessTimes(Pointer process, Pointer creation, Pointer exit,
                                Pointer kernel, Pointer user);
        Pointer VirtualAlloc(Pointer address, com.sun.jna.NativeLong size,
                             int allocationType, int protect);
        boolean VirtualFree(Pointer address, com.sun.jna.NativeLong size, int freeType);
        /** 设置进程优先级类（IDLE=0x40 / BELOW_NORMAL=0x4000 / NORMAL=0x20 /
         * ABOVE_NORMAL=0x10000 / HIGH=0x80 / REALTIME=0x100） */
        boolean SetPriorityClass(Pointer process, int priorityClass);
        int GetPriorityClass(Pointer process);
    }

    /**
     * Win32 dbghelp：创建进程转储文件。
     *
     * MiniDumpWriteDump 需要的访问权是 PROCESS_VM_READ | PROCESS_DUP_HANDLE，
     * 不是 PROCESS_QUERY_LIMITED_INFORMATION，所以单独开句柄。
     * 路径是宽字符串，JNA 的 W32APIOptions 自动转 UTF-16。
     */
    private interface DbghelpApi extends Library {
        DbghelpApi INSTANCE = Native.load("dbghelp", DbghelpApi.class,
                com.sun.jna.win32.W32APIOptions.DEFAULT_OPTIONS);
        boolean MiniDumpWriteDump(Pointer hProcess, int pid, com.sun.jna.WString fileName,
                                 int dumpType, Pointer exceptionParam,
                                 Pointer userStreamParam, Pointer callingThreadParam);
    }

    /** 转储类型：未加载模块 + 句柄数据 + 线程信息（排查崩溃足够用） */
    private static final int MINIDUMP_TYPE = 0x00200000 | 0x00010000 | 0x00000400;
    /** 开转储句柄所需访问权：VM_READ | DUP_HANDLE */
    private static final int PROCESS_CREATE_DUMP = 0x0010 | 0x0040;

    /**
     * Win32 user32：进程 DPI 感知设置。
     *
     * Windows 10 1703+ 提供 SetProcessDpiAwarenessContext，
     * PER_MONITOR_AWARE_V2 = -4 表示「按显示器缩放，窗口跨屏时重新感知」。
     */
    /**
     * Win32 shell32：启动程序。
     * 用 ShellExecuteW 而不是 ProcessBuilder，是为了支持「以管理员身份运行」
     * （verb = runas 会弹 UAC）以及直接打开文件、文件夹、网址。
     */
    private interface ShellExecApi extends Library {
        ShellExecApi INSTANCE = Native.load("shell32", ShellExecApi.class);
        Pointer ShellExecuteW(Pointer hwnd, com.sun.jna.WString op, com.sun.jna.WString file,
                              com.sun.jna.WString params, com.sun.jna.WString dir, int showCmd);
        boolean IsUserAnAdmin();
    }

    /** Win32 user32：枚举窗口，取每个进程的主窗口标题 */
    private interface User32WinApi extends Library {
        User32WinApi INSTANCE = Native.load("user32", User32WinApi.class);
        boolean EnumWindows(com.sun.jna.Callback cb, Pointer param);
        /** 枚举显示设备（取 \\.\DISPLAY1 设备名，供 D3DKMT 打开适配器） */
        boolean EnumDisplayDevicesW(Pointer lpDevice, int iDevNum,
                                    DisplayDeviceW lpDisplayDevice, int dwFlags);
        int GetWindowThreadProcessId(Pointer hwnd, com.sun.jna.ptr.IntByReference pid);
        int GetWindowTextLengthW(Pointer hwnd);
        int GetWindowTextW(Pointer hwnd, char[] buf);
        boolean IsWindowVisible(Pointer hwnd);
        boolean GetWindowRect(Pointer hwnd, WinRect rect);
        /** 桌面外壳窗口（任务栏/桌面/开始菜单的宿主窗口）句柄 */
        Pointer GetShellWindow();
        /** 锁定工作站（用户页「锁定」按钮） */
        void LockWorkStation();
        /** 注销 / 关机 / 重启：flags = EWX_LOGOFF(0) / EWX_SHUTDOWN(0x80) | EWX_FORCE(0x4) 等 */
        boolean ExitWindowsEx(int flags, int timeout);
        /**
         * 当前控制台会话 ID。
         * 注意：这个函数导出在 **user32**，不在 wtsapi32 —— 放错 DLL 会在
         * JNA 加载时抛 UnsatisfiedLinkError「找不到指定的程序」。
         */
        int WTSGetActiveConsoleSessionId();
    }

    /** EWX_* 标志位（user32!ExitWindowsEx） */
    private static final int EWX_SHUTDOWN = 0x80, EWX_REBOOT = 0x02, EWX_FORCE = 0x04;

    /** 窗口矩形（取主窗口用） */
    private static final class WinRect extends com.sun.jna.Structure {
        public int left, top, right, bottom;
        @Override protected java.util.List<String> getFieldOrder() {
            return java.util.Arrays.asList("left", "top", "right", "bottom");
        }
    }

    /** 已知文件夹 GUID：桌面 / 下载 / 文档 / 图片 */

    /** EnumWindows 的回调 */
    private interface WindowEnumCb extends com.sun.jna.Callback {
        boolean callback(Pointer hwnd, Pointer param);
    }

    private interface DpiApi extends Library {
        DpiApi INSTANCE = Native.load("user32", DpiApi.class);
        /** Windows 10 1703+：按显示器 DPI 感知 v2（传 -4） */
        boolean SetProcessDpiAwarenessContext(Pointer value);
        /** Windows Vista+（含 Windows 7）：系统 DPI 感知，旧系统兜底 */
        boolean SetProcessDPIAware();
    }

    /**
     * 声明 DPI 感知：
     * - Win10 1703+ 用 SetProcessDpiAwarenessContext(PER_MONITOR_AWARE_V2)；
     * - Win7 / Win8 / 旧版 Win10 回退 SetProcessDPIAware()（Vista+），避免双重缩放发糊。
     */
    private static void enableDpiAwareness() {
        try {
            if (windowsBuild() >= 15063
                    && DpiApi.INSTANCE.SetProcessDpiAwarenessContext(Pointer.createConstant(-4))) {
                return;
            }
        } catch (Throwable ignored) { }
        try { DpiApi.INSTANCE.SetProcessDPIAware(); } catch (Throwable ignored) { }
    }

    /** Win32 kernel32：查询进程句柄数 */

    /** ntdll：NtQuerySystemInformation 一次拿到全部进程的线程数与句柄数 */
    private interface NtApi extends Library {
        NtApi INSTANCE = Native.load("ntdll", NtApi.class);
        int NtQuerySystemInformation(int cls, Pointer buf, int len, com.sun.jna.ptr.IntByReference retLen);
    }

    /** powrprof：CallNtPowerInformation(ProcessorInformation=11) 直读每核当前/最大主频 */
    private interface PowerApi extends Library {
        PowerApi INSTANCE = Native.load("powrprof", PowerApi.class);
        int CallNtPowerInformation(int level, Pointer in, int inLen, Pointer out, int outLen);
    }

    /**
     * pdh.dll：直读 Windows 性能计数器（任务管理器同款数据源）。
     * 用 PdhAddEnglishCounterW 强制英文计数器路径，免疫中英文系统本地化；
     * 不启动 typeperf 外部进程，兼容精简版 Win11 与正常 Win10/Win11。
     */
    private interface PdhApi extends Library {
        PdhApi INSTANCE = Native.load("pdh", PdhApi.class,
                com.sun.jna.win32.W32APIOptions.DEFAULT_OPTIONS);
        int PdhOpenQueryW(Pointer dataSource, int userData, com.sun.jna.ptr.PointerByReference query);
        int PdhAddEnglishCounterW(Pointer query, String counterPath, int userData,
                                  com.sun.jna.ptr.PointerByReference counter);
        int PdhCollectQueryData(Pointer query);
        int PdhGetFormattedCounterValue(Pointer counter, int format, Pointer type, Pointer value);
        /** 枚举通配符计数器（如 \GPU Engine(*)）的全部实例及数值 */
        int PdhGetFormattedCounterArrayW(Pointer counter, int format,
                                         com.sun.jna.ptr.IntByReference bufferSize,
                                         com.sun.jna.ptr.IntByReference itemCount, Pointer buffer);
        int PdhCloseQuery(Pointer query);
    }

    /** iphlpapi：扩展 TCP 表，按 PID 统计每个进程的网络连接数 */
    private interface IpHelperApi extends Library {
        IpHelperApi INSTANCE = Native.load("iphlpapi", IpHelperApi.class,
                com.sun.jna.win32.W32APIOptions.DEFAULT_OPTIONS);
        int GetExtendedTcpTable(Pointer table, com.sun.jna.ptr.IntByReference size,
                boolean order, int af, int tableClass, int reserved);
    }

    /** advapi32：直接读注册表取 CPU 主频（不依赖外部 reg.exe） */
    /**
     * advapi32 封装。
     *
     * 关键：必须用 W32APIOptions.DEFAULT_OPTIONS 加载。
     * JNA 默认把 Java String 按 ANSI（本地代码页）传给 native 函数，
     * 而 RegOpenKeyExW / RegQueryValueExW 这类 W 版 API 要求 UTF-16LE。
     * 不加这个选项时调用会返回 ERROR_FILE_NOT_FOUND（2），
     * 导致所有注册表读取静默失败并回退到 reg.exe 外部进程——
     * 每次查询都要 spawn 一个进程，既慢又拖垮界面流畅度。
     */
    /**
     * JNA 注册表读取是否已验证可用。
     * 用于区分「该键值确实不存在」与「JNA 不可用」：
     * 前者直接返回 null，绝不能再 spawn reg.exe 去确认一遍——
     * 那会让每次无效查询都产生一次进程启动，是界面卡顿的重要来源。
     */
    private static volatile boolean jnaRegVerified = false;

    private interface AdvapiApi extends Library {
        AdvapiApi INSTANCE = Native.load("advapi32", AdvapiApi.class,
                com.sun.jna.win32.W32APIOptions.DEFAULT_OPTIONS);
        int RegOpenKeyExW(Pointer hKey, String subKey, int opts, int samDesired,
                com.sun.jna.ptr.IntByReference phkResult);
        int RegCreateKeyExW(Pointer hKey, String subKey, int reserved, Pointer cls,
                int options, int samDesired, Pointer sec,
                com.sun.jna.ptr.IntByReference phkResult, int[] disp);
        int RegQueryValueExW(Pointer hKey, String valueName, com.sun.jna.ptr.IntByReference reserved,
                com.sun.jna.ptr.IntByReference type, Pointer data, com.sun.jna.ptr.IntByReference cbData);
        int RegCloseKey(Pointer hKey);
        /**
         * 枚举子键，参数顺序严格按 Win32 RegEnumKeyExW：
         * hKey, dwIndex, lpName, lpcchName, lpReserved(必须为 NULL),
         * lpClass, lpcchClass, lpftLastWriteTime。
         * 名字缓冲用 Pointer 而不是 char[]，自己读宽字符串，避免编组歧义。
         */
        int RegEnumKeyExW(Pointer hKey, int index, Pointer name,
                com.sun.jna.ptr.IntByReference nameLen, Pointer reserved,
                Pointer cls, com.sun.jna.ptr.IntByReference clsLen, Pointer lastWrite);
        /** 枚举值。名字缓冲同样用 Pointer */
        int RegEnumValueW(Pointer hKey, int index, Pointer valueName,
                com.sun.jna.ptr.IntByReference valueLen, com.sun.jna.ptr.IntByReference reserved,
                com.sun.jna.ptr.IntByReference type, Pointer data,
                com.sun.jna.ptr.IntByReference cbData);
        int RegSetValueExW(Pointer hKey, String valueName, int reserved, int type, byte[] data, int cbData);
        int RegDeleteValueW(Pointer hKey, String valueName);
        /** 打开服务控制管理器；machineName / databaseName 传 null = 本机 DEFAULT */
        Pointer OpenSCManagerW(String machineName, String databaseName, int access);
        Pointer OpenServiceW(Pointer hSCManager, String serviceName, int access);
        boolean CloseServiceHandle(Pointer hService);
        boolean QueryServiceStatus(Pointer hService, com.sun.jna.Memory lpServiceStatus);
        boolean ControlService(Pointer hService, int control, com.sun.jna.Memory lpServiceStatus);
        boolean StartServiceW(Pointer hService, int argCount, String[] args);
        /** 一次枚举全部服务的实时状态（任务管理器服务页的标准做法） */
        boolean EnumServicesStatusExW(Pointer hSCManager, int infoLevel, int serviceType,
                int serviceState, Pointer lpServices, int cbBufSize,
                com.sun.jna.ptr.IntByReference pcbBytesNeeded,
                com.sun.jna.ptr.IntByReference lpServicesReturned,
                com.sun.jna.ptr.IntByReference lpResumeHandle, String groupName);
    }

    /**
     * wtsapi32：登录会话信息（用户页）。
     *
     * 会话级查询，一次调用一个 info class，返回值由 WTSFreeMemory 释放，
     * 直接读 Pointer 里的宽字符最省事，不必为此定义结构体。
     */
    private interface WtsApi extends Library {
        WtsApi INSTANCE = Native.load("wtsapi32", WtsApi.class,
                com.sun.jna.win32.W32APIOptions.DEFAULT_OPTIONS);
        boolean WTSQuerySessionInformationW(Pointer server, int sessionId, int infoClass,
                com.sun.jna.ptr.PointerByReference ppBuffer,
                com.sun.jna.ptr.IntByReference pBytesReturned);
        void WTSFreeMemory(Pointer buffer);
        boolean WTSLogoffSession(Pointer server, int sessionId, boolean wait);
    }

    /** WTS_INFO_CLASS 常量（wtsapi32.h） */
    private static final int WTSUserName = 5, WTSDomainName = 7,
            WTSConnectState = 8, WTSLogonTime = 18;

    private static final Pointer HKEY_LOCAL_MACHINE = Pointer.createConstant(0x80000002L);
    private static final Pointer HKEY_CURRENT_USER  = Pointer.createConstant(0x80000001L);

    /**
     * 把完整注册表路径拆成「根键 + 相对子键路径」。
     *
     * 关键：JNA 的 RegOpenKeyExW(hKey, subKey, ...) 中 subKey 必须是
     * **相对根键**的路径（如 SYSTEM\CurrentControlSet\...），
     * 而不能是带 "HKLM\" 前缀的完整路径。
     * 传错会导致查找失败并静默回退到 reg.exe，每次查询都 spawn 一个外部进程。
     *
     * @return {rootKey, subKey}；无法识别的前缀返回 {null, key}
     */
    private static Object[] splitRegPath(String key) {
        if (key == null) return new Object[]{null, null};
        String k = key.trim();
        String upper = k.toUpperCase(java.util.Locale.ROOT);
        if (upper.startsWith("HKLM\\") || upper.startsWith("HKEY_LOCAL_MACHINE\\")) {
            return new Object[]{HKEY_LOCAL_MACHINE, k.substring(k.indexOf('\\') + 1)};
        }
        if (upper.startsWith("HKCU\\") || upper.startsWith("HKEY_CURRENT_USER\\")) {
            return new Object[]{HKEY_CURRENT_USER, k.substring(k.indexOf('\\') + 1)};
        }
        if (upper.startsWith("HKCR\\") || upper.startsWith("HKEY_CLASSES_ROOT\\")) {
            return new Object[]{Pointer.createConstant(0x80000000L), k.substring(k.indexOf('\\') + 1)};
        }
        // 无根键前缀：默认按 HKLM 处理（与原 reg.exe 行为一致）
        return new Object[]{HKEY_LOCAL_MACHINE, k};
    }
    private static final int KEY_READ = 0x20019;

    private static final int PROCESS_QUERY_LIMITED_INFORMATION = 0x1000;
    private static final int SYSTEM_PROCESS_INFORMATION = 5;


    /**
     * 让系统标题栏跟随应用主题（深色/浅色）。
     * 必须在原生窗口创建之后调用才有效果，因此同时挂在 addNotify 与 windowOpened 上：
     * addNotify 时窗口刚创建，标题栏会立刻以正确颜色绘制，不出现「先白后黑」的闪烁。
     */
    @Override
    public void addNotify() {
        super.addNotify();
        // 原生 HWND 此刻才存在；先设一次，保证标题栏首次绘制就是目标颜色
        applyTitleBarTheme();
        SwingUtilities.invokeLater(this::applyTitleBarTheme);
    }

    /**
     * 让系统标题栏跟随应用的深色/浅色主题。
     *
     * 走 Windows DWM 的 DWMWA_USE_IMMERSIVE_DARK_MODE：
     *   - 属性 20：Win10 2004+ / Win11
     *   - 属性 19：更早版本的 Win10
     * 两个都设，兼容各版本；不支持的属性会返回 E_INVALIDARG，忽略即可。
     *
     * 注意：本机（Win10 22H2）在 **Direct3D 渲染管线** 下调用会「返回成功但视觉不变」——
     * 原因是 D3D 管线为整个桌面占用了 DWM 重定向表面，DWM 无从应用深色标题栏。
     * 切到 OpenGL 管线（见 main）后不再占用该表面，深色标题栏才会真正生效。
     */
    private void applyTitleBarTheme() { applyTitleBarTheme(this); }

    private void applyTitleBarTheme(java.awt.Component target) {
        // DWMWA_USE_IMMERSIVE_DARK_MODE 是 Win10 1809+/2004+ 才支持的属性；
        // Win7 / Win8 没有深色标题栏接口，直接跳过，避免向 dwmapi 传入无效属性。
        if (!isWindows() || !isWindows10OrLater()) return;
        try {
            Pointer hwnd = Native.getComponentPointer(target);
            if (hwnd == null) return;
            int dark = theme.light ? 0 : 1;
            DwmApi dwm = Native.load("dwmapi", DwmApi.class);
            dwm.DwmSetWindowAttribute(hwnd, 20, new int[]{dark}, 4);
            dwm.DwmSetWindowAttribute(hwnd, 19, new int[]{dark}, 4);
            // 强制重算非客户区，让标题栏立刻以目标颜色绘制。
            // 标志必须含 SWP_NOMOVE(0x0002)/SWP_NOSIZE(0x0001)：
            // 这里 x/y/cx/cy 全传 0，若漏掉 NOMOVE，这次调用会把窗口
            // 连带移到屏幕 (0,0)——表现为「打开软件/设置窗口总在左上角」。
            User32Api.INSTANCE.SetWindowPos(hwnd, null, 0, 0, 0, 0,
                    0x0020 /*SWP_FRAMECHANGED*/ | 0x0001 /*SWP_NOSIZE*/
                            | 0x0002 /*SWP_NOMOVE*/ | 0x0004 /*SWP_NOZORDER*/
                            | 0x0010 /*SWP_NOACTIVATE*/);
        } catch (Throwable ignored) {
            // 非 Windows / 老系统 / JNA 不可用时静默降级
        }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------
    private static void push(double[] arr, double v) {
        System.arraycopy(arr, 1, arr, 0, arr.length - 1);
        arr[arr.length - 1] = v;
    }

    /** 推入新采样（图表保持静态绘制，不做逐点动画，避免抖动） */
    private void pushHistory(double[] arr, double v) {
        push(arr, v);
    }

    /**
     * 统一的数值格式化：固定使用 Locale.US，避免在德语等 Locale 下
     * 小数点被渲染成逗号（"12,3"）导致界面显示异常。
     */
    private static String fmt(String pattern, Object... args) {
        return String.format(java.util.Locale.US, pattern, args);
    }

    private static double parseLocaleNumber(String s) {
        if (s == null) throw new NumberFormatException("null");
        String t = s.trim().replace("\"", "");
        if (t.indexOf(',') >= 0 && t.indexOf('.') >= 0) t = t.replace(",", "");
        else if (t.indexOf(',') >= 0) t = t.replace(',', '.');
        double v = Double.parseDouble(t);
        // NaN / Infinity 会经 Math.min/max 传播到界面显示成 "NaN%"，
        // 这里直接视为非法值抛出，由调用方忽略
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            throw new NumberFormatException("not finite: " + s);
        }
        return v;
    }

    /** 进程内存：统一用 MB，小于 1MB 显示 0.x，避免混用 B/KB/MB 造成视觉杂乱 */
    private static String fmtMemMB(long bytes) {
        if (bytes <= 0) return "--";
        if (bytes < 1024L * 1024L) return fmt("%.1f MB", bytes / (1024.0 * 1024.0));
        return fmtSize(bytes);
    }

    private static String fmtSize(long bytes) {        if (bytes >= 1073741824L) return fmt("%.1f GB", bytes / 1073741824.0);
        if (bytes >= 1048576L) return fmt("%.0f MB", bytes / 1048576.0);
        return bytes + " B";
    }

    private static String fmtRate(long bps) {
        if (bps >= 1048576L) return fmt("%.1f MB/s", bps / 1048576.0);
        if (bps >= 1024L) return fmt("%.1f KB/s", bps / 1024.0);
        return bps + " B/s";
    }

    /**
     * 右键上下文菜单：任意位置右键弹出，可快速刷新 / 换肤 / 退出程序。
     * 配色跟随当前主题（深浅色）。
     *
     * 弹出位置遵循 Windows 原生习惯：贴着光标右下角；若右侧或下方空间不足，
     * 自动向左 / 向上翻转，保证菜单始终完整可见。
     */
    private void showContextMenu(MouseEvent e) {
        java.util.List<MenuEntry> items = new java.util.ArrayList<MenuEntry>();
        items.add(MenuEntry.item(t("立即刷新", "Refresh now"), () -> {
            new Thread(this::update).start();
            new Thread(this::queryProcesses).start();
            new Thread(this::queryGpuLoad).start();
            new Thread(this::queryThreadLoads).start();
        }));
        items.add(MenuEntry.sep());
        items.add(MenuEntry.item(t("背景设置...", "Background..."), this::chooseBackground));
        items.add(MenuEntry.item(t("主题设置...", "Theme..."), this::chooseTheme));
        items.add(MenuEntry.item(t("字体设置...", "Font..."), this::chooseFont));
        items.add(MenuEntry.item(t("中 / EN", "EN / 中"), this::toggleLang));
        items.add(MenuEntry.sep());
        items.add(MenuEntry.danger(t("退出程序", "Exit"), this::exitApp));
        showAcrylicMenu(e.getComponent(), e.getX(), e.getY(), items);
    }

    /**
     * Frame 级右键处理：内容区由 DashPanel 自己处理，
     * 这里只负责标题栏/边框等非内容区域，避免菜单弹出两次。
     */
    private void maybeShowContextMenu(MouseEvent e) {
        if (!SwingUtilities.isRightMouseButton(e) && e.getButton() != MouseEvent.BUTTON3) return;
        // 若事件来自内容面板，交给 DashPanel 处理
        if (e.getComponent() == getContentPane()) return;
        showContextMenu(e);
    }

    /** 退出程序：先停掉后台常驻进程，再退出 JVM */
    // ==================================================================
    // 左下角「设置」按钮弹出的小窗口：与主窗同款亚克力材质 + 细线边框 + 圆角
    // ==================================================================
    private JDialog settingsHub;

    /** 对任意窗口应用原生模糊（与主窗同款：ACCENT_ENABLE_BLURBEHIND） */
    private static boolean applyNativeBlur(Window win, boolean light) {
        if (!isWindows() || !supportsNativeAcrylic()) return false;
        com.sun.jna.Memory accent = null, data = null;
        try {
            Pointer hwnd = Native.getComponentPointer(win);
            if (hwnd == null) return false;
            DwmApi dwm = Native.load("dwmapi", DwmApi.class);
            dwm.DwmSetWindowAttribute(hwnd, 33, new int[]{2}, 4);
            // 弹窗同样裁了圆角，去掉矩形 DWM 阴影避免圆角外露黑影
            dwm.DwmSetWindowAttribute(hwnd, 2, new int[]{1}, 4);
            accent = new com.sun.jna.Memory(16);
            accent.setInt(0, 3);
            accent.setInt(4, 2);
            accent.setInt(8, light ? 0xC8F5F3F2 : 0xB81A1C20);
            accent.setInt(12, 0);
            data = new com.sun.jna.Memory(24);
            data.setInt(0, 19);
            data.setPointer(8, accent);
            data.setInt(16, 16);
            boolean ok = User32Api.INSTANCE.SetWindowCompositionAttribute(hwnd, data) != 0;
            stripWindowShadow(win);
            applyRoundRegion(win, win.getWidth(), win.getHeight(), 18);
            return ok;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (accent != null) { try { accent.close(); } catch (Throwable ignored) { } }
            if (data != null) { try { data.close(); } catch (Throwable ignored) { } }
        }
    }

    private void openSettingsHub() {
        if (settingsHub != null) {
            // 必须用 isShowing()：点标题栏 X 若只隐藏未销毁，isDisplayable() 仍为 true，
            // 只调用 toFront() 无法让隐藏窗口重新出现（表现为设置再也打不开）
            if (settingsHub.isShowing()) {
                settingsHub.toFront();
                settingsHub.requestFocus();
                return;
            }
            try { settingsHub.dispose(); } catch (Throwable ignored) { }
            settingsHub = null;
        }
        // 与其它设置窗口统一：系统原生边框 + 中性纯色内容区（不再单独使用无边框亚克力）
        final JDialog dlg = new JDialog(this, t("设置", "Settings"), false);
        // JDialog 默认 HIDE_ON_CLOSE：点 X 只隐藏不触发 windowClosed，会导致后续无法再打开
        dlg.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dlg.setResizable(false);
        final SettingsHubPanel panel = new SettingsHubPanel(dlg);
        panel.setPreferredSize(new Dimension(340, 264));
        dlg.setContentPane(panel);
        dlg.pack();
        dlg.setLocationRelativeTo(this);
        applyTitleBarTheme(dlg);
        dlg.addWindowListener(new WindowAdapter() {
            @Override public void windowOpened(WindowEvent e) {
                applyTitleBarTheme(dlg);
                SwingUtilities.invokeLater(() -> applyTitleBarTheme(dlg));
            }
            @Override public void windowClosed(WindowEvent e) {
                if (settingsHub == dlg) settingsHub = null;
            }
        });
        dlg.getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "closeHub");
        dlg.getRootPane().getActionMap().put("closeHub", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { dlg.dispose(); }
        });
        settingsHub = dlg;
        dlg.setVisible(true);
        dlg.toFront();
    }

    /** 设置小窗面板：与其它设置窗口一致的中性纯色底 + 4 个设置项 */
    private final class SettingsHubPanel extends JComponent {
        final JDialog dlg;
        boolean acrylic = false;
        int hoverRow = -1, hoverClose = -1;
        int dragOffX, dragOffY;
        boolean dragging = false;
        final String[] labels;
        final Rectangle[] rows = new Rectangle[5];

        SettingsHubPanel(JDialog dlg) {
            this.dlg = dlg;
            labels = new String[]{
                    t("背景设置", "Background"),
                    t("主题设计", "Theme"),
                    t("字体设置", "Font"),
                    t("语言：中文 / English", "Language: English / 中文"),
                    t("替换系统任务管理器：", "Replace Task Manager: ")
                            + (isTaskMgrReplacementEnabled() ? t("已开启", "On") : t("已关闭", "Off"))};
            setOpaque(true);
            setFocusable(true);
            int w = 340, y0 = 12;
            for (int i = 0; i < 5; i++) rows[i] = new Rectangle(10, y0 + i * 48, w - 20, 42);
            MouseAdapter ma = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    if (e.getButton() != MouseEvent.BUTTON1) return;
                    for (int i = 0; i < 5; i++) {
                        if (rows[i].contains(e.getPoint())) {
                            final int act = i;
                            if (settingsHub == dlg) settingsHub = null;
                            dlg.dispose();
                            SwingUtilities.invokeLater(() -> {
                                switch (act) {
                                    case 0: chooseBackground(); break;
                                    case 1: chooseTheme(); break;
                                    case 2: chooseFont(); break;
                                    case 3: toggleLang(); break;
                                    case 4: toggleTaskMgrReplacement(); break;
                                    default: break;
                                }
                            });
                            return;
                        }
                    }
                }
                @Override public void mouseMoved(MouseEvent e) {
                    int hr = -1;
                    for (int i = 0; i < 5; i++) if (rows[i].contains(e.getPoint())) hr = i;
                    if (hr != hoverRow) {
                        hoverRow = hr;
                        setCursor(Cursor.getPredefinedCursor(hr >= 0
                                ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                        repaint();
                    }
                }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);
        }

        private Color a(Color c, int alpha) { return new Color(c.getRed(), c.getGreen(), c.getBlue(), alpha); }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Theme th = theme;
            int w = getWidth(), h = getHeight();
            // 与 SettingsDialog 完全一致的中性纯色底
            g.setColor(th.light ? new Color(245, 245, 246) : new Color(18, 18, 18));
            g.fillRect(0, 0, w, h);

            // 设置项
            for (int i = 0; i < 5; i++) {
                Rectangle r = rows[i];
                boolean hov = hoverRow == i;
                if (hov) {
                    g.setColor(a(th.TEXT, th.light ? 20 : 18));
                    g.fillRoundRect(r.x, r.y, r.width, r.height, 6, 6);
                }
                int icy = r.y + r.height / 2;
                drawHubIcon(g, i, r.x + 12, icy - 8, hov ? th.TEXT : th.SUBTEXT);
                g.setFont(fontFor(labels[i], cjk(Font.PLAIN, 13)));
                g.setColor(hov ? th.TEXT : th.SUBTEXT);
                g.drawString(labels[i], r.x + 40, icy + 5);
                // 右侧 ›
                g.setColor(th.HINT);
                g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int ax = r.x + r.width - 18, ay = icy;
                g.drawLine(ax - 2, ay - 4, ax + 2, ay);
                g.drawLine(ax + 2, ay, ax - 2, ay + 4);
            }
            g.dispose();
        }

        private void drawHubIcon(Graphics2D g, int i, int x, int y, Color c) {
            g.setColor(c);
            g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            switch (i) {
                case 0: // 背景：图片框
                    g.drawRoundRect(x + 1, y + 2, 14, 12, 3, 3);
                    g.drawLine(x + 3, y + 11, x + 7, y + 7);
                    g.drawLine(x + 7, y + 7, x + 10, y + 10);
                    g.drawOval(x + 9, y + 4, 3, 3);
                    break;
                case 1: // 主题：半明半暗圆
                    g.drawOval(x + 2, y + 2, 12, 12);
                    g.drawLine(x + 8, y + 2, x + 8, y + 14);
                    g.fillArc(x + 2, y + 2, 12, 12, -90, 180);
                    break;
                case 2: // 字体：A
                    g.setFont(fontFor("A", mono(Font.BOLD, 14)));
                    g.drawString("A", x + 3, y + 14);
                    break;
                case 3: // 语言：地球
                    g.drawOval(x + 2, y + 2, 12, 12);
                    g.drawOval(x + 5, y + 2, 6, 12);
                    g.drawLine(x + 2, y + 8, x + 14, y + 8);
                    break;
                default: // 替换任务管理器：盾牌 + 勾
                    g.drawLine(x + 8, y + 1, x + 14, y + 4);
                    g.drawLine(x + 14, y + 4, x + 13, y + 11);
                    g.drawLine(x + 13, y + 11, x + 8, y + 15);
                    g.drawLine(x + 8, y + 15, x + 3, y + 11);
                    g.drawLine(x + 3, y + 11, x + 2, y + 4);
                    g.drawLine(x + 2, y + 4, x + 8, y + 1);
                    g.drawLine(x + 5, y + 8, x + 7, y + 10);
                    g.drawLine(x + 7, y + 10, x + 11, y + 6);
                    break;
            }
            g.setStroke(new BasicStroke(1f));
        }
    }

    // ==================================================================
    // 亚克力圆角右键菜单：自绘 JWindow（与主窗/设置小窗同风格：圆角 + 模糊 + 细线）
    // ==================================================================
    private static final class MenuEntry {
        String label;
        boolean sep, danger, enabled = true;
        java.util.List<MenuEntry> children;
        Runnable action;
        MenuEntry(String label) { this.label = label; }
        static MenuEntry sep() { MenuEntry m = new MenuEntry(""); m.sep = true; return m; }
        static MenuEntry item(String label, Runnable r) { MenuEntry m = new MenuEntry(label); m.action = r; return m; }
        static MenuEntry danger(String label, Runnable r) { MenuEntry m = new MenuEntry(label); m.action = r; m.danger = true; return m; }
        static MenuEntry submenu(String label, java.util.List<MenuEntry> kids) { MenuEntry m = new MenuEntry(label); m.children = kids; return m; }
        boolean isSub() { return children != null; }
    }

    private void showAcrylicMenu(java.awt.Component comp, int cx, int cy, java.util.List<MenuEntry> entries) {
        java.awt.Component c = comp != null ? comp : getContentPane();
        Point p = c.getLocationOnScreen();
        AcrylicMenuWindow w = new AcrylicMenuWindow(entries);
        w.openAt(p.x + cx, p.y + cy);
    }

    private final class AcrylicMenuWindow extends JWindow {
        final java.util.List<MenuEntry> entries;
        final AcrylicMenuPanel panel;
        AcrylicMenuWindow child;
        AcrylicMenuWindow(java.util.List<MenuEntry> entries) {
            super(PerfMonitor.this);
            this.entries = entries;
            try { setBackground(new Color(0, 0, 0, 0)); } catch (Throwable ignored) { }
            panel = new AcrylicMenuPanel(this);
            setContentPane(panel);
            addWindowFocusListener(new WindowAdapter() {
                @Override public void windowLostFocus(WindowEvent e) {
                    // 打开子菜单时父菜单会失焦：延迟确认焦点是否真的离开整个菜单树
                    javax.swing.Timer t = new javax.swing.Timer(120, ev -> {
                        ((javax.swing.Timer) ev.getSource()).stop();
                        if (child != null && child.isDisplayable() && child.isVisible()
                                && child.isFocused()) return;
                        closeTree();
                    });
                    t.setRepeats(false);
                    t.start();
                }
            });
        }
        void openAt(int sx, int sy) {
            int w = panel.prefW(), h = panel.prefH();
            Rectangle scr = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            int x = Math.max(scr.x + 4, Math.min(sx, scr.x + scr.width - w - 4));
            int y = Math.max(scr.y + 4, Math.min(sy, scr.y + scr.height - h - 4));
            setSize(w, h);
            try {
                setShape(new java.awt.geom.RoundRectangle2D.Double(0, 0, w, h, 18, 18));
            } catch (Throwable ignored) { }
            setLocation(x, y);
            setVisible(true);
            // 系统支持则套用 Windows 自带亚克力（圆角由原生 Region 裁切，模糊不会外露）；
            // 不支持 / 失败则退回纯色面板
            panel.acrylic = supportsNativeAcrylic() && applyNativeBlur(this, theme.light);
            if (!panel.acrylic) {
                stripWindowShadow(this);
                applyRoundRegion(this, w, h, 18);
            }
            panel.repaint();
            panel.requestFocusInWindow();
        }
        void closeTree() {
            if (child != null) {
                try { child.closeTree(); } catch (Throwable ignored) { }
                child = null;
            }
            try { dispose(); } catch (Throwable ignored) { }
        }
    }

    private final class AcrylicMenuPanel extends JComponent {
        final AcrylicMenuWindow win;
        boolean acrylic = false;
        int hover = -1;
        final Rectangle[] itemRects;
        final int W = 214, PAD = 6, ITEM_H = 34, SEP_H = 9;
        javax.swing.Timer subTimer;

        AcrylicMenuPanel(AcrylicMenuWindow win) {
            this.win = win;
            setOpaque(false);
            setFocusable(true);
            itemRects = new Rectangle[win.entries.size()];
            int y = PAD;
            for (int i = 0; i < itemRects.length; i++) {
                MenuEntry e = win.entries.get(i);
                int h = e.sep ? SEP_H : ITEM_H;
                itemRects[i] = new Rectangle(PAD, y, W - PAD * 2, h);
                y += h;
            }
            MouseAdapter ma = new MouseAdapter() {
                @Override public void mouseMoved(MouseEvent e) { updateHover(e.getPoint()); }
                @Override public void mouseExited(MouseEvent e) { setHover(-1); }
                @Override public void mousePressed(MouseEvent e) {
                    if (e.getButton() != MouseEvent.BUTTON1) return;
                    int idx = indexAt(e.getPoint());
                    if (idx < 0) return;
                    activate(idx);
                }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);
            getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                    .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "closeMenu");
            getActionMap().put("closeMenu", new AbstractAction() {
                @Override public void actionPerformed(ActionEvent e) { win.closeTree(); }
            });
        }

        int prefW() { return W; }
        int prefH() {
            int y = PAD;
            for (MenuEntry e : win.entries) y += e.sep ? SEP_H : ITEM_H;
            return y + PAD;
        }
        int indexAt(Point p) {
            for (int i = 0; i < itemRects.length; i++) {
                MenuEntry e = win.entries.get(i);
                if (!e.sep && itemRects[i].contains(p)) return i;
            }
            return -1;
        }
        void setHover(int i) {
            if (i >= 0 && (!win.entries.get(i).enabled || win.entries.get(i).sep)) i = -1;
            if (i != hover) { hover = i; repaint(); }
        }
        void updateHover(Point p) {
            int idx = indexAt(p);
            setHover(idx);
            if (subTimer != null) { subTimer.stop(); subTimer = null; }
            if (idx >= 0 && win.entries.get(idx).isSub() && win.entries.get(idx).enabled) {
                final int fi = idx;
                subTimer = new javax.swing.Timer(120, ev -> {
                    ((javax.swing.Timer) ev.getSource()).stop();
                    openSub(fi);
                });
                subTimer.setRepeats(false);
                subTimer.start();
            }
        }
        void openSub(int idx) {
            MenuEntry e = win.entries.get(idx);
            if (!e.isSub() || !e.enabled) return;
            if (win.child != null && win.child.isDisplayable() && win.child.isVisible()) return;
            Rectangle r = itemRects[idx];
            AcrylicMenuWindow cw = new AcrylicMenuWindow(e.children);
            win.child = cw;
            cw.openAt(win.getX() + win.getWidth() - 4, win.getY() + r.y - PAD);
        }
        void activate(int idx) {
            MenuEntry e = win.entries.get(idx);
            if (!e.enabled) return;
            if (e.isSub()) { openSub(idx); return; }
            win.closeTree();
            if (e.action != null) SwingUtilities.invokeLater(e.action);
        }

        private Color a(Color c, int alpha) { return new Color(c.getRed(), c.getGreen(), c.getBlue(), alpha); }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Theme th = theme;
            int w = getWidth(), h = getHeight();
            if (acrylic) {
                g.setComposite(AlphaComposite.Clear);
                g.fillRect(0, 0, w, h);
                g.setComposite(AlphaComposite.SrcOver);
                g.setColor(th.light ? new Color(240, 241, 243, 190) : new Color(14, 16, 20, 186));
                g.fillRect(0, 0, w, h);
            } else {
                g.setColor(th.light ? new Color(247, 248, 250) : new Color(25, 26, 30));
                g.fillRect(0, 0, w, h);
            }
            g.setColor(th.BORDER);
            g.setStroke(new BasicStroke(1f));
            g.draw(new java.awt.geom.RoundRectangle2D.Double(0.5, 0.5, w - 1, h - 1, 18, 18));

            for (int i = 0; i < itemRects.length; i++) {
                MenuEntry e = win.entries.get(i);
                Rectangle r = itemRects[i];
                if (e.sep) {
                    g.setColor(th.BORDER);
                    g.drawLine(r.x + 8, r.y + r.height / 2, r.x + r.width - 8, r.y + r.height / 2);
                    continue;
                }
                boolean hov = hover == i && e.enabled;
                if (hov) {
                    g.setColor(a(th.TEXT, th.light ? 20 : 22));
                    g.fillRoundRect(r.x, r.y + 2, r.width, r.height - 4, 5, 5);
                }
                g.setFont(fontFor(e.label, cjk(Font.PLAIN, 12)));
                Color fg = !e.enabled ? th.HINT : e.danger ? th.DANGER
                        : (hov ? th.TEXT : th.SUBTEXT);
                g.setColor(fg);
                FontMetrics fm = g.getFontMetrics();
                g.drawString(e.label, r.x + 10, r.y + (r.height + fm.getAscent() - fm.getDescent()) / 2);
                if (e.isSub()) {
                    g.setColor(e.enabled ? (hov ? th.TEXT : th.HINT) : th.HINT);
                    g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    int ax = r.x + r.width - 12, ay = r.y + r.height / 2;
                    g.drawLine(ax - 2, ay - 4, ax + 2, ay);
                    g.drawLine(ax + 2, ay, ax - 2, ay + 4);
                    g.setStroke(new BasicStroke(1f));
                }
            }
            g.dispose();
        }
    }

    private void exitApp() {
        try {
            if (freqProcess != null) { try { freqProcess.destroy(); } catch (Exception ignored) { } }
        } catch (Exception ignored) { }
        try { dispose(); } catch (Throwable ignored) { }
        System.exit(0);
    }
    /** 等宽字体实例（数字/英文），带缓存 */
    private static Font mono(int style, int size) { return cachedFont(MONO, style, size); }

    /** 中文字体实例，带缓存 */
    private static Font cjk(int style, int size) { return cachedFont(CJK, style, size); }

    /** 含中文/全角字符时换用中文字体，避免 Consolas 渲染成小方块；纯英文数字保持等宽 */
    private static Font fontFor(String s, Font f) {
        if (s == null) return f;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 0x7F) return cjk(f.getStyle(), f.getSize());
        }
        return f;
    }

    // ==================================================================
    // 通用表格页：启动应用 / 服务 / 用户 三个新页面的共用模型。
    // 三页的数据来源与操作各不相同，但绘制、排序、选中、滚动完全一样，
    // 所以只写一套绘制代码，数据换成 UiTablePage 即可。
    // ==================================================================
    static final class UiTableRow {
        final String[] cells; final String sub; final Object target;
        UiTableRow(String[] cells, String sub, Object target) {
            this.cells = cells; this.sub = sub; this.target = target;
        }
    }

    /** 表格页模型：列名 + 相对列宽 + 行列表；sort() 就地排序 */
    static final class UiTablePage {
        final String title, subtitle;
        final String[] headers;
        final double[] colW;
        final java.util.List<UiTableRow> rows = new java.util.ArrayList<>();
        int sortCol = -1, sortDir = 1;

        UiTablePage(String title, String subtitle, String[] headers, double[] colW) {
            this.title = title; this.subtitle = subtitle;
            this.headers = headers; this.colW = colW;
        }

        void add(String[] cells, String sub, Object target) {
            rows.add(new UiTableRow(cells, sub, target));
        }

        void sort(int col) {
            if (col < 0 || col >= headers.length) return;
            if (sortCol == col) sortDir = -sortDir; else { sortCol = col; sortDir = 1; }
            final int c = col, d = sortDir;
            java.util.Collections.sort(rows, (a, b) ->
                    d * a.cells[c].compareToIgnoreCase(b.cells[c]));
        }

        UiTableRow at(int i) { return (i >= 0 && i < rows.size()) ? rows.get(i) : null; }
    }

    /** 启动应用项：注册表 Run 键 / RunOnce / 启动文件夹里的自启入口 */
    static final class StartupEntry {
        String name, command, source;
        boolean enabled, editable;
    }

    /** 服务项：注册表枚举 + 服务控制管理器（SCM）实时状态 */
    static final class ServiceEntry {
        String name, display, status, startType, type, image;
        int state = -1, start = -1, pid = -1;
    }

    /** 用户会话：WTS 查询到的一个登录会话 */
    static final class UserSession {
        int id;
        String user, domain, state, logon;
    }

    // ==================================================================
    // 启动应用页
    //
    // 与任务管理器同一套口径：读四个 Run 键 + 启动文件夹，
    // 启用态取自 StartupApproved（DWORD 最低字节 0xFF = 启用）。
    // 全部 JNA 直读注册表，不 spawn 任何外部进程。
    // ==================================================================
    private static final String[] STARTUP_RUN_KEYS = {
            "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run",
            "HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Run",
            "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\RunOnce",
            "HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\RunOnce",
    };

    /** 采集全部启动项 */
    private UiTablePage buildStartupPage() {
        UiTablePage p = new UiTablePage(t("启动应用", "Startup apps"),
                t("注册表 Run 键与启动文件夹中的自启入口",
                        "Entries from the Run keys and the Startup folder"),
                new String[]{t("名称", "Name"), t("启动命令", "Command"),
                        t("状态", "Status"), t("来源", "Source")},
                new double[]{1.0, 2.6, 0.5, 1.0});
        java.util.Map<String, Boolean> approved = new java.util.HashMap<>();
        approved.putAll(regStartupApproved(HKEY_CURRENT_USER));
        approved.putAll(regStartupApproved(HKEY_LOCAL_MACHINE));
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String key : STARTUP_RUN_KEYS) {
            String label = key.startsWith("HKCU") ? "HKCU" : "HKLM";
            collectRunKey(key, label, approved, seen, p);
        }
        // Win7 兼容：被禁用并从 Run 删除的项保存在我们的备份键里，这里补回列表显示为「已禁用」
        if (isWindows7()) collectStartupBackups(seen, p);
        collectStartupFolders(seen, p);
        if (p.rows.isEmpty()) {
            p.add(new String[]{t("（未发现启动项）", "(no startup entries)")}, "", null);
        }
        return p;
    }

    /** StartupApproved 表：值名 → 是否启用 */
    private java.util.Map<String, Boolean> regStartupApproved(Pointer hk) {
        java.util.Map<String, Boolean> m = new java.util.HashMap<>();
        try {
            com.sun.jna.ptr.IntByReference res = new com.sun.jna.ptr.IntByReference();
            if (AdvapiApi.INSTANCE.RegOpenKeyExW(hk,
                    "Software\\Microsoft\\Windows\\CurrentVersion\\StartupApproved\\Run",
                    0, KEY_READ, res) != 0) return m;
            Pointer h = new Pointer(res.getValue());
            com.sun.jna.Memory nm = null;
            try {
                nm = new com.sun.jna.Memory(520 * 2);
                for (int i = 0; ; i++) {
                    com.sun.jna.ptr.IntByReference nl = new com.sun.jna.ptr.IntByReference(520);
                    // lpReserved 必须为 NULL（见 collectServiceKeys 里的说明）
                    int st = AdvapiApi.INSTANCE.RegEnumValueW(h, i, nm, nl,
                            null,
                            new com.sun.jna.ptr.IntByReference(), null,
                            new com.sun.jna.ptr.IntByReference());
                    if (st != 0) break;
                    int n = Math.max(0, Math.min(520, nl.getValue()));
                    String name = n > 0 ? wideString(nm, n * 2) : "";
                    if (name.isEmpty()) continue;
                    int dw = regDword(h, name);
                    if (dw < 0) continue;
                    m.put(name, (dw & 0xFF) == 0xFF);
                }
            } finally {
                if (nm != null) { try { nm.close(); } catch (Throwable ignored) { } }
                AdvapiApi.INSTANCE.RegCloseKey(h);
            }
        } catch (Throwable ignored) { }
        return m;
    }

    /** 枚举一个 Run 键下的所有值 */
    private void collectRunKey(String key, String label,
                               java.util.Map<String, Boolean> approved,
                               java.util.Set<String> seen, UiTablePage p) {
        try {
            Object[] sp = splitRegPath(key);
            Pointer hk = (Pointer) sp[0];
            com.sun.jna.ptr.IntByReference res = new com.sun.jna.ptr.IntByReference();
            if (AdvapiApi.INSTANCE.RegOpenKeyExW(hk, (String) sp[1], 0, KEY_READ, res) != 0) return;
            Pointer h = new Pointer(res.getValue());
            com.sun.jna.Memory nm = null;
            try {
                nm = new com.sun.jna.Memory(520 * 2);
                for (int i = 0; ; i++) {
                    com.sun.jna.ptr.IntByReference nl = new com.sun.jna.ptr.IntByReference(520);
                    // lpReserved 必须为 NULL（见 collectServiceKeys 里的说明）
                    int st = AdvapiApi.INSTANCE.RegEnumValueW(h, i, nm, nl,
                            null,
                            new com.sun.jna.ptr.IntByReference(), null,
                            new com.sun.jna.ptr.IntByReference());
                    if (st != 0) break;
                    int n = Math.max(0, Math.min(520, nl.getValue()));
                    String name = n > 0 ? wideString(nm, n * 2) : "";
                    if (name.isEmpty() || !seen.add(name)) continue;
                    String cmd = regStringValue(h, name);
                    if (cmd == null || cmd.isEmpty()) cmd = "--";
                    Boolean en = approved.get(name);
                    StartupEntry se = new StartupEntry();
                    se.name = name; se.command = cmd; se.source = label;
                    se.enabled = (en == null || en);
                    se.editable = "HKCU".equals(label);
                    p.add(new String[]{se.name, se.command,
                            se.enabled ? t("已启用", "Enabled") : t("已禁用", "Disabled"), label},
                            se.source, se);
                }
            } finally {
                if (nm != null) { try { nm.close(); } catch (Throwable ignored) { } }
                AdvapiApi.INSTANCE.RegCloseKey(h);
            }
        } catch (Throwable ignored) { }
    }

    /** Win7 兼容：把禁用时备份到 HKCU\Software\PolarStar\StartupBackup 的启动项列回列表 */
    private void collectStartupBackups(java.util.Set<String> seen, UiTablePage p) {
        try {
            com.sun.jna.ptr.IntByReference res = new com.sun.jna.ptr.IntByReference();
            if (AdvapiApi.INSTANCE.RegOpenKeyExW(HKEY_CURRENT_USER,
                    "Software\\PolarStar\\StartupBackup", 0, KEY_READ, res) != 0) return;
            Pointer h = new Pointer(res.getValue());
            com.sun.jna.Memory nm = null;
            try {
                nm = new com.sun.jna.Memory(520 * 2);
                for (int i = 0; ; i++) {
                    com.sun.jna.ptr.IntByReference nl = new com.sun.jna.ptr.IntByReference(520);
                    int st = AdvapiApi.INSTANCE.RegEnumValueW(h, i, nm, nl, null,
                            new com.sun.jna.ptr.IntByReference(), null,
                            new com.sun.jna.ptr.IntByReference());
                    if (st != 0) break;
                    int n = Math.max(0, Math.min(520, nl.getValue()));
                    String name = n > 0 ? wideString(nm, n * 2) : "";
                    if (name.isEmpty() || !seen.add(name)) continue;
                    String cmd = regStringValue(h, name);
                    if (cmd == null || cmd.isEmpty()) cmd = "--";
                    StartupEntry se = new StartupEntry();
                    se.name = name; se.command = cmd; se.source = "HKCU";
                    se.enabled = false; se.editable = true;
                    p.add(new String[]{se.name, se.command,
                            t("已禁用", "Disabled"), "HKCU"}, se.source, se);
                }
            } finally {
                if (nm != null) { try { nm.close(); } catch (Throwable ignored) { } }
                AdvapiApi.INSTANCE.RegCloseKey(h);
            }
        } catch (Throwable ignored) { }
    }

    /** 启动文件夹：用户级 + 机器级 */
    private void collectStartupFolders(java.util.Set<String> seen, UiTablePage p) {
        String[] roots = {System.getenv("APPDATA"), System.getenv("ProgramData")};
        for (String root : roots) {
            if (root == null) continue;
            java.io.File dir = new java.io.File(root,
                    "Microsoft\\Windows\\Start Menu\\Programs\\Startup");
            java.io.File[] fs = dir.listFiles();
            if (fs == null) continue;
            for (java.io.File f : fs) {
                if (!f.isFile() || !seen.add(f.getName())) continue;
                StartupEntry se = new StartupEntry();
                se.name = f.getName(); se.command = f.getAbsolutePath();
                se.source = "Startup"; se.enabled = true; se.editable = true;
                p.add(new String[]{se.name, se.command, t("已启用", "Enabled"),
                        t("启动文件夹", "Startup folder")}, se.source, se);
            }
        }
    }

    /**
     * 启用 / 禁用启动项：改写 HKCU 的 StartupApproved。
     * 返回 null 表示成功，否则返回给用户的失败原因。
     */
    private String toggleStartup(StartupEntry se) {
        if (se == null) return t("未选中任何启动项", "No startup entry selected");
        if ("Startup".equals(se.source))
            return t("启动文件夹里的项，请直接删除该文件来禁用",
                    "To disable a Startup-folder entry, delete its file instead");
        if (!"HKCU".equals(se.source))
            return t("机器级启动项需要管理员权限，请以管理员身份运行本程序",
                    "A machine-wide entry needs elevation; run as administrator");
        boolean enable = !se.enabled;
        // Windows 7 没有 StartupApproved\Run 机制（Win8+ 才引入），
        // 改走「备份到 HKCU\Software\PolarStar\StartupBackup + 从 Run 删除」的兼容路径。
        if (isWindows7()) return toggleStartupWin7(se, enable);
        try {
            com.sun.jna.ptr.IntByReference res = new com.sun.jna.ptr.IntByReference();
            if (AdvapiApi.INSTANCE.RegOpenKeyExW(HKEY_CURRENT_USER,
                    "Software\\Microsoft\\Windows\\CurrentVersion\\StartupApproved\\Run",
                    0, KEY_READ | 0x20006, res) != 0)
                return t("无法打开注册表项", "Cannot open the registry key");
            Pointer h = new Pointer(res.getValue());
            try {
                byte[] dw = {(byte) (enable ? 0xFF : 0x00), 0, 0, 0};
                if (AdvapiApi.INSTANCE.RegSetValueExW(h, se.name, 0, 4, dw, 4) != 0)
                    return t("写入失败（可能需要管理员权限）",
                            "Write failed (may need elevation)");
                se.enabled = enable;
                return null;
            } finally {
                AdvapiApi.INSTANCE.RegCloseKey(h);
            }
        } catch (Throwable e) {
            return t("切换失败", "Toggle failed") + ": " + e;
        }
    }

    /**
     * Windows 7 启动项启用 / 禁用兼容实现。
     *
     * Win7 的任务管理器没有「启动」页，系统也不读取 StartupApproved\Run，
     * 因此禁用时把命令备份到 HKCU\Software\PolarStar\StartupBackup 后从 Run 键删除，
     * 启用时再从备份写回 Run 键；不破坏用户原有命令。
     */
    private String toggleStartupWin7(StartupEntry se, boolean enable) {
        final String RUN_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run";
        final String BACKUP_KEY = "Software\\PolarStar\\StartupBackup";
        try {
            if (!enable) {
                com.sun.jna.ptr.IntByReference res = new com.sun.jna.ptr.IntByReference();
                if (AdvapiApi.INSTANCE.RegOpenKeyExW(HKEY_CURRENT_USER, RUN_KEY, 0,
                        KEY_READ | 0x20006, res) != 0)
                    return t("无法打开注册表项", "Cannot open the registry key");
                Pointer h = new Pointer(res.getValue());
                try {
                    String cmd = regStringValue(h, se.name);
                    if (cmd == null || cmd.isEmpty()) cmd = se.command;
                    com.sun.jna.ptr.IntByReference bk = new com.sun.jna.ptr.IntByReference();
                    if (AdvapiApi.INSTANCE.RegCreateKeyExW(HKEY_CURRENT_USER, BACKUP_KEY, 0, null,
                            0, KEY_READ | 0x20006, null, bk, new int[1]) == 0) {
                        Pointer bh = new Pointer(bk.getValue());
                        try {
                            byte[] data = (cmd + "\0").getBytes(java.nio.charset.StandardCharsets.UTF_16LE);
                            AdvapiApi.INSTANCE.RegSetValueExW(bh, se.name, 0, 1, data, data.length);
                        } finally { AdvapiApi.INSTANCE.RegCloseKey(bh); }
                    }
                    int r = AdvapiApi.INSTANCE.RegDeleteValueW(h, se.name);
                    if (r != 0 && r != 2)
                        return t("写入失败（可能需要管理员权限）", "Write failed (may need elevation)");
                    se.enabled = false;
                    return null;
                } finally { AdvapiApi.INSTANCE.RegCloseKey(h); }
            } else {
                com.sun.jna.ptr.IntByReference bk = new com.sun.jna.ptr.IntByReference();
                if (AdvapiApi.INSTANCE.RegOpenKeyExW(HKEY_CURRENT_USER, BACKUP_KEY, 0, KEY_READ, bk) != 0)
                    return t("未找到禁用前的启动命令备份", "No startup command backup found");
                Pointer bh = new Pointer(bk.getValue());
                String cmd;
                try { cmd = regStringValue(bh, se.name); } finally { AdvapiApi.INSTANCE.RegCloseKey(bh); }
                if (cmd == null || cmd.isEmpty()) cmd = se.command;
                com.sun.jna.ptr.IntByReference res = new com.sun.jna.ptr.IntByReference();
                if (AdvapiApi.INSTANCE.RegOpenKeyExW(HKEY_CURRENT_USER, RUN_KEY, 0,
                        KEY_READ | 0x20006, res) != 0)
                    return t("无法打开注册表项", "Cannot open the registry key");
                Pointer h = new Pointer(res.getValue());
                try {
                    byte[] data = (cmd + "\0").getBytes(java.nio.charset.StandardCharsets.UTF_16LE);
                    if (AdvapiApi.INSTANCE.RegSetValueExW(h, se.name, 0, 1, data, data.length) != 0)
                        return t("写入失败（可能需要管理员权限）",
                                "Write failed (may need elevation)");
                    // 写回成功后再清理备份，避免写回失败时丢失原命令
                    com.sun.jna.ptr.IntByReference bk2 = new com.sun.jna.ptr.IntByReference();
                    if (AdvapiApi.INSTANCE.RegOpenKeyExW(HKEY_CURRENT_USER, BACKUP_KEY, 0,
                            KEY_READ | 0x20006, bk2) == 0) {
                        Pointer bh2 = new Pointer(bk2.getValue());
                        try { AdvapiApi.INSTANCE.RegDeleteValueW(bh2, se.name); }
                        finally { AdvapiApi.INSTANCE.RegCloseKey(bh2); }
                    }
                    se.enabled = true;
                    return null;
                } finally { AdvapiApi.INSTANCE.RegCloseKey(h); }
            }
        } catch (Throwable e) {
            return t("切换失败", "Toggle failed") + ": " + e;
        }
    }

    // ==================================================================
    // 服务页
    //
    // 服务名 / 显示名 / 启动类型 / 类型 / 可执行路径都来自注册表
    // SYSTEM\CurrentControlSet\Services，实时状态走 SCM。
    // 刻意不用 EnumServicesStatusEx：SERVICE_STATUS_PROCESS 里有指针字段，
    // 64 位与 32 位下偏移不同，硬编码偏移极易读错；逐个 OpenService 更稳。
    // ==================================================================
    private UiTablePage buildServicesPage() {
        UiTablePage p = new UiTablePage(t("服务", "Services"),
                t("来自注册表与服务控制管理器（SCM）",
                        "From the registry and the Service Control Manager"),
                new String[]{t("名称", "Name"), t("状态", "Status"),
                        t("启动类型", "Start"), t("类型", "Type")},
                new double[]{1.6, 1.0, 0.8, 0.7});
        java.util.List<ServiceEntry> list = new java.util.ArrayList<>();
        collectServiceKeys(list);
        if (list.isEmpty()) {
            p.add(new String[]{t("（无可用服务信息）", "(no service info)")}, "", null);
            return p;
        }
        java.util.Map<String, ServiceLive> states = queryAllServiceStates();
        for (ServiceEntry se : list) {
            ServiceLive st = states.get(se.name);
            if (st != null) {
                se.state = st.state; se.pid = st.pid;
                if (st.display != null && !st.display.isEmpty()) se.display = st.display;
            }
            se.status = se.state < 0 ? t("未授权", "No access") : serviceStateText(se.state);
            p.add(new String[]{se.display, se.status, se.startType, se.type},
                    se.image, se);
        }
        return p;
    }

    /** EnumServicesStatusExW 返回的单个服务实时信息 */
    private static final class ServiceLive {
        int state = -1, pid = -1;
        String display;
    }

    /**
     * 一次 EnumServicesStatusExW 拿到全部服务实时状态与已解析的显示名。
     * 逐个 OpenServiceW + QueryServiceStatus 要数百次跨进程调用，既慢又容易触发权限/策略限制。
     */
    private java.util.Map<String, ServiceLive> queryAllServiceStates() {
        java.util.Map<String, ServiceLive> map = new java.util.HashMap<>();
        try {
            Pointer scm = AdvapiApi.INSTANCE.OpenSCManagerW(null, null, 0x0005); // CONNECT | ENUMERATE_SERVICE
            if (scm == null || scm == Pointer.NULL) return map;
            try {
                com.sun.jna.ptr.IntByReference need = new com.sun.jna.ptr.IntByReference();
                com.sun.jna.ptr.IntByReference ret = new com.sun.jna.ptr.IntByReference();
                com.sun.jna.ptr.IntByReference resume = new com.sun.jna.ptr.IntByReference();
                int flags = 0x30 | 0x3;  // SERVICE_WIN32 | SERVICE_DRIVER
                AdvapiApi.INSTANCE.EnumServicesStatusExW(scm, 0, flags, 3,
                        null, 0, need, ret, resume, null);
                int size = need.getValue();
                if (size <= 0 || size > 16 * 1024 * 1024) return map;
                com.sun.jna.Memory buf = new com.sun.jna.Memory(size);
                try {
                    ret.setValue(0);
                    resume.setValue(0);
                    if (!AdvapiApi.INSTANCE.EnumServicesStatusExW(scm, 0, flags, 3,
                            buf, size, need, ret, resume, null)) return map;
                    int ptrSize = com.sun.jna.Native.POINTER_SIZE;
                    int stride = ptrSize == 8 ? 56 : 44;  // ENUM_SERVICE_STATUS_PROCESS 按指针对齐
                    int count = ret.getValue();
                    for (int i = 0; i < count; i++) {
                        int base = i * stride;
                        if (base + stride > size) break;
                        long v = ptrSize == 8 ? buf.getLong(base) : (buf.getInt(base) & 0xFFFFFFFFL);
                        // Win10/11 实际写入的是指向缓冲内部的绝对地址，少数系统为相对偏移
                        long baseAddr = com.sun.jna.Pointer.nativeValue(buf);
                        int off;
                        if (v >= baseAddr && v < baseAddr + size) off = (int) (v - baseAddr);
                        else if (v > 0 && v < size) off = (int) v;
                        else continue;
                        String name = wideStringAtOffset(buf, off);
                        if (name.isEmpty()) continue;
                        long dispAddr = ptrSize == 8 ? buf.getLong(base + 8) : (buf.getInt(base + 4) & 0xFFFFFFFFL);
                        int dispOff = (dispAddr >= baseAddr && dispAddr < baseAddr + size)
                                ? (int) (dispAddr - baseAddr)
                                : (dispAddr > 0 && dispAddr < size ? (int) dispAddr : -1);
                        ServiceLive sl = new ServiceLive();
                        int stBase = base + ptrSize * 2;
                        sl.state = buf.getInt(stBase + 4);
                        sl.pid = buf.getInt(stBase + 28);
                        sl.display = dispOff >= 0 ? wideStringAtOffset(buf, dispOff) : "";
                        map.put(name, sl);
                    }
                } finally {
                    buf.close();
                }
            } finally {
                AdvapiApi.INSTANCE.CloseServiceHandle(scm);
            }
        } catch (Throwable ignored) { }
        return map;
    }

    /** EnumServicesStatusExW 缓冲里的宽字符串：指针指向缓冲内部，需按剩余字节安全截断 */
    private static String wideStringAtOffset(com.sun.jna.Memory buf, int offset) {
        int max = Math.min(256, (int) buf.size() - offset);
        if (max < 2) return "";
        byte[] raw = buf.getByteArray(offset, max & ~1);
        String s = new String(raw, java.nio.charset.StandardCharsets.UTF_16LE);
        int z = s.indexOf('\0');
        return (z >= 0 ? s.substring(0, z) : s).trim();
    }

    private void collectServiceKeys(java.util.List<ServiceEntry> out) {
        try {
            com.sun.jna.ptr.IntByReference res = new com.sun.jna.ptr.IntByReference();
            if (AdvapiApi.INSTANCE.RegOpenKeyExW(HKEY_LOCAL_MACHINE,
                    "SYSTEM\\CurrentControlSet\\Services", 0, KEY_READ, res) != 0) return;
            Pointer h = new Pointer(res.getValue());
            com.sun.jna.Memory nm = null;
            try {
                nm = new com.sun.jna.Memory(520 * 2);
                for (int i = 0; ; i++) {
                    com.sun.jna.ptr.IntByReference nl = new com.sun.jna.ptr.IntByReference(520);
                    // lpName / lpcchName 是第 3、4 参数；lpReserved 必须为 NULL。
                    int st = AdvapiApi.INSTANCE.RegEnumKeyExW(h, i,
                            nm, nl, null,
                            null, null, null);
                    if (st != 0) break;
                    int n = Math.max(0, Math.min(520, nl.getValue()));
                    String key = n > 0 ? wideString(nm, n * 2) : "";
                    if (key.isEmpty()) continue;
                    com.sun.jna.ptr.IntByReference res2 = new com.sun.jna.ptr.IntByReference();
                    if (AdvapiApi.INSTANCE.RegOpenKeyExW(h, key, 0, KEY_READ, res2) != 0) continue;
                    Pointer sub = new Pointer(res2.getValue());
                    try {
                        int type = regDword(sub, "Type");
                        int start = regDword(sub, "Start");
                        // Services 键下混杂非服务配置子键，只保留有合法 Type/Start 的真实服务与驱动
                        if ((type & (0x1 | 0x2 | 0x10 | 0x20)) == 0 || start < 0 || start > 4) continue;
                        String disp = regStringValue(sub, "DisplayName");
                        if (disp == null || disp.isEmpty()) disp = key;
                        ServiceEntry se = new ServiceEntry();
                        se.name = key; se.display = disp;
                        se.start = start; se.state = -1;
                        se.startType = serviceStartText(start);
                        se.type = serviceTypeText(type);
                        se.image = regStringValue(sub, "ImagePath");
                        out.add(se);
                    } finally {
                        AdvapiApi.INSTANCE.RegCloseKey(sub);
                    }
                }
            } finally {
                if (nm != null) { try { nm.close(); } catch (Throwable ignored) { } }
                AdvapiApi.INSTANCE.RegCloseKey(h);
            }
        } catch (Throwable ignored) { }
    }

    /**
     * 启动 / 停止 / 重启服务。返回 null 表示成功，否则返回给用户看的原因。
     * 每次操作都重新开句柄——SCM 句柄跨刷新会过期。
     */
    private String controlService(ServiceEntry se, String action) {
        if (se == null) return t("未选中任何服务", "No service selected");
        Pointer scm = AdvapiApi.INSTANCE.OpenSCManagerW(null, null, 0xF003F);
        if (scm == null || scm == Pointer.NULL)
            return t("无法打开服务控制管理器（需要管理员权限）",
                    "Cannot open the Service Control Manager (elevation required)");
        try {
            Pointer h = AdvapiApi.INSTANCE.OpenServiceW(scm, se.name,
                    0x0020 | 0x0010 | 0x0004);   // START | STOP | QUERY_STATUS
            if (h == null || h == Pointer.NULL)
                return t("无法打开服务「" + se.display + "」（需要管理员权限）",
                        "Cannot open the service (elevation required)");
            try {
                if ("restart".equals(action)) {
                    stopServiceHandle(h);
                    try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                }
                if ("start".equals(action) || "restart".equals(action)) {
                    if (!AdvapiApi.INSTANCE.StartServiceW(h, 0, null))
                        return t("启动失败（错误码 " + lastWinError() + "）",
                                "Start failed (error " + lastWinError() + ")");
                } else if ("stop".equals(action)) {
                    if (!stopServiceHandle(h))
                        return t("停止失败（错误码 " + lastWinError() + "）",
                                "Stop failed (error " + lastWinError() + ")");
                }
                return null;
            } finally {
                AdvapiApi.INSTANCE.CloseServiceHandle(h);
            }
        } catch (Throwable e) {
            return t("操作失败", "Operation failed") + ": " + e;
        }
    }

    /** SERVICE_CONTROL_STOP，并最多等 4 秒确认真的停了 */
    private boolean stopServiceHandle(Pointer h) {
        com.sun.jna.Memory st = null;
        try {
            st = new com.sun.jna.Memory(24);
            st.clear();
            if (!AdvapiApi.INSTANCE.ControlService(h, 1, st)) return false;
            for (int i = 0; i < 40; i++) {
                try { Thread.sleep(100); } catch (InterruptedException ignored) { }
                st.clear();
                if (!AdvapiApi.INSTANCE.QueryServiceStatus(h, st)) break;
                if (st.getInt(4) == 1) return true;   // SERVICE_STOPPED
            }
            return true;
        } catch (Throwable ignored) { return false; }
        finally { if (st != null) { try { st.close(); } catch (Throwable ignored) { } } }
    }

    private String serviceStateText(int s) {
        switch (s) {
            case 1: return t("已停止", "Stopped");
            case 2: return t("启动中", "Start pending");
            case 3: return t("停止中", "Stop pending");
            case 4: return t("正在运行", "Running");
            default: return "--";
        }
    }

    private String serviceStartText(int s) {
        switch (s) {
            case 0: return t("启动", "Boot");
            case 1: return t("系统", "System");
            case 2: return t("自动", "Automatic");
            case 3: return t("手动", "Manual");
            case 4: return t("禁用", "Disabled");
            default: return "--";
        }
    }

    private String serviceTypeText(int type) {
        // Win32 SERVICE_TYPE 位标志
        if ((type & 0x10) != 0) return t("独立进程", "Own process");
        if ((type & 0x20) != 0) return t("共享进程", "Share process");
        if ((type & 0x1) != 0) return t("内核驱动", "Kernel driver");
        if ((type & 0x2) != 0) return t("文件系统驱动", "FS driver");
        return "--";
    }

    // ==================================================================
    // 用户页
    //
    // 用 WTS API 逐个会话号查询用户名，取到名字才显示。
    // 会话 0 没有用户名，这样自然被过滤掉，不需要额外的判断逻辑。
    // ==================================================================
    private UiTablePage buildUsersPage() {
        UiTablePage p = new UiTablePage(t("用户", "Users"),
                t("当前登录的会话", "Currently signed-in sessions"),
                new String[]{t("名称", "Name"), t("会话", "Session"),
                        t("登录时长", "Logon time"), t("状态", "Status")},
                new double[]{1.5, 0.8, 1.1, 0.9});
        long now = System.currentTimeMillis();
        for (int sid = 0; sid < 64; sid++) {
            String user = wtsString(sid, WTSUserName);
            if (user == null || user.isEmpty()) continue;
            UserSession us = new UserSession();
            us.id = sid; us.user = user;
            String dom = wtsString(sid, WTSDomainName);
            us.domain = (dom == null || dom.isEmpty()) ? "" : dom;
            int state = wtsInt(sid, WTSConnectState);
            us.state = userStateText(state, sid == wtsConsoleSession());
            long ticks = wtsLogonTicks(sid);
            if (ticks <= 0) ticks = sessionLogonFallback(sid);
            us.logon = ticks > 0 ? fmtElapsed(now - ticks) : "--";
            p.add(new String[]{us.domain.isEmpty() ? us.user : us.domain + "\\" + us.user,
                            t("会话", "Session") + " " + sid, us.logon, us.state},
                    "", us);
        }
        if (p.rows.isEmpty()) {
            p.add(new String[]{t("（未查询到登录会话）", "(no signed-in session)")}, "", null);
        }
        return p;
    }

    /** WTS_CONNECTSTATE_CLASS 枚举 */
    private String userStateText(int state, boolean console) {
        switch (state) {
            case 0: return t("已连接", "Active") + (console ? " · " + t("控制台", "console") : "");
            case 1: return t("已断开", "Disconnected");
            case 2: return t("传入中", "Incoming");
            case 3: return t("重连中", "Reconnecting");
            case 4: return t("离线", "Offline");
            case 5: return t("侦听", "Listen");
            case 6: return t("关机中", "Shutdown");
            case 7: return t("已注销", "Down");
            default: return t("未知", "Unknown");
        }
    }

    /** 读 WTS 返回的 4 字节整型信息（如 WTSConnectState） */
    private int wtsInt(int sid, int infoClass) {
        com.sun.jna.ptr.IntByReference cb = new com.sun.jna.ptr.IntByReference();
        com.sun.jna.ptr.PointerByReference buf = new com.sun.jna.ptr.PointerByReference();
        try {
            if (!WtsApi.INSTANCE.WTSQuerySessionInformationW(Pointer.NULL, sid, infoClass, buf, cb))
                return -1;
            Pointer p = buf.getValue();
            return (p == null || cb.getValue() < 4) ? -1 : p.getInt(0);
        } catch (Throwable ignored) { return -1; }
        finally {
            Pointer p = buf.getValue();
            if (p != null && p != Pointer.NULL) {
                try { WtsApi.INSTANCE.WTSFreeMemory(p); } catch (Throwable ignored) { }
            }
        }
    }

    private String wtsString(int sid, int infoClass) {
        try {
            com.sun.jna.ptr.IntByReference cb = new com.sun.jna.ptr.IntByReference();
            com.sun.jna.ptr.PointerByReference buf = new com.sun.jna.ptr.PointerByReference();
            if (!WtsApi.INSTANCE.WTSQuerySessionInformationW(Pointer.NULL, sid, infoClass, buf, cb))
                return null;
            Pointer p = buf.getValue();
            if (p == null) return null;
            try {
                return wideString(p, cb.getValue());
            } finally {
                WtsApi.INSTANCE.WTSFreeMemory(p);
            }
        } catch (Throwable ignored) { return null; }
    }

    /** WTSLogonTime 返回 FILETIME（1601 起算的 100ns 滴答），换算成 epoch 毫秒 */
    private long wtsLogonTicks(int sid) {
        com.sun.jna.ptr.IntByReference cb = new com.sun.jna.ptr.IntByReference();
        com.sun.jna.ptr.PointerByReference buf = new com.sun.jna.ptr.PointerByReference();
        try {
            if (!WtsApi.INSTANCE.WTSQuerySessionInformationW(Pointer.NULL, sid, WTSLogonTime, buf, cb))
                return -1;
            Pointer p = buf.getValue();
            if (p == null || cb.getValue() < 8) return -1;
            long ft = (p.getInt(0) & 0xFFFFFFFFL) | ((p.getInt(4) & 0xFFFFFFFFL) << 32);
            if (ft <= 0L) return -1;
            return (ft - 116444736000000000L) / 10000L;
        } catch (Throwable ignored) { return -1; }
        finally {
            Pointer p = buf.getValue();
            if (p != null && p != Pointer.NULL) {
                try { WtsApi.INSTANCE.WTSFreeMemory(p); } catch (Throwable ignored) { }
            }
        }
    }

    /**
     * WTSLogonTime 在部分会话/精简系统上返回 ERROR_NOT_SUPPORTED(50)，
     * 此时用该会话内最早启动的 explorer.exe（或任意用户进程）创建时间估算登录时长。
     */
    private long sessionLogonFallback(int sid) {
        try {
            java.util.Map<Integer, ProcSnap> snap = snapshotProcesses();
            if (snap == null || snap.isEmpty()) return -1;
            long best = -1;
            java.util.List<Integer> candidates = new java.util.ArrayList<>();
            for (java.util.Map.Entry<Integer, ProcSnap> en : snap.entrySet()) {
                ProcSnap ps = en.getValue();
                if (ps.sessionId == sid && "explorer.exe".equalsIgnoreCase(ps.name)) candidates.add(en.getKey());
            }
            if (candidates.isEmpty()) {
                for (java.util.Map.Entry<Integer, ProcSnap> en : snap.entrySet())
                    if (en.getValue().sessionId == sid) candidates.add(en.getKey());
            }
            com.sun.jna.Memory cr = new com.sun.jna.Memory(8);
            com.sun.jna.Memory ex = new com.sun.jna.Memory(8);
            com.sun.jna.Memory k = new com.sun.jna.Memory(8);
            com.sun.jna.Memory u = new com.sun.jna.Memory(8);
            try {
                for (int pid : candidates) {
                    Pointer h = Kernel32Api.INSTANCE.OpenProcess(0x1000, false, pid);
                    if (h == null || h == Pointer.NULL) continue;
                    try {
                        cr.clear();
                        if (!Kernel32Api.INSTANCE.GetProcessTimes(h, cr, ex, k, u)) continue;
                        long ft = (cr.getInt(0) & 0xFFFFFFFFL) | ((cr.getInt(4) & 0xFFFFFFFFL) << 32);
                        long ms = (ft - 116444736000000000L) / 10000L;
                        if (ms > 0 && (best < 0 || ms < best)) best = ms;
                    } finally {
                        Kernel32Api.INSTANCE.CloseHandle(h);
                    }
                }
            } finally {
                cr.close(); ex.close(); k.close(); u.close();
            }
            return best;
        } catch (Throwable ignored) { return -1; }
    }

    private int wtsConsoleSession() {
        try { return User32WinApi.INSTANCE.WTSGetActiveConsoleSessionId(); }
        catch (Throwable ignored) { return -1; }
    }

    // ---- 用户页操作 ----

    /** 锁定工作站：整个桌面锁屏，不针对某个用户 */
    private String lockWorkStation() {
        try {
            User32WinApi.INSTANCE.LockWorkStation();
            return null;
        } catch (Throwable e) {
            return t("锁定失败", "Lock failed") + ": " + e;
        }
    }

    /** 注销指定会话 */
    private String signOutSession(UserSession us) {
        if (us == null) return t("未选中任何用户", "No user selected");
        try {
            if (!WtsApi.INSTANCE.WTSLogoffSession(Pointer.NULL, us.id, true))
                return t("注销失败（错误码 " + lastWinError() + "）",
                        "Sign out failed (error " + lastWinError() + ")");
            return null;
        } catch (Throwable e) {
            return t("注销失败", "Sign out failed") + ": " + e;
        }
    }

    /** 关机 / 重启：EWX_SHUTDOWN / EWX_REBOOT，都带 EWX_FORCE */
    private String powerAction(String kind) {
        int flags = "restart".equals(kind) ? (EWX_REBOOT | EWX_FORCE) : (EWX_SHUTDOWN | EWX_FORCE);
        try {
            if (!User32WinApi.INSTANCE.ExitWindowsEx(flags, 0))
                return t("操作失败（错误码 " + lastWinError() + "）",
                        "Operation failed (error " + lastWinError() + ")");
            return null;
        } catch (Throwable e) {
            return t("操作失败", "Operation failed") + ": " + e;
        }
    }

    private static long lastWinError() {
        try { return com.sun.jna.Native.getLastError(); } catch (Throwable ignored) { return -1; }
    }

    /** 登录时长：与开机时长同一格式 */
    private String fmtElapsed(long ms) {
        if (ms < 0) return "--";
        long s = ms / 1000;
        long d = s / 86400, h = (s % 86400) / 3600, m = (s % 3600) / 60;
        if (d > 0) return d + "d " + h + "h";
        if (h > 0) return h + "h " + m + "m";
        return m + "m";
    }

    // ==================================================================
    // 三个新页面的数据缓存。由定时器在后台线程重建后整体换指针，
    // 绘制线程始终拿到一个完整对象，不会出现半更新状态。
    // ==================================================================
    static volatile UiTablePage pageStartup, pageServices, pageUsers;
    static volatile long uiPageStamp = 0;

    /** 由定时器调用：三个页面都重建一次。放在后台线程，服务页要枚举注册表与 SCM */
    void refreshUiPages() {
        try {
            UiTablePage a = buildStartupPage();
            UiTablePage b = buildServicesPage();
            UiTablePage c = buildUsersPage();
            pageStartup = a; pageServices = b; pageUsers = c;
            uiPageStamp = System.currentTimeMillis();
            SwingUtilities.invokeLater(this::repaint);
        } catch (Throwable ignored) { }
    }

    /** 服务页副标题用：正在运行的服务数 */
    private int serviceRunningCount() {
        if (pageServices == null) return 0;
        int n = 0;
        for (UiTableRow r : pageServices.rows) {
            if (r.target instanceof ServiceEntry && ((ServiceEntry) r.target).state == 4) n++;
        }
        return n;
    }

    // ==================================================================
    // 注册表取值的小工具
    // ==================================================================
    /** 读 REG_DWORD；valueName 为 null 表示读键的默认值 */
    private int regDword(Pointer h, String valueName) {
        com.sun.jna.Memory buf = null;
        try {
            com.sun.jna.ptr.IntByReference tv = new com.sun.jna.ptr.IntByReference();
            com.sun.jna.ptr.IntByReference cb = new com.sun.jna.ptr.IntByReference();
            // lpReserved 必须为 NULL，传任何非空指针都会得到 ERROR_INVALID_PARAMETER(87)
            if (AdvapiApi.INSTANCE.RegQueryValueExW(h, valueName,
                    null, tv, null, cb) != 0) return -1;
            if (cb.getValue() < 4) return -1;
            buf = new com.sun.jna.Memory(12);
            buf.clear();
            com.sun.jna.ptr.IntByReference cb2 = new com.sun.jna.ptr.IntByReference(12);
            if (AdvapiApi.INSTANCE.RegQueryValueExW(h, valueName,
                    null, tv, buf, cb2) != 0) return -1;
            return buf.getInt(0);
        } catch (Throwable ignored) { return -1; }
        finally { if (buf != null) { try { buf.close(); } catch (Throwable ignored) { } } }
    }

    /**
     * 从原生内存解出宽字符串。
     *
     * 不能用 Pointer.getString(offset, "UTF-16LE")：JNA 是按**字节**扫零当终止符，
     * 而宽字符串第一个字符的高字节本身就是 00，于是只读到 1 个字节，解出 U+FFFD
     * （界面上显示成「?」）。实测字节完全正确，错的只是这一步解码——
     * 与 regStringViaJna 早就改用 getByteArray 自解码是同一个原因。
     *
     * @param byteLen 可用字节数（UTF-16 每个字符 2 字节）
     */
    private static String wideString(Pointer p, int byteLen) {
        if (p == null || byteLen <= 0) return "";
        try {
            byte[] raw = p.getByteArray(0, byteLen & ~1);
            return new String(raw, "UTF-16LE").trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 读 REG_SZ / REG_EXPAND_SZ */
    private String regStringValue(Pointer h, String valueName) {
        com.sun.jna.Memory buf = null;
        try {
            com.sun.jna.ptr.IntByReference tv = new com.sun.jna.ptr.IntByReference();
            com.sun.jna.ptr.IntByReference cb = new com.sun.jna.ptr.IntByReference();
            if (AdvapiApi.INSTANCE.RegQueryValueExW(h, valueName,
                    null, tv, null, cb) != 0) return null;
            if (cb.getValue() <= 0) return null;
            buf = new com.sun.jna.Memory(cb.getValue() + 8);
            buf.clear();
            com.sun.jna.ptr.IntByReference cb2 = new com.sun.jna.ptr.IntByReference(cb.getValue() + 8);
            if (AdvapiApi.INSTANCE.RegQueryValueExW(h, valueName,
                    null, tv, buf, cb2) != 0) return null;
            return wideString(buf, cb2.getValue());
        } catch (Throwable ignored) { return null; }
        finally { if (buf != null) { try { buf.close(); } catch (Throwable ignored) { } } }
    }

    // ==================================================================
    // 自绘画布：固定逻辑坐标 960x540，渲染时整体等比缩放
    // ==================================================================
    class DashPanel extends JPanel {
        /** 切页过渡用的主区静态快照缓存：每帧只做一次贴图 + 透明度，避免重复绘制整页图表 */
        private BufferedImage ui2TransCache;
        private int ui2TransCachePage = -1, ui2TransCacheW = -1, ui2TransCacheH = -1;
        private Theme ui2TransCacheTheme;

        @Override public Dimension getPreferredSize() { return new Dimension(LW, LH); }

        DashPanel() {
            setOpaque(false);
            MouseAdapter ma = new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    // 右键：弹出上下文菜单
                    if (SwingUtilities.isRightMouseButton(e) || e.getButton() == MouseEvent.BUTTON3) {
                        syncLayout();
                        double hx = (e.getX() - viewOx) / viewScale;
                        double hy = (e.getY() - viewOy) / viewScale;
                        // WinUI 进程页：右键点中某一行 → 进程行操作菜单
                        if (ui2Selected == UI2_PAGE_PROCS) {
                            Proc pr = procRowAt(hx, hy);
                            if (pr != null) { showProcRowMenu(e, pr); return; }
                        }
                        showContextMenu(e);
                        return;
                    }
                    syncLayout();
                    double x = (e.getX() - viewOx) / viewScale;
                    double y = (e.getY() - viewOy) / viewScale;
                    // 左下角设置按钮已在 mousePressed 中打开，这里吞掉 click 避免二次触发
                    if (ui2SettingsRect().contains(x, y)) return;
                    // 刚才那一下点在滚动条上：不要再当成选中某一行
                    if (ui2SbClick) { ui2SbClick = false; return; }
                    // 菜单展开时优先命中菜单项
                    if (animMenu.shown > 0.02) {
                        for (int i = 0; i < MENU_ITEM_COUNT; i++) {
                            if (menuItemRect(i).contains(x, y)) { runMenuItem(i); return; }
                        }
                        if (menuRect().contains(x, y)) return;   // 点菜单留白：吞掉
                        closeMenu();                              // 点菜单外：收起
                        return;
                    }
                    if (btnMenuRect().contains(x, y)) { openMenu(); return; }
                    {
                        // WinUI 性能中心：点击左侧设备列切换主图
                        for (int i = 0; i < UI2_PAGE_COUNT; i++) {
                            if (ui2DeviceRect(i).contains(x, y)) {
                                selectUi2Device(i);
                                return;
                            }
                        }
                        // 表格页（启动应用 / 服务 / 用户）：动作按钮、列头排序、行选中
                        if (ui2Selected >= UI2_PAGE_STARTUP) {
                            ui2TableClick(x, y);
                            return;
                        }
                        // 进程页：右上「结束进程」按钮 + 行内快捷按钮 + 树形行交互
                        if (ui2Selected == 5) {
                            int rb = ui2ProcRowButtonAt(x, y);
                            if (rb >= 0) {
                                ProcRow rr = null;
                                for (ProcRow pr : ui2ProcRows())
                                    if (pr.key != null && pr.key.equals(ui2ProcSelKey)) { rr = pr; break; }
                                if (rr != null && rr.kind == 2 && rr.proc != null) {
                                    if (rb == 0) {
                                        if (!rr.protectedProc) endUi2SelectedProcess();
                                    } else if (rb == 1) {
                                        String err = openProcessFileLocation(rr.proc);
                                        if (err != null)
                                            showNotice(t("打开文件位置", "Open file location"), err);
                                    } else if (rb == 2) {
                                        showProcRowMenu(e, rr.proc);
                                    }
                                }
                                return;
                            }
                            if (ui2EndBtnRect().contains(x, y)) {
                                endUi2SelectedProcess();
                                return;
                            }
                            if (ui2RunBtnRect().contains(x, y)) {
                                showRunTaskDialog();
                                return;
                            }
                            // 顶部页签：切换大类
                            Rectangle[] tabs = ui2CatTabRects(ui2MainX() + 8, ui2MainW() - 16);
                            for (int i = 0; i < tabs.length; i++) {
                                tabs[i].y = ui2MainY() + 48 + 6;
                                if (tabs[i].contains(x, y)) {
                                    ui2ProcCat = i;
                                    ui2ProcSort = 0;
                                    ui2ProcScroll = 0;
                                    ui2ProcSelKey = null;
                                    getContentPane().repaint();
                                    return;
                                }
                            }
                            if (ui2ProcHeaderClick(x, y)) return;
                            ProcRow row = ui2ProcRowAt(x, y);
                            if (row != null) {
                                if (row.kind == 2) {
                                    if (e.getClickCount() == 2) {
                                        showProcessDetail(row.proc);
                                        return;
                                    }
                                    ui2ProcSelKey = row.key;
                                } else {
                                    // 分类行 / 应用分组行：点箭头展开收起，点其它位置选中
                                    int chevX = ui2MainX() + 14 + (row.kind == 1 ? 11 : 0);
                                    if (x >= chevX - 6 && x <= chevX + 16) {
                                        toggleProcNode(row);
                                    } else {
                                        ui2ProcSelKey = row.key;
                                    }
                                }
                                getContentPane().repaint();
                            }
                        }
                        return;
                    }
                }
                /** 按下：命中滚动条则开始拖动 / 翻页 */
                @Override public void mousePressed(MouseEvent e) {
                    // 设置按钮用 mousePressed 响应：鼠标按下后轻微移动不会产生 mouseClicked，
                    // 放在 mouseClicked 里会出现「点了没反应」
                    if (e.getButton() == MouseEvent.BUTTON1) {
                        syncLayout();
                        double px = (e.getX() - viewOx) / viewScale;
                        double py = (e.getY() - viewOy) / viewScale;
                        if (ui2SettingsRect().contains(px, py)) { openSettingsHub(); return; }
                    }
                    if (ui2Selected != 5) return;
                    syncLayout();
                    double x = (e.getX() - viewOx) / viewScale;
                    double y = (e.getY() - viewOy) / viewScale;
                    int[] geom = ui2ProcScrollGeom();
                    int rowTop = geom[0], listH = geom[1], total = geom[2];
                    if (total <= listH || listH <= 0) return;
                    int sbX = ui2MainX() + ui2MainW() - 16;
                    if (x < sbX || x > sbX + 16 || y < rowTop || y > rowTop + listH) return;
                    int sbH = listH;
                    int thumbH = Math.max(26, (int) (sbH * ((double) listH / total)));
                    int travel = Math.max(1, sbH - thumbH);
                    int thumbY = rowTop + (int) (travel
                            * ((double) ui2ProcScroll / Math.max(1, total - listH)));
                    if (y >= thumbY && y <= thumbY + thumbH) {
                        ui2SbDrag = true;
                        ui2SbDragOff = (int) y - thumbY;
                    } else if (y < thumbY) {
                        ui2ProcScroll = Math.max(0, ui2ProcScroll - listH);
                    } else {
                        ui2ProcScroll = Math.min(total - listH, ui2ProcScroll + listH);
                    }
                    ui2SbClick = true;
                    getContentPane().repaint();
                }
                /** 拖动滑块 */
                @Override public void mouseDragged(MouseEvent e) {
                    if (!ui2SbDrag) return;
                    syncLayout();
                    double y = (e.getY() - viewOy) / viewScale;
                    int[] geom = ui2ProcScrollGeom();
                    int rowTop = geom[0], listH = geom[1], total = geom[2];
                    if (total <= listH || listH <= 0) return;
                    int sbH = listH;
                    int thumbH = Math.max(26, (int) (sbH * ((double) listH / total)));
                    int travel = Math.max(1, sbH - thumbH);
                    double frac = (y - ui2SbDragOff - rowTop) / travel;
                    int scroll = (int) Math.round(frac * (total - listH));
                    ui2ProcScroll = Math.max(0, Math.min(total - listH, scroll));
                    getContentPane().repaint();
                }
                @Override public void mouseReleased(MouseEvent e) {
                    ui2SbDrag = false;
                }
                @Override public void mouseMoved(MouseEvent e) {
                    syncLayout();
                    double x = (e.getX() - viewOx) / viewScale;
                    double y = (e.getY() - viewOy) / viewScale;
                    boolean setHov = ui2SettingsRect().contains(x, y);
                    if (setHov != ui2SettingsHover) {
                        ui2SettingsHover = setHov;
                        getContentPane().repaint();
                    }
                    boolean on = false;
                    {
                        int dev = -1;
                        for (int i = 0; i < UI2_PAGE_COUNT; i++) {
                            if (ui2DeviceRect(i).contains(x, y)) { dev = i; break; }
                        }
                        if (dev != ui2Hover) {
                            ui2Hover = dev;
                            getContentPane().repaint();
                        }
                        int rhb = (ui2Selected == 5) ? ui2ProcRowButtonAt(x, y) : -1;
                        if (rhb != ui2RowBtnHover) {
                            ui2RowBtnHover = rhb;
                            getContentPane().repaint();
                        }
                        boolean hand = on || setHov || dev >= 0 || rhb >= 0 || animMenu.shown > 0.02;
                        setCursor(Cursor.getPredefinedCursor(hand
                                ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                        return;
                    }
                }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);

            // 进程列表滚轮滚动（仅当鼠标位于进程面板内）
            addMouseWheelListener(e -> {
                syncLayout();
                double x = (e.getX() - viewOx) / viewScale;
                double y = (e.getY() - viewOy) / viewScale;
                int dir = wheelDir(e);
                if (dir == 0) return;
                int step = dir * 3;
                // 表格页（启动应用 / 服务 / 用户）：滚轮浏览列表
                if (ui2Selected >= UI2_PAGE_STARTUP) {
                    int ty = ui2TblBodyTop();
                    int th = layout.h - 16 - ty;
                    if (x >= ui2MainX() && x <= ui2MainX() + ui2MainW()
                            && y >= ty && y <= ty + th) {
                        int next = Math.min(Math.max(0, ui2TblScroll + step * UI2_TBL_ROW_H),
                                ui2TblMaxScroll());
                        if (next != ui2TblScroll) {
                            ui2TblScroll = next;
                            getContentPane().repaint();
                        }
                        return;
                    }
                }
                // WinUI 进程页：滚轮浏览进程列表
                if (ui2Selected == 5) {
                    int ty = ui2MainY() + 48;
                    int th = layout.h - 16 - ty;
                    if (x >= ui2MainX() && x <= ui2MainX() + ui2MainW()
                            && y >= ty && y <= ty + th) {
                        int maxScroll = ui2ProcMaxScroll();
                        int next = Math.min(Math.max(0, ui2ProcScroll + step * UI2_CHILD_ROW_H), maxScroll);
                        if (next != ui2ProcScroll) {
                            ui2ProcScroll = next;
                            getContentPane().repaint();
                        }
                        return;
                    }
                }
                // CPU 线程面板：滚轮浏览线程列表
                Rectangle tr = threadRect();
                if (x >= tr.x && x <= tr.x + tr.width && y >= tr.y && y <= tr.y + tr.height) {
                    double[] loads = threadLoads;
                    if (loads == null) return;
                    int maxScroll = Math.max(0, loads.length - threadVisibleRows());
                    if (maxScroll <= 0) return;
                    int next = Math.min(Math.max(0, threadScroll + step), maxScroll);
                    if (next != threadScroll) {
                        threadScroll = next;
                        getContentPane().repaint();
                    }
                }
            });
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            // 字体平滑由右上角「字体」按钮控制：关=硬边缘（最锐利），开=抗锯齿（边缘柔和）
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    textAntialias ? RenderingHints.VALUE_TEXT_ANTIALIAS_ON
                                  : RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);

            int w = getWidth(), h = getHeight();
            // 背景按物理像素铺满自绘底图，避免宽高比与逻辑画布不同时留黑边。
            if (bgBase != null) g.drawImage(bgBase, 0, 0, w, h, this);
            else {
                g.setPaint(new GradientPaint(0, 0, theme.BG_TOP, 0, h, theme.BG_BOTTOM));
                g.fillRect(0, 0, w, h);
            }

            // 整体等比放大且铺满窗口：先按基准 960x540 求出缩放比 s，
            // 再把逻辑画布设为 w/s × h/s（与窗口同宽高比）——缩放后严丝合缝，
            // 既不拉伸变形、也不留上下黑边。面板、文字、曲线、图标一起按 s 放大。
            double s = Math.min(w / (double) LW, h / (double) LH);
            if (!Double.isFinite(s) || s <= 0) s = 1.0;
            viewScale = s;
            viewOx = 0;
            viewOy = 0;
            g.scale(s, s);

            computeLayout(Math.round((float) (w / s)), Math.round((float) (h / s)));
            drawDashboard(g);
            // 菜单浮层画在最上层，避免被面板/卡片覆盖
            if (animMenu.shown > 0.001) drawMenuOverlay(g);
            g.dispose();
        }

        private void drawDashboard(Graphics2D g) {
            // 唯一主题：WinUI · 云母（经典外观已彻底移除）
            drawWinUI(g);
        }

        /** 同色但带 alpha */
        private Color alpha(Color c, int a) {
            return new Color(c.getRed(), c.getGreen(), c.getBlue(), a);
        }

        // ==============================================================
        // WinUI · 性能中心（唯一主题：亚克力 + 多彩点缀）
        // 借鉴 Win11 任务管理器「左侧设备列 + 右侧大图 + 底部参数」的信息架构，
        // 原生亚克力让窗口背后的桌面/窗口实时透出；仅图标、曲线、柱条用设备色点缀。
        // ==============================================================

        /** WinUI 设备列矩形（绘制与命中检测共用，矮窗口自动压缩避免越过底栏） */
        private static final int UI2_CARD_GAP = 2;
        /** 导航栏一共 9 个页：5 个设备 + 进程 + 启动应用 / 服务 / 用户 */
        private static final int UI2_PAGE_COUNT = 9;
        private static final int UI2_PAGE_PROCS = 5;
        private static final int UI2_PAGE_STARTUP = 6;
        private static final int UI2_PAGE_SERVICES = 7;
        private static final int UI2_PAGE_USERS = 8;
        /** 左下角设置按钮悬停状态 */
        private boolean ui2SettingsHover = false;
        /** 左下角设置按钮矩形（逻辑坐标） */
        private Rectangle ui2SettingsRect() {
            int navW = Math.max(152, Math.min(192, (int) Math.round(layout.w * 0.19)));
            int bh = 36;
            return new Rectangle(8, layout.h - bh - 10, navW - 16, bh);
        }
        /** 设置按钮的齿轮图标（16x16 线框） */
        private void drawUi2GearIcon(Graphics2D g, int x, int y, Color c) {
            g.setColor(c);
            g.setStroke(STROKE_12);
            g.drawOval(x + 5, y + 5, 6, 6);
            g.drawOval(x + 7, y + 7, 2, 2);
            g.drawLine(x + 8, y + 1, x + 8, y + 3);
            g.drawLine(x + 8, y + 13, x + 8, y + 15);
            g.drawLine(x + 1, y + 8, x + 3, y + 8);
            g.drawLine(x + 13, y + 8, x + 15, y + 8);
            g.drawLine(x + 3, y + 3, x + 4, y + 4);
            g.drawLine(x + 12, y + 12, x + 13, y + 13);
            g.drawLine(x + 13, y + 3, x + 12, y + 4);
            g.drawLine(x + 4, y + 12, x + 3, y + 13);
            g.setStroke(STROKE_1);
        }
        private int ui2CardH() {
            int avail = layout.h - 44 - 16;
            return Math.max(28, Math.min(42, (avail - (UI2_PAGE_COUNT - 1) * UI2_CARD_GAP) / UI2_PAGE_COUNT));
        }
        private Rectangle ui2DeviceRect(int i) {
            Layout L = layout;
            int navW = Math.max(152, Math.min(192, (int) Math.round(L.w * 0.19)));
            int ch = ui2CardH();
            return new Rectangle(8, 44 + 10 + i * (ch + UI2_CARD_GAP), navW - 16, ch);
        }

        /**
         * 五个设备各自独立色（多彩点缀）：CPU 蓝 / 内存紫 / 磁盘绿 / 网络青 / GPU 粉。
         * 只用在图标、选中指示、曲线与柱条上，面板与文字保持中性，整体仍然简洁。
         * 管理页（进程 / 启动应用 / 服务 / 用户）用中性钢灰。
         */
        private Color ui2DeviceColor(int i) {
            i = Math.max(0, Math.min(UI2_PAGE_COUNT - 1, i));
            // 全部取自当前配色方案，避免「琥珀文字 + 蓝色图表」这种割裂搭配
            switch (i) {
                case 0: return theme.CPU;                     // CPU
                case 1: return theme.MEM;                     // 内存
                case 2: return theme.WARN;                    // 磁盘（默认方案里为低饱和绿）
                case 3: return theme.ACCENT;                  // 网络
                case 4: return theme.GPU;                     // GPU
                case 5: return theme.SUBTEXT;
                default: return theme.HINT;                   // 管理页 · 中性灰
            }
        }

        /** GPU 占用文本：没有可用计数器（Win7 / 精简系统）时显示 "--"，不能显示 -100% */
        private String gpuPctText(double gpuP) {
            return gpuP >= 0 ? fmt("%.0f%%", gpuP * 100) : "--";
        }

        /** 左侧导航右侧的实时数值（短文本，放不下时自动截断） */
        private String ui2NavValue(int i) {
            double cpuP = animCpu.shown >= 0 ? animCpu.shown : cpuVal;
            double memP = animMem.shown >= 0 ? animMem.shown : memVal;
            double gpuP = animGpu.shown >= 0 ? animGpu.shown : gpuVal;
            switch (i) {
                case 0: return fmt("%.0f%%", cpuP * 100);
                case 1: return fmt("%.0f%%", memP * 100);
                case 2: return diskVal >= 0 ? fmt("%.0f%%", diskVal * 100) : "--";
                case 3:
                    if (netRecvRate < 0) return "--";
                    return netRecvRate >= 1048576L ? fmt("%.1f MB/s", netRecvRate / 1048576.0)
                            : fmt("%.1f KB/s", netRecvRate / 1024.0);
                case 4: return gpuPctText(gpuP);
                case 5: return String.valueOf(userProcs().size() + backgroundProcs().size()
                        + systemProcs().size());
                case 6: return pageStartup != null ? String.valueOf(pageStartup.rows.size()) : "--";
                case 7: return pageServices != null
                        ? serviceRunningCount() + "/" + pageServices.rows.size() : "--";
                case 8: return pageUsers != null ? String.valueOf(pageUsers.rows.size()) : "--";
                default: return "";
            }
        }

        /** 左侧导航的极简线性图标（16x16 线框，颜色跟随设备色） */
        private void drawUi2NavIcon(Graphics2D g, int idx, int x, int y, Color c) {
            g.setColor(c);
            g.setStroke(STROKE_12);
            switch (idx) {
                case 0: // CPU：方框 + 四边引脚
                    g.drawRect(x + 4, y + 4, 8, 8);
                    g.drawRect(x + 7, y + 7, 2, 2);
                    g.drawLine(x + 6, y + 1, x + 6, y + 4);
                    g.drawLine(x + 10, y + 1, x + 10, y + 4);
                    g.drawLine(x + 6, y + 12, x + 6, y + 15);
                    g.drawLine(x + 10, y + 12, x + 10, y + 15);
                    g.drawLine(x + 1, y + 6, x + 4, y + 6);
                    g.drawLine(x + 1, y + 10, x + 4, y + 10);
                    g.drawLine(x + 12, y + 6, x + 15, y + 6);
                    g.drawLine(x + 12, y + 10, x + 15, y + 10);
                    break;
                case 1: // 内存：内存条 + 金手指
                    g.drawRect(x + 1, y + 5, 14, 6);
                    g.drawLine(x + 4, y + 5, x + 4, y + 2);
                    g.drawLine(x + 8, y + 5, x + 8, y + 2);
                    g.drawLine(x + 12, y + 5, x + 12, y + 2);
                    g.drawLine(x + 4, y + 11, x + 4, y + 14);
                    g.drawLine(x + 8, y + 11, x + 8, y + 14);
                    g.drawLine(x + 12, y + 11, x + 12, y + 14);
                    break;
                case 2: // 磁盘：盘体 + 指示灯
                    g.drawRoundRect(x + 1, y + 3, 14, 10, 4, 4);
                    g.drawOval(x + 3, y + 6, 4, 4);
                    g.drawLine(x + 9, y + 7, x + 13, y + 7);
                    g.drawLine(x + 9, y + 10, x + 12, y + 10);
                    break;
                case 3: // 网络：折线 + 箭头
                    g.drawLine(x + 2, y + 10, x + 6, y + 6);
                    g.drawLine(x + 6, y + 6, x + 9, y + 9);
                    g.drawLine(x + 9, y + 9, x + 14, y + 4);
                    g.drawLine(x + 11, y + 4, x + 14, y + 4);
                    g.drawLine(x + 14, y + 4, x + 14, y + 7);
                    break;
                case 4: // GPU：显卡 + 风扇
                    g.drawRoundRect(x + 1, y + 4, 14, 9, 3, 3);
                    g.drawOval(x + 4, y + 6, 4, 4);
                    g.drawLine(x + 10, y + 7, x + 13, y + 7);
                    g.drawLine(x + 10, y + 10, x + 13, y + 10);
                    break;
                case 5: // 进程：三条横线
                    g.drawLine(x + 2, y + 4, x + 14, y + 4);
                    g.drawLine(x + 2, y + 8, x + 14, y + 8);
                    g.drawLine(x + 2, y + 12, x + 10, y + 12);
                    break;
                case 6: // 启动应用：四角星
                    g.drawPolygon(new int[]{x + 8, x + 10, x + 15, x + 10, x + 8, x + 6, x + 1, x + 6},
                            new int[]{y + 1, y + 6, y + 8, y + 10, y + 15, y + 10, y + 8, y + 6}, 8);
                    break;
                case 7: // 服务：圆 + 刻度
                    g.drawOval(x + 5, y + 5, 6, 6);
                    g.drawLine(x + 8, y + 1, x + 8, y + 4);
                    g.drawLine(x + 8, y + 12, x + 8, y + 15);
                    g.drawLine(x + 1, y + 8, x + 4, y + 8);
                    g.drawLine(x + 12, y + 8, x + 15, y + 8);
                    break;
                default: // 用户：头 + 肩
                    g.drawOval(x + 5, y + 2, 6, 6);
                    g.drawArc(x + 2, y + 9, 12, 10, 0, 180);
                    break;
            }
            g.setStroke(STROKE_1);
        }

        private String ui2DeviceTitle() {
            return ui2DeviceTitle(ui2Selected);
        }

        /**
         * 设备标题（按索引）。
         * 参数化是为了过渡动画：旧页与新页要能同时绘制，才能做交叉淡化。
         */
        private String ui2DeviceTitle(int idx) {
            switch (idx) {
                case 0: return "CPU";
                case 1: return t("内存", "Memory");
                case 2: return t("磁盘", "Disk");
                case 3: return t("网络", "Network");
                case 4: return "GPU";
                case 5: return t("进程", "Processes");
                case 6: return t("启动应用", "Startup apps");
                case 7: return t("服务", "Services");
                case 8: return t("用户", "Users");
                default: return t("进程", "Processes");
            }
        }

        private String ui2DeviceSpec() {
            return ui2DeviceSpec(ui2Selected);
        }

        /** 设备规格副标题（按索引），参数化理由同 ui2DeviceTitle */
        private String ui2DeviceSpec(int idx) {
            switch (idx) {
                case 0: return cpuName;
                case 1: return memSpec;
                case 2: return diskRows != null && diskRows.length > 0
                        ? diskRows[0].split("\\|")[0] + " · " + diskRows[0].split("\\|")[2]
                        : t("本地磁盘", "Local disks");
                case 3: return t("网络接口实时吞吐", "Network interface throughput");
                case 4: {
                    String spec = gpuName == null ? "" : gpuName;
                    if (isIntelIntegratedGraphics()) {
                        spec += (spec.isEmpty() ? "" : " · ")
                                + t("核显温度可能显示 --", "iGPU temp may show --");
                    }
                    return spec;
                }
                case 5: return t("可结束的应用进程", "Endable app processes");
                case 6: return t("注册表 Run 键与启动文件夹", "Run keys and the Startup folder");
                case 7: return t("服务控制管理器（SCM）", "Service Control Manager");
                case 8: return t("WTS 登录会话", "WTS logon sessions");
                default: return t("可结束的应用进程", "Endable app processes");
            }
        }

        /** 取数组尾部 n 个点（用于「近 15 秒」放大视图） */
        private double[] ui2Tail(double[] src, int n) {
            if (src.length <= n) return src;
            double[] r = new double[n];
            System.arraycopy(src, src.length - n, r, 0, n);
            return r;
        }

        /**
         * 四象限内容：五个设备各有专属视图，全部使用真实采集数据，不合成、不伪造。
         * 配色跟随当前选中设备单色系：主曲线满色，参考曲线同色降亮，绝不混色。
         */
        private Object[][] ui2Quads() {
            return ui2Quads(ui2Selected);
        }

        /**
         * 四象限内容（按设备索引），参数化理由同 ui2DeviceTitle。
         * 过渡动画需要同时渲染旧页与新页。
         */
        private Object[][] ui2Quads(int idx) {
            double cpuP = animCpu.shown >= 0 ? animCpu.shown : cpuVal;
            double memP = animMem.shown >= 0 ? animMem.shown : memVal;
            double gpuP = animGpu.shown >= 0 ? animGpu.shown : gpuVal;
            String cpuS = fmt("%.0f%%", cpuP * 100);
            String memS = fmt("%.0f%%", memP * 100);
            String gpuS = gpuPctText(gpuP);
            String diskS = diskVal >= 0 ? fmt("%.0f%%", diskVal * 100) : "--";
            String freqS = cpuFreqGHz > 0 ? fmt("%.2f GHz", cpuFreqGHz / 1000.0) : "--";
            Color dc = ui2DeviceColor(idx);
            Color dim = alpha(dc, 145);
            switch (idx) {
                case 1:
                    return new Object[][]{
                        {"LINE", t("内存利用率", "Memory usage"), memS, dc, memHistory},
                        {"LINE", t("CPU 利用率", "CPU utilization"), cpuS, dim, cpuHistory},
                        {"LINE", t("GPU 利用率", "GPU utilization"), gpuS, dim, gpuHistory},
                        {"BARS", t("逻辑处理器", "Logical processors"), dc}
                    };
                case 2:
                    return new Object[][]{
                        {"LINE", t("磁盘活动时间", "Disk active time"), diskS, dc, diskHistory},
                        {"LINE", t("CPU 利用率", "CPU utilization"), cpuS, dim, cpuHistory},
                        {"LINE", t("内存利用率", "Memory usage"), memS, dim, memHistory},
                        {"LINE", t("磁盘活动时间 · 近 15 秒", "Disk · last 15s"),
                                diskS, dc, ui2Tail(diskHistory, 15)}
                    };
                case 3:
                    return new Object[][]{
                        {"LINE", t("下行速率", "Download"), netRecv, dc, netRecvHistory},
                        {"LINE", t("上行速率", "Upload"), netSent, dim, netSentHistory},
                        {"LINE", t("CPU 利用率", "CPU utilization"), cpuS, dim, cpuHistory},
                        {"LINE", t("内存利用率", "Memory usage"), memS, dim, memHistory}
                    };
                case 4:
                    return new Object[][]{
                        {"LINE", t("GPU 利用率", "GPU utilization"), gpuS, dc, gpuHistory},
                        {"LINE", t("CPU 利用率", "CPU utilization"), cpuS, dim, cpuHistory},
                        {"LINE", t("内存利用率", "Memory usage"), memS, dim, memHistory},
                        {"LINE", t("时钟速度", "Clock speed"), freqS, dim, freqHistory}
                    };
                default:
                    return new Object[][]{
                        {"LINE", t("CPU 利用率", "CPU utilization"), cpuS, dc, cpuHistory},
                        {"LINE", t("时钟速度", "Clock speed"), freqS, dim, freqHistory},
                        {"BARS", t("逻辑处理器", "Logical processors"), dc},
                        {"LINE", t("CPU 利用率 · 近 15 秒", "CPU · last 15s"),
                                cpuS, dc, ui2Tail(cpuHistory, 15)}
                    };
            }
        }

        /** 亚克力面板色缓存：避免每帧 new Color；theme 不变时直接复用 */
        private Theme winPanelTheme;
        private Color winPanelColor;

        /**
         * 亚克力面板底色：深色=极淡的白（约 7%），浅色=半透明白（约 36%）。
         * 面板后面直接是模糊过的桌面壁纸底图，所以面板越薄、透视越明显。
         */
        private Color winUIPanel() {
            if (winPanelTheme != theme || winPanelColor == null) {
                winPanelTheme = theme;
                if (sourceImage != null) {
                    // 有自定义壁纸时卡片保持通透，只留极淡一层玻璃色，壁纸整体透出
                    winPanelColor = theme.light
                            ? new Color(255, 255, 255, 74)
                            : new Color(255, 255, 255, 14);
                } else {
                    winPanelColor = theme.light
                            ? new Color(255, 255, 255, 172)
                            : new Color(255, 255, 255, 20);
                }
            }
            return winPanelColor;
        }

        /** 单个象限的网格 + 面积折线（任务管理器式，折线比 Catmull-Rom 更贴合采样语义） */
        private void drawWinUIGraph(Graphics2D g, int x, int y, int w, int h,
                                    String title, String right, Color c, double[] data) {
            g.setColor(winUIPanel());
            g.fill(rr(x, y, w, h, 4));
            g.setColor(theme.BORDER);
            g.setStroke(STROKE_1);
            g.draw(rr(x + 0.5f, y + 0.5f, w - 1, h - 1, 4));
            g.setColor(c);
            g.fillOval(x + 10, y + 11, 5, 5);
            txt(g, title, x + 21, y + 17, cjk(Font.PLAIN, 11), theme.SUBTEXT);
            if (right != null && !right.isEmpty()) {
                g.setFont(mono(Font.BOLD, 11));
                int rw2 = g.getFontMetrics().stringWidth(right);
                txt(g, right, x + w - 10 - rw2, y + 17, mono(Font.BOLD, 11), c);
            }
            int gx = x + 30, gy = y + 28, gw = w - 38, gh = h - 36;
            if (gw <= 4 || gh <= 4) return;
            g.setColor(theme.GRID);
            for (int r = 0; r <= 4; r++) {
                int ly = gy + r * gh / 4;
                g.drawLine(gx, ly, gx + gw, ly);
            }
            for (int k = 1; k < 8; k++) {
                int lx = gx + k * gw / 8;
                g.drawLine(lx, gy, lx, gy + gh);
            }
            if (data == null || data.length < 2) return;
            int n = data.length;
            java.awt.Shape oldClip = g.getClip();
            g.clip(new java.awt.Rectangle(gx, gy - 2, gw, gh + 4));
            java.awt.geom.GeneralPath line = new java.awt.geom.GeneralPath();
            for (int i = 0; i < n; i++) {
                double v = Math.max(0, Math.min(1, data[i]));
                int px = gx + i * gw / (n - 1);
                int py = gy + gh - (int) Math.round(v * gh);
                if (i == 0) line.moveTo(px, py); else line.lineTo(px, py);
            }
            java.awt.geom.GeneralPath area = new java.awt.geom.GeneralPath(line);
            area.lineTo(gx + gw, gy + gh); area.lineTo(gx, gy + gh); area.closePath();
            g.setPaint(new GradientPaint(0, gy, alpha(c, 76), 0, gy + gh, alpha(c, 0)));
            g.fill(area);
            g.setColor(c);
            g.setStroke(new BasicStroke(1.8f));
            g.draw(line);
            // 末端圆点：延续 PolarStar 曲线语言
            double lv = Math.max(0, Math.min(1, data[n - 1]));
            int lpy = gy + gh - (int) Math.round(lv * gh);
            g.setColor(c);
            g.fillOval(gx + gw - 3, lpy - 3, 6, 6);
            g.setClip(oldClip);
            g.setStroke(STROKE_1);
        }

        /** 逻辑处理器当前占用竖条 */
        private void drawWinUIBars(Graphics2D g, int x, int y, int w, int h, String title, Color c) {
            g.setColor(winUIPanel());
            g.fill(rr(x, y, w, h, 4));
            g.setColor(theme.BORDER);
            g.setStroke(STROKE_1);
            g.draw(rr(x + 0.5f, y + 0.5f, w - 1, h - 1, 4));
            g.setColor(c);
            g.fillOval(x + 10, y + 11, 5, 5);
            txt(g, title, x + 21, y + 17, cjk(Font.PLAIN, 11), theme.SUBTEXT);
            int gx = x + 14, gy = y + 28, gw = w - 26, gh = h - 36;
            if (gw <= 4 || gh <= 4) return;
            g.setColor(theme.GRID);
            for (int r = 0; r <= 4; r++) g.drawLine(gx, gy + r * gh / 4, gx + gw, gy + r * gh / 4);
            double[] loads = threadLoads;
            if (loads == null || loads.length == 0) {
                txt(g, "--", gx, gy + gh / 2, mono(Font.PLAIN, 11), theme.HINT);
                return;
            }
            int n = Math.min(loads.length, 64);
            int slot = gw / n;
            int bw = Math.max(2, Math.min(18, slot - 2));
            for (int i = 0; i < n; i++) {
                double v = Math.max(0, Math.min(1, loads[i]));
                int bh = Math.max(1, (int) Math.round(v * gh));
                int bx = gx + i * slot + (slot - bw) / 2;
                g.setPaint(new GradientPaint(0, gy + gh - bh, alpha(c, 238), 0, gy + gh, alpha(c, 110)));
                g.fillRoundRect(bx, gy + gh - bh, bw, bh, Math.min(3, bw), Math.min(3, bh));
            }
        }

        /** WinUI 参数区用 H:MM:SS 显示系统开机时长（与任务管理器读数格式一致） */
        private String ui2Uptime() {
            long sec = systemUptimeSec();
            if (sec < 0) return "--";
            return String.format("%d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60);
        }

        private void drawWinUIStats(Graphics2D g, int x, int y, int w, int h) {
            drawWinUIStats(g, x, y, w, h, ui2Selected);
        }

        /**
         * 底部参数区（按设备索引），参数化理由同 ui2DeviceTitle。
         */
        private void drawWinUIStats(Graphics2D g, int x, int y, int w, int h, int idx) {
            g.setColor(winUIPanel());
            g.fill(rr(x, y, w, h, 4));
            g.setColor(theme.BORDER);
            g.setStroke(STROKE_1);
            g.draw(rr(x + 0.5f, y + 0.5f, w - 1, h - 1, 4));
            double cpuP = animCpu.shown >= 0 ? animCpu.shown : cpuVal;
            double memP = animMem.shown >= 0 ? animMem.shown : memVal;
            double gpuP = animGpu.shown >= 0 ? animGpu.shown : gpuVal;
            String[][] kv;
            if (idx == 1) {
                kv = new String[][]{
                    {t("利用率", "Usage"), fmt("%.0f%%", memP * 100),
                     t("已用 / 总量", "Used / Total"), memDetail},
                    {t("可用内存", "Available"), memAvail.replace(t("可用 ", "free "), ""),
                     t("规格", "Spec"), memSpec},
                    {t("进程 / 线程", "Proc / Threads"), sysProcCount + " / " + sysThreadCount,
                     t("句柄", "Handles"), String.valueOf(sysHandleCount)}
                };
            } else if (idx == 2) {
                String[] d0 = diskRows != null && diskRows.length > 0 ? diskRows[0].split("\\|") : null;
                kv = new String[][]{
                    {t("活动时间", "Active time"), diskVal >= 0 ? fmt("%.0f%%", diskVal * 100) : "--",
                     t("已用 / 总量", "Used / Total"), d0 != null ? d0[2] : "--"},
                    {t("主分区", "Main drive"), d0 != null ? d0[0] : "--",
                     t("分区数", "Drives"), String.valueOf(diskRows == null ? 0 : diskRows.length)},
                    {t("进程 / 线程", "Proc / Threads"), sysProcCount + " / " + sysThreadCount,
                     t("正常运行时间", "Up time"), ui2Uptime()}
                };
            } else if (idx == 3) {
                kv = new String[][]{
                    {t("下行", "Download"), netRecv, t("上行", "Upload"), netSent},
                    {t("CPU 利用率", "CPU utilization"), fmt("%.0f%%", cpuP * 100),
                     t("内存利用率", "Memory usage"), fmt("%.0f%%", memP * 100)},
                    {t("进程 / 线程", "Proc / Threads"), sysProcCount + " / " + sysThreadCount,
                     t("正常运行时间", "Up time"), ui2Uptime()}
                };
            } else if (idx == 4) {
                // GPU 页第二行放真实传感器读数（温度 / 风扇 / 功耗），
                // 原来的「速度」是 CPU 主频，与 GPU 页语义不符，替换掉。
                kv = new String[][]{
                    {t("GPU 利用率", "GPU usage"), gpuPctText(gpuP),
                     t("温度", "Temperature"), gpuTempText()},
                    {t("风扇转速", "Fan speed"), gpuFanText(),
                     t("功耗", "Power"), gpuPowerText()},
                    {t("进程 / 线程", "Proc / Threads"), sysProcCount + " / " + sysThreadCount,
                     t("正常运行时间", "Up time"), ui2Uptime()}
                };
            } else {
                kv = new String[][]{
                    {t("利用率", "Utilization"), fmt("%.0f%%", cpuP * 100),
                     t("基准速度", "Base speed"), cpuMaxFreqGHz > 0 ? fmt("%.2f GHz", cpuMaxFreqGHz) : "--"},
                    {t("速度", "Speed"), cpuFreqGHz > 0 ? fmt("%.2f GHz", cpuFreqGHz / 1000.0) : "--",
                     t("内核 / 逻辑处理器", "Cores / Logical"),
                     (cpuCores > 0 ? cpuCores : "--") + " / " + (cpuThreads > 0 ? cpuThreads : "--")},
                    {t("进程 / 线程 / 句柄", "Proc / Threads / Handles"),
                     sysProcCount + " · " + sysThreadCount + " · " + sysHandleCount,
                     t("正常运行时间", "Up time"), ui2Uptime()}
                };
            }
            int colW = (w - 16) / 2;
            for (int c = 0; c < 2; c++) {
                int cx = x + 12 + c * (colW + 8);
                for (int i = 0; i < 3; i++) {
                    int ry = y + 12 + i * ((h - 20) / 3);
                    txt(g, kv[i][c * 2], cx, ry + 5, cjk(Font.PLAIN, 10), theme.HINT);
                    txt(g, kv[i][c * 2 + 1], cx, ry + 21, mono(Font.BOLD, 14), theme.TEXT);
                }
            }
        }

        private void drawWinUI(Graphics2D g) {
            Layout L = layout;
            int W = L.w, H = L.h;
            int headerH = 44;
            int navW = Math.max(152, Math.min(192, (int) Math.round(W * 0.19)));
            int pad = 16;

            // 左侧导航：与主区同一张亚克力底，只留一道细分隔线，让壁纸透出来
            if (sourceImage != null) {
                // 自定义壁纸：侧栏与顶栏只用轻薄半透明底，保持壁纸整体通透
                g.setColor(theme.light ? new Color(255, 255, 255, 118) : new Color(0, 0, 0, 96));
                g.fillRect(0, headerH, navW, H - headerH);
                g.setColor(theme.light ? new Color(255, 255, 255, 104) : new Color(0, 0, 0, 86));
                g.fillRect(0, 0, W, headerH);
            } else {
                g.setColor(theme.light ? new Color(255, 255, 255, 124) : new Color(0, 0, 0, 30));
                g.fillRect(0, headerH, navW, H - headerH);
            }
            g.setColor(theme.BORDER);
            g.setStroke(STROKE_1);
            g.drawLine(navW, headerH, navW, H);
            g.drawLine(0, headerH, W, headerH);

            // 顶栏：竖条标识跟随当前设备色 + 品牌名 + 时钟 + 汉堡菜单按钮
            g.setColor(ui2DeviceColor(ui2Selected));
            g.fill(rr(14, 12, 4, 20, 2));
            txt(g, langZh ? "PolarStar 任务管理器" : "PolarStar Task Manager", 26, 27, mono(Font.BOLD, 14), theme.TEXT);
            Font cf = mono(Font.PLAIN, 12);
            g.setFont(cf);
            int cw = g.getFontMetrics().stringWidth(clockText);
            txt(g, clockText, L.btnMenuX - 12 - cw, 27, cf, theme.SUBTEXT);

            // 左侧导航项：图标（设备色）+ 名称 + 右侧实时值；选中项用设备色淡底 + 左侧色条
            String[] names = {"CPU", t("内存", "Memory"), t("磁盘", "Disk"),
                    t("网络", "Network"), "GPU", t("进程", "Processes"),
                    t("启动应用", "Startup"), t("服务", "Services"),
                    t("用户", "Users")};
            // 选中指示条：在导航项之间平滑滑动（ui2SelPos 为连续浮点索引），先画在文字下层
            {
                float sp = (float) Math.max(0, Math.min(UI2_PAGE_COUNT - 1, ui2SelPos.shown));
                int i0 = Math.max(0, Math.min(UI2_PAGE_COUNT - 1, (int) Math.floor(sp)));
                int i1 = Math.max(0, Math.min(UI2_PAGE_COUNT - 1, i0 + 1));
                float f = sp - i0;
                Rectangle r0 = ui2DeviceRect(i0), r1 = ui2DeviceRect(i1);
                float bx = r0.x + (r1.x - r0.x) * f;
                float by = r0.y + (r1.y - r0.y) * f;
                float bh = r0.height + (r1.height - r0.height) * f;
                Color bc = ui2DeviceColor(ui2Selected);
                g.setColor(alpha(bc, theme.light ? 40 : 34));
                g.fill(rr(bx, by, r0.width, bh, 4));
                g.setColor(bc);
                g.fill(rr(bx, by + 9, 3, Math.max(4, bh - 18), 2));
            }
            Font nameFont = cjk(Font.PLAIN, 13);
            for (int i = 0; i < UI2_PAGE_COUNT; i++) {
                Rectangle dr = ui2DeviceRect(i);
                boolean sel = ui2Selected == i, hov = ui2Hover == i;
                Color c = ui2DeviceColor(i);
                if (hov && !sel) {
                    g.setColor(alpha(c, theme.light ? 20 : 16));
                    g.fill(rr(dr.x, dr.y, dr.width, dr.height, 4));
                }
                int ch = dr.height, cy = dr.y + ch / 2;
                drawUi2NavIcon(g, i, dr.x + 12, cy - 8, sel ? c : alpha(c, 205));
                Font nf = ch < 34 ? cjk(Font.PLAIN, 12) : nameFont;
                txt(g, names[i], dr.x + 36, cy + 5, nf, sel ? theme.TEXT : theme.SUBTEXT);
                String val = ui2NavValue(i);
                if (!val.isEmpty()) {
                    Font vf = fontFor(val, mono(Font.PLAIN, 10));
                    g.setFont(vf);
                    int vw = g.getFontMetrics().stringWidth(val);
                    if (vw > dr.width - 48) { g.setFont(mono(Font.PLAIN, 10)); vw = g.getFontMetrics().stringWidth(val); }
                    txt(g, val, dr.x + dr.width - 10 - vw, cy + 4, mono(Font.PLAIN, 10),
                            sel ? theme.TEXT : theme.HINT);
                }
            }
            // 左下角「设置」按钮：与导航项同风格，点击弹出同款亚克力设置小窗
            {
                Rectangle sr = ui2SettingsRect();
                if (ui2SettingsHover) {
                    g.setColor(alpha(theme.TEXT, theme.light ? 18 : 16));
                    g.fill(rr(sr.x, sr.y, sr.width, sr.height, 4));
                }
                int cy = sr.y + sr.height / 2;
                drawUi2GearIcon(g, sr.x + 12, cy - 8, ui2SettingsHover ? theme.TEXT : theme.SUBTEXT);
                txt(g, t("设置", "Settings"), sr.x + 36, cy + 5, cjk(Font.PLAIN, 13),
                        ui2SettingsHover ? theme.TEXT : theme.SUBTEXT);
            }
            // 右侧主区：标题 + 2x2 四象限 + 底部参数
            int rx = navW + pad, rw = W - rx - pad;
            int ry = headerH + 14;
            int statsH = Math.max(92, Math.min(132, (H - 160) / 3));
            int qy = ry + 48;
            int qBottom = H - pad - statsH - 12;
            int qGap = 10;
            int qw = (rw - qGap) / 2;
            int qh = (qBottom - qy - qGap) / 2;

            // 切页动画：只画新页（单次绘制，不做旧页双绘），用透明度 + 轻微水平位移做入场。
            // 这样过渡期间每帧开销与静止时几乎相同，不会因为交叉淡化把绘制量翻倍。
            float tr = (float) Math.max(0, Math.min(1, ui2Transition.shown));
            if (tr < 0.999f) {
                float ease = 1f - (1f - tr) * (1f - tr) * (1f - tr);
                float dx = (1f - ease) * 8f;
                // 图表区从左到右擦除式显现（像曲线被画出来），比单纯淡入更有过渡感
                float wipe = 1f - (1f - ease) * (1f - ease);
                // 把新页主区渲染成静态快照缓存一次，过渡期间每帧只做贴图 + 透明度，
                // 不再逐帧重画曲线、卡片和文字，45fps 下也能保持顺滑。
                double ts = viewScale > 0 ? viewScale : 1.0;
                int cacheW = Math.max(1, (int) Math.ceil(rw * ts));
                int cacheH = Math.max(1, (int) Math.ceil((H - ry) * ts));
                if (ui2TransCache == null || ui2TransCachePage != ui2Selected
                        || ui2TransCacheW != cacheW || ui2TransCacheH != cacheH
                        || ui2TransCacheTheme != theme) {
                    BufferedImage img = new BufferedImage(cacheW, cacheH, BufferedImage.TYPE_INT_ARGB);
                    Graphics2D cg = img.createGraphics();
                    cg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    cg.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                            textAntialias ? RenderingHints.VALUE_TEXT_ANTIALIAS_ON
                                          : RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
                    cg.scale(ts, ts);
                    cg.translate(-rx, -ry);
                    drawWinUIMain(cg, ui2Selected, rx, ry, rw, statsH, qy, qw, qh, qGap);
                    cg.dispose();
                    ui2TransCache = img;
                    ui2TransCachePage = ui2Selected;
                    ui2TransCacheW = cacheW;
                    ui2TransCacheH = cacheH;
                    ui2TransCacheTheme = theme;
                }
                java.awt.Composite oldC = g.getComposite();
                java.awt.Shape oldClip = g.getClip();
                int visW = Math.max(1, Math.round(rw * wipe));
                g.clipRect(rx, ry, visW, H - ry);
                g.setComposite(java.awt.AlphaComposite.getInstance(
                        java.awt.AlphaComposite.SRC_OVER, Math.max(0.12f, 0.35f + 0.65f * ease)));
                g.drawImage(ui2TransCache, Math.round(rx + dx), ry, rw, H - ry, null);
                g.setClip(oldClip);
                g.setComposite(oldC);
            } else {
                ui2TransCache = null;
                drawWinUIMain(g, ui2Selected, rx, ry, rw, statsH, qy, qw, qh, qGap);
            }
        }

        // ---- 进程页几何（与 drawWinUI 的布局保持一致）----
        private int ui2NavW() { return Math.max(152, Math.min(192, (int) Math.round(layout.w * 0.19))); }
        private int ui2MainX() { return ui2NavW() + 16; }
        private int ui2MainW() { return layout.w - ui2MainX() - 16; }
        private int ui2MainY() { return 44 + 14; }

        /** 进程页顶部三个大类的页签区域 */
        private Rectangle[] ui2CatTabRects(int rx, int rw) {
            String[] labels = ui2ProcCatLabels();
            int n = labels.length;
            int gap = 6;
            int tw = Math.max(90, (rw - gap * (n - 1)) / n);
            Rectangle[] out = new Rectangle[n];
            for (int i = 0; i < n; i++) {
                out[i] = new Rectangle(rx + i * (tw + gap), 0, tw, 24);
            }
            return out;
        }

        /** 进程页「结束进程」按钮位置 */
        private Rectangle ui2EndBtnRect() {
            int bw = 96, bh = 24;
            return new Rectangle(ui2MainX() + ui2MainW() - bw, ui2MainY() + 4, bw, bh);
        }

        /** 进程页「运行新任务」按钮位置（结束进程按钮左边） */
        private Rectangle ui2RunBtnRect() {
            int bw = 100, bh = 24;
            return new Rectangle(ui2MainX() + ui2MainW() - 96 - 8 - bw, ui2MainY() + 4, bw, bh);
        }

        /** 顶部大类页签栏高度 */
        private static final int UI2_TAB_H = 26;
        /** 分类行高 / 应用分组行高 / 进程行高 */
        private static final int UI2_CAT_ROW_H = 26;
        private static final int UI2_GRP_ROW_H = 22;
        private static final int UI2_CHILD_ROW_H = 18;

        /**
         * WinUI 进程页：任务管理器式的三层树。
         *
         * 应用 / 后台进程（分类）→ 应用分组（可展开）→ 单个进程。
         * 「后台进程」是会话 0 的服务与关键系统组件，受保护不能结束。
         */
        private void drawWinUIProcPage(Graphics2D g, int rx, int ry, int rw) {
            Color dc = ui2DeviceColor(5);
            java.util.List<ProcRow> rows = ui2ProcRows();

            // 标题区
            g.setColor(dc);
            g.fill(rr(rx + 4, ry + 6, 3, 32, 2));
            txt(g, ui2DeviceTitle(5), rx + 16, ry + 16, mono(Font.BOLD, 22), theme.TEXT);
            txt(g, ui2DeviceSpec(5), rx + 16, ry + 35, cjk(Font.PLAIN, 11), theme.SUBTEXT);
            Rectangle eb = ui2EndBtnRect();
            drawEndTaskButton(g, eb, canEndSelected());
            drawRunTaskButton(g, ui2RunBtnRect());

            // 表格
            int ty = ry + 48;
            int th = layout.h - 16 - ty;
            g.setColor(winUIPanel());
            g.fill(rr(rx, ty, rw, th, 4));
            g.setColor(theme.BORDER);
            g.setStroke(STROKE_1);
            g.draw(rr(rx + 0.5f, ty + 0.5f, rw - 1, th - 1, 4));

            // 顶部三个大类的页签：应用 / 后台进程 / 系统进程
            String[] tabLabels = ui2ProcCatLabels();
            Rectangle[] tabs = ui2CatTabRects(rx + 8, rw - 16);
            for (int i = 0; i < tabs.length; i++) {
                Rectangle tr = tabs[i];
                tr.y = ty + 6;
                boolean act = (ui2ProcCat == i);
                if (act) {
                    g.setColor(alpha(dc, 44));
                    g.fill(rr(tr.x, tr.y, tr.width, tr.height, 6));
                    g.setColor(alpha(dc, 165));
                    g.setStroke(STROKE_1);
                    g.draw(rr(tr.x + 0.5f, tr.y + 0.5f, tr.width - 1, tr.height - 1, 6));
                    g.setStroke(STROKE_1);
                }
                Font tf = cjk(act ? Font.BOLD : Font.PLAIN, 11);
                g.setFont(tf);
                int tw = g.getFontMetrics().stringWidth(tabLabels[i]);
                txt(g, tabLabels[i], tr.x + (tr.width - tw) / 2, tr.y + 17, tf,
                        act ? theme.TEXT : theme.SUBTEXT);
            }

            // 右侧为选中进程行的快捷按钮留位（结束 / 打开位置 / 更多）
            int cPid = rx + 14, cCpu = rx + rw - 318, cMem = rx + rw - 258,
                    cDisk = rx + rw - 188, cConn = rx + rw - 118;
            int headY = ty + UI2_TAB_H + 18;
            int sort = ui2ProcSort;
            Font hf = mono(Font.PLAIN, 9);
            txt(g, t("应用 / 进程", "APP / PROCESS"), cPid, headY, hf, theme.HINT);
            txt(g, "CPU%" + (sort == 1 ? " \u25BC" : ""), cCpu, headY, hf, sort == 1 ? theme.TEXT : theme.HINT);
            txt(g, "MEM" + (sort == 2 ? " \u25BC" : ""), cMem, headY, hf, sort == 2 ? theme.TEXT : theme.HINT);
            txt(g, t("磁盘", "DISK") + (sort == 3 ? " \u25BC" : ""), cDisk, headY, hf,
                    sort == 3 ? theme.TEXT : theme.HINT);
            txt(g, t("连接", "CONN") + (sort == 4 ? " \u25BC" : ""), cConn, headY, hf,
                    sort == 4 ? theme.TEXT : theme.HINT);

            int rowTop = ty + UI2_TAB_H + 30;
            int listH = th - UI2_TAB_H - 32;
            // 滚动量按像素算：行高有三种（分类 26 / 分组 22 / 进程 18），
            // 按行数算最大滚动量会偏小，导致末尾几行永远滚不到。
            int total = 0;
            for (ProcRow r : rows) total += procRowHeight(r);
            int maxScroll = Math.max(0, total - listH);
            int scroll = Math.max(0, Math.min(ui2ProcScroll, maxScroll));
            ui2ProcScroll = scroll;
            java.awt.Shape oldClip = g.getClip();
            g.clip(new java.awt.Rectangle(rx + 1, rowTop, rw - 2, listH));
            drawProcTreeRows(g, rx, rowTop, rw, listH, rows, scroll,
                    cPid, cCpu, cMem, cDisk, cConn, dc);
            g.setClip(oldClip);
            // 右侧滚动条：内容超出可视高度时才出现
            drawUi2Scrollbar(g, rx, rowTop, rw, listH, total, scroll);
            if (rows.size() <= 1) {
                txt(g, t("正在采集...", "collecting..."), rx + 14, ty + 40,
                        mono(Font.PLAIN, 10), theme.HINT);
            }
        }

        /** 画 WinUI 进程页的树形行（分类 / 应用分组 / 进程） */
        private void drawProcTreeRows(Graphics2D g, int rx, int rowTop, int rw, int listH,
                                      java.util.List<ProcRow> rows, int scroll,
                                      int cPid, int cCpu, int cMem, int cDisk, int cConn, Color dc) {
        int yy = rowTop - scroll;
        for (int i = 0; i < rows.size(); i++) {
            ProcRow r = rows.get(i);
            int rh = procRowHeight(r);
            if (yy + rh <= rowTop) { yy += rh; continue; }
            if (yy >= rowTop + listH) break;
            boolean sel = r.key != null && r.key.equals(ui2ProcSelKey);
            if (r.kind == 0) {
                // 分类行：应用 / 后台进程
                if (sel) {
                    g.setColor(alpha(dc, 46));
                    g.fill(rr(rx + 2, yy + 1, rw - 4, rh - 3, 5));
                }
                boolean exp = procNodeExpanded(r.key, r.catKind);
                drawChevron(g, cPid + 5, yy + rh / 2 - 1, exp);
                txt(g, r.label, cPid + 20, yy + rh - 8, mono(Font.BOLD, 12), theme.TEXT);
                String cntTxt = "(" + r.count + ")";
                Font cf = mono(Font.PLAIN, 9);
                int cw2 = g.getFontMetrics(cf).stringWidth(cntTxt);
                txt(g, cntTxt, cPid + 20 + g.getFontMetrics(mono(Font.BOLD, 12)).stringWidth(r.label)
                        + 8, yy + rh - 9, cf, theme.HINT);
                txt(g, fmt("%.1f", r.cpu), cCpu, yy + rh - 8, mono(Font.PLAIN, 10), theme.TEXT);
                txt(g, fmtProcMem(r.mem), cMem, yy + rh - 8, mono(Font.PLAIN, 10), theme.SUBTEXT);
                double[] agg = sumProcIo((r.catKind == PROC_APP) ? userProcs()
                        : (r.catKind == PROC_BG) ? backgroundProcs() : systemProcs());
                txt(g, fmtBps(agg[0]), cDisk, yy + rh - 8, mono(Font.PLAIN, 10), theme.SUBTEXT);
                txt(g, agg[1] > 0 ? fmt("%.0f", agg[1]) : "--", cConn, yy + rh - 8,
                        mono(Font.PLAIN, 10), theme.SUBTEXT);
            } else if (r.kind == 1) {
                // 应用分组行
                if (sel) {
                    g.setColor(alpha(dc, 46));
                    g.fill(rr(rx + 2, yy + 1, rw - 4, rh - 3, 5));
                }
                boolean exp = procNodeExpanded(r.key, r.catKind);
                drawChevron(g, cPid + 16, yy + rh / 2 - 1, exp);
                int iconX = cPid + 30;
                drawProcIcon(g, r.grp != null && !r.grp.items.isEmpty()
                        ? r.grp.items.get(0) : null, iconX, yy + (rh - 16) / 2, r.label);
                int nameX = iconX + 20;
                int nameW = cCpu - nameX - 30;
                Font gf = mono(Font.BOLD, 11);
                txtFit(g, r.label, nameX, yy + rh - 6, gf, theme.TEXT, nameW);
                String cntTxt = "(" + r.count + ")";
                Font cf = mono(Font.PLAIN, 9);
                txt(g, cntTxt, nameX + Math.min(g.getFontMetrics(gf).stringWidth(r.label), nameW) + 6,
                        yy + rh - 7, cf, theme.HINT);
                txt(g, fmt("%.1f", r.cpu), cCpu, yy + rh - 6, mono(Font.PLAIN, 10), theme.TEXT);
                txt(g, fmtProcMem(r.mem), cMem, yy + rh - 6, mono(Font.PLAIN, 10), theme.SUBTEXT);
                double[] agg = sumProcIo(r.grp == null ? java.util.Collections.emptyList() : r.grp.items);
                txt(g, fmtBps(agg[0]), cDisk, yy + rh - 6, mono(Font.PLAIN, 10), theme.SUBTEXT);
                txt(g, agg[1] > 0 ? fmt("%.0f", agg[1]) : "--", cConn, yy + rh - 6,
                        mono(Font.PLAIN, 10), theme.SUBTEXT);
            } else {
                // 进程行
                if (sel) {
                    g.setColor(alpha(dc, 54));
                    g.fill(rr(rx + 2, yy + 1, rw - 4, rh - 2, 5));
                }
                int iconX = cPid + 46;
                drawProcIcon(g, r.proc, iconX, yy + (rh - 14) / 2, r.label);
                txt(g, String.valueOf(r.proc.pid), cPid + 4, yy + rh - 5, mono(Font.PLAIN, 9), theme.HINT);
                txtFit(g, r.label, iconX + 18, yy + rh - 5, mono(Font.PLAIN, 10), theme.SUBTEXT,
                        cCpu - iconX - 30);
                txt(g, fmt("%.1f", r.cpu), cCpu, yy + rh - 5, mono(Font.PLAIN, 10), theme.TEXT);
                txt(g, fmtProcMem(r.mem), cMem, yy + rh - 5, mono(Font.PLAIN, 10), theme.SUBTEXT);
                txt(g, fmtBps(r.proc.diskBps), cDisk, yy + rh - 5, mono(Font.PLAIN, 10), theme.SUBTEXT);
                txt(g, r.proc.tcpConns > 0 ? String.valueOf(r.proc.tcpConns) : "--", cConn,
                        yy + rh - 5, mono(Font.PLAIN, 10), theme.SUBTEXT);
                if (sel) drawProcRowButtons(g, r, rx, rw, yy, rh);
            }
            yy += rh;
        }
        }

        /** 聚合一组进程的磁盘速率与 TCP 连接数 -> {diskBps, connCount} */
        private double[] sumProcIo(java.util.List<Proc> items) {
            double disk = 0, conn = 0;
            for (Proc p : items) { disk += p.diskBps; conn += p.tcpConns; }
            return new double[]{disk, conn};
        }

        /** 选中进程行右侧的 3 个常用操作按钮：结束 / 打开文件位置 / 更多 */
        private static final int ROW_BTN_W = 22, ROW_BTN_H = 18, ROW_BTN_GAP = 3;

        private Rectangle[] ui2ProcRowBtnRects(int rx, int rw, int yy, int rh) {
            int x = rx + rw - 94;
            int by = yy + (rh - ROW_BTN_H) / 2;
            return new Rectangle[]{
                    new Rectangle(x, by, ROW_BTN_W, ROW_BTN_H),
                    new Rectangle(x + (ROW_BTN_W + ROW_BTN_GAP), by, ROW_BTN_W, ROW_BTN_H),
                    new Rectangle(x + (ROW_BTN_W + ROW_BTN_GAP) * 2, by, ROW_BTN_W, ROW_BTN_H)
            };
        }

        /** 画行内快捷按钮（仅选中进程行显示，保持列表简洁） */
        private void drawProcRowButtons(Graphics2D g, ProcRow r, int rx, int rw, int yy, int rh) {
            Rectangle[] bs = ui2ProcRowBtnRects(rx, rw, yy, rh);
            boolean canEnd = !r.protectedProc;
            for (int k = 0; k < bs.length; k++) {
                Rectangle b = bs[k];
                boolean dis = (k == 0 && !canEnd);
                boolean hov = (ui2RowBtnHover == k && !dis);
                g.setColor(hov ? alpha(theme.TEXT, 42)
                        : (theme.light ? new Color(0, 0, 0, 10) : new Color(255, 255, 255, 14)));
                g.fill(rr(b.x, b.y, b.width, b.height, 4));
                g.setColor(theme.BORDER);
                g.setStroke(STROKE_1);
                g.draw(rr(b.x + 0.5f, b.y + 0.5f, b.width - 1, b.height - 1, 4));
                Color fg = dis ? theme.HINT : (hov ? theme.TEXT : theme.SUBTEXT);
                int cx = b.x + b.width / 2, cy = b.y + b.height / 2;
                if (k == 0) {
                    // 结束进程
                    txt(g, "×", cx - 3, cy + 4, mono(Font.BOLD, 13), fg);
                } else if (k == 1) {
                    // 打开文件位置：极简文件夹轮廓
                    g.setColor(fg);
                    g.drawRect(cx - 6, cy - 3, 12, 7);
                    g.drawLine(cx - 6, cy - 1, cx + 6, cy - 1);
                    g.fillRect(cx - 5, cy - 5, 5, 2);
                } else {
                    // 更多操作：三点
                    g.setColor(fg);
                    for (int d = -1; d <= 1; d++) g.fillOval(cx + d * 4 - 1, cy - 1, 2, 2);
                }
            }
            g.setStroke(STROKE_1);
        }

        /** 命中选中进程行的快捷按钮：返回 0/1/2，未命中返回 -1 */
        private int ui2ProcRowButtonAt(double x, double y) {
            if (ui2ProcSelKey == null) return -1;
            int[] geom = ui2ProcScrollGeom();
            int rowTop = geom[0], listH = geom[1];
            if (y < rowTop || y > rowTop + listH) return -1;
            int rx = ui2MainX(), rw = ui2MainW();
            int scroll = Math.max(0, ui2ProcScroll);
            int yy = rowTop - scroll;
            java.util.List<ProcRow> rows = ui2ProcRows();
            for (ProcRow r : rows) {
                int rh = procRowHeight(r);
                if (r.kind == 2 && r.key != null && r.key.equals(ui2ProcSelKey)
                        && y >= yy && y < yy + rh) {
                    Rectangle[] bs = ui2ProcRowBtnRects(rx, rw, yy, rh);
                    for (int k = 0; k < bs.length; k++)
                        if (bs[k].contains(x, y)) return k;
                    return -1;
                }
                yy += rh;
            }
            return -1;
        }

        /** 进程树的最大滚动量（像素） */
        private int ui2ProcMaxScroll() {
            int[] g = ui2ProcScrollGeom();
            return Math.max(0, g[2] - g[1]);
        }

        /** 进程列表滚动几何：返回 {列表顶 y, 列表可视高, 内容总高} */
        private int[] ui2ProcScrollGeom() {
            int ty = ui2MainY() + 48;
            int th = layout.h - 16 - ty;
            int rowTop = ty + UI2_TAB_H + 30;
            int listH = th - UI2_TAB_H - 32;
            int total = 0;
            for (ProcRow r : ui2ProcRows()) total += procRowHeight(r);
            return new int[]{rowTop, listH, total};
        }

        /** 进程列表右侧滚动条（内容超出可视高度时才画） */
        private void drawUi2Scrollbar(Graphics2D g, int rx, int rowTop, int rw, int listH,
                                      int total, int scroll) {
            if (total <= listH || listH <= 0) return;
            int sbW = 6;
            int sbX = rx + rw - 10 - sbW;
            int sbH = listH;
            g.setColor(theme.light ? new Color(0, 0, 0, 14) : new Color(255, 255, 255, 12));
            g.fill(rr(sbX, rowTop, sbW, sbH, 3));
            int thumbH = Math.max(26, (int) (sbH * ((double) listH / total)));
            int travel = Math.max(1, sbH - thumbH);
            int thumbY = rowTop + (int) (travel * ((double) scroll / Math.max(1, total - listH)));
            g.setColor(theme.light ? new Color(0, 0, 0, 60) : new Color(255, 255, 255, 78));
            g.fill(rr(sbX, thumbY, sbW, thumbH, 3));
        }

        /** 绘制带省略号的文本：超出宽度就截断，避免长标题穿出列 */
        private void txtFit(Graphics2D g, String s, int x, int y, Font f, Color c, int maxW) {
            if (s == null || s.isEmpty()) return;
            Font use = fontFor(s, f);
            g.setFont(use);
            java.awt.FontMetrics fm = g.getFontMetrics();
            if (fm.stringWidth(s) <= maxW) {
                g.setColor(c);
                g.drawString(s, x, y);
                return;
            }
            String ell = "…";
            int ew = fm.stringWidth(ell);
            int lo = 0, hi = s.length();
            while (lo < hi) {
                int mid = (lo + hi + 1) / 2;
                if (fm.stringWidth(s.substring(0, mid)) + ew <= maxW) lo = mid; else hi = mid - 1;
            }
            if (lo > 0 && Character.isHighSurrogate(s.charAt(lo - 1))) lo--;   // 别把代理对劈开
            g.setColor(c);
            g.drawString(s.substring(0, lo) + ell, x, y);
        }

        /** 展开 / 收起某个节点 */
        private void toggleProcNode(ProcRow r) {
            boolean exp = procNodeExpanded(r.key, r.catKind);
            if (exp) {
                ui2ProcCollapsed.add(r.key);
                ui2ProcExpanded.remove(r.key);
            } else {
                ui2ProcCollapsed.remove(r.key);
                ui2ProcExpanded.add(r.key);
            }
        }

        /** 当前选中项是否允许结束（后台进程受保护，分类行不可结束） */
        private boolean canEndSelected() {
            String key = ui2ProcSelKey;
            if (key == null) return false;
            for (ProcRow r : ui2ProcRows()) {
                if (r.key.equals(key)) {
                    if (r.protectedProc) return false;
                    return r.kind == 2 || r.kind == 1;
                }
            }
            return false;
        }

        /** 行高（分类 / 分组 / 进程） */
        private int procRowHeight(ProcRow r) {
            if (r.kind == 0) return UI2_CAT_ROW_H;
            if (r.kind == 1) return UI2_GRP_ROW_H;
            return UI2_CHILD_ROW_H;
        }

        /** 画进程图标：取不到就画一个带首字母的占位方块 */
        private void drawProcIcon(Graphics2D g, Proc p, int x, int y, String label) {
            java.awt.image.BufferedImage img = null;
            if (p != null) img = procIcon(p.pid, 16);
            if (img != null) {
                java.awt.Graphics2D ig = (java.awt.Graphics2D) g.create();
                ig.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                        java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                ig.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING,
                        java.awt.RenderingHints.VALUE_RENDER_QUALITY);
                ig.drawImage(img, x, y, 16, 16, null);
                ig.dispose();
                return;
            }
            // 占位：圆角方块 + 首字母
            Color tone = alpha(theme.TEXT, 40);
            g.setColor(tone);
            g.fill(rr(x, y, 15, 15, 4));
            String ch = label == null || label.isEmpty() ? "?" : label.substring(0, 1).toUpperCase();
            Font f = cjk(Font.BOLD, 9);
            g.setFont(f);
            int tw = g.getFontMetrics().stringWidth(ch);
            txt(g, ch, x + (15 - tw) / 2, y + 11, f, alpha(theme.TEXT, 150));
        }

        /** 展开/收起箭头 */
        private void drawChevron(Graphics2D g, int cx, int cy, boolean expanded) {
            java.awt.geom.Path2D p = new java.awt.geom.Path2D.Double();
            if (expanded) {
                p.moveTo(cx - 4, cy - 2.5);
                p.lineTo(cx + 4, cy - 2.5);
                p.lineTo(cx, cy + 3);
            } else {
                p.moveTo(cx - 2.5, cy - 4);
                p.lineTo(cx + 3, cy);
                p.lineTo(cx - 2.5, cy + 4);
            }
            p.closePath();
            g.setColor(theme.SUBTEXT);
            g.fill(p);
        }

        /** 表头点击排序：CPU% / MEM / 磁盘 / 连接，点同列回到默认树形 */
        private boolean ui2ProcHeaderClick(double x, double y) {
            int ty = ui2MainY() + 48;
            int top = ty + UI2_TAB_H + 6, bot = ty + UI2_TAB_H + 28;
            if (y < top || y > bot) return false;
            int rx = ui2MainX(), rw = ui2MainW();
            int cCpu = rx + rw - 318, cMem = rx + rw - 258,
                    cDisk = rx + rw - 188, cConn = rx + rw - 118;
            int col = 0;
            if (x >= cCpu - 6 && x < cMem - 10) col = 1;
            else if (x >= cMem - 6 && x < cDisk - 10) col = 2;
            else if (x >= cDisk - 6 && x < cConn - 10) col = 3;
            else if (x >= cConn - 6 && x < rx + rw - 94) col = 4;
            if (col == 0) return false;
            ui2ProcSort = (ui2ProcSort == col) ? 0 : col;
            ui2ProcScroll = 0;
            ui2ProcSelKey = null;
            getContentPane().repaint();
            return true;
        }

        /** 进程页命中测试：返回命中的行（null = 没命中） */
        private ProcRow ui2ProcRowAt(double x, double y) {
            int rx = ui2MainX(), rw = ui2MainW();
            int ty = ui2MainY() + 48;
            int th = layout.h - 16 - ty;
            int rowTop = ty + UI2_TAB_H + 30;
            if (x < rx || x > rx + rw || y < rowTop || y > ty + th) return null;
            java.util.List<ProcRow> rows = ui2ProcRows();
            int scroll = Math.max(0, ui2ProcScroll);
            int yy = rowTop - scroll;
            for (int i = 0; i < rows.size(); i++) {
                ProcRow r = rows.get(i);
                int rh = procRowHeight(r);
                if (y >= yy && y < yy + rh) return r;
                yy += rh;
            }
            return null;
        }

        /**
         * 右键命中检测：点中的是进程行才返回 Proc。
         * 分类行（kind 0）与应用分组行（kind 1）不弹进程菜单。
         */
        private Proc procRowAt(double x, double y) {
            ProcRow r = ui2ProcRowAt(x, y);
            if (r == null || r.kind != 2) return null;
            return r.proc;
        }

        /**
         * 绘制 WinUI 主区标题（设备名 + 规格 + 实时标签 + GPU 传感器）。
         * 单独拆出来是为了让标题在过渡时用「淡出淡入」而非跟图表一起平移——
         * 标题文字较宽，平移过程中会与相邻页文字互相压叠，难以辨认。
         */
        private void drawWinUITitle(Graphics2D g, int idx, int rx, int ry, int rw) {
            Color dc = ui2DeviceColor(idx);
            g.setColor(dc);
            g.fill(rr(rx + 4, ry + 6, 3, 32, 2));
            txt(g, ui2DeviceTitle(idx), rx + 16, ry + 16, mono(Font.BOLD, 22), theme.TEXT);
            txt(g, ui2DeviceSpec(idx), rx + 16, ry + 35, cjk(Font.PLAIN, 11), theme.SUBTEXT);
            // 表格页（启动应用 / 服务 / 用户）右上角是动作按钮，这里不能再画「60 秒 · 实时」，
            // 否则会与按钮文字叠在一起。
            if (idx < UI2_PAGE_STARTUP) {
                String winLbl = t("60 秒 · 实时", "60s · Live");
                g.setFont(cjk(Font.PLAIN, 10));
                int wl = g.getFontMetrics().stringWidth(winLbl);
                txt(g, winLbl, rx + rw - wl - 12, ry + 16, cjk(Font.PLAIN, 10), theme.HINT);
                g.setColor(dc);
                g.fillOval(rx + rw - wl - 20, ry + 11, 5, 5);
            }

            // GPU 页：标题区右侧并列显示实时传感器读数（温度 / 风扇 / 功耗）
            if (idx == 4 && hasGpuSensors()) {
                String s = "";
                if (gpuTempC > 0) s += gpuTempText();
                if (gpuFanRpm > 0 || gpuFanPct >= 0) s += (s.isEmpty() ? "" : "   ") + gpuFanText();
                if (gpuPowerW >= 0) s += (s.isEmpty() ? "" : "   ") + gpuPowerText();
                if (!s.isEmpty()) {
                    Font sf = mono(Font.PLAIN, 11);
                    g.setFont(sf);
                    int sw = g.getFontMetrics().stringWidth(s);
                    txt(g, s, rx + rw - sw - 12, ry + 38, sf, theme.SUBTEXT);
                }
            }
        }

        /**
         * 绘制 WinUI 右侧主区（标题 + 2x2 四象限 + 底部参数区）。
         *
         * idx 指定绘制哪个设备页，alpha 控制整体不透明度，dx 为水平位移（像素）。
         * 过渡动画靠同时调用两次（旧页 + 新页）实现交叉淡化，
         * 所以这里必须按 idx 渲染而不是读全局 ui2Selected。
         */
        private void drawWinUIMain(Graphics2D g, int idx, int rx, int ry, int rw,
                                   int statsH, int qy, int qw, int qh, int qGap) {
            if (idx == 5) {
                // 进程页：独立表格 + 结束进程按钮，不走四象限布局
                drawWinUIProcPage(g, rx, ry, rw);
                return;
            }
            if (idx >= UI2_PAGE_STARTUP) {
                // 表格页（启动应用 / 服务 / 用户）：不走四象限布局
                drawWinUITablePage(g, idx, rx, ry, rw);
                return;
            }
            drawWinUITitle(g, idx, rx, ry, rw);
            drawWinUIBody(g, idx, rx, ry, rw, statsH, qy, qw, qh, qGap, 1f, 0f);
        }

        // ==================================================================
        // 表格页：启动应用 / 服务 / 用户 共用一套几何、绘制与命中检测。
        // 三个页面的数据源与操作各不相同，但视觉与信息架构完全一致，
        // 所以只写一份绘制代码，把数据换成 UiTablePage 即可。
        // ==================================================================
        /** 列头高度 / 行高度（服务页要留一行放可执行路径） */
        private static final int UI2_TBL_HEAD_H = 26;
        private static final int UI2_TBL_ROW_H = 30;

        private UiTablePage ui2TblPage(int idx) {
            switch (idx) {
                case UI2_PAGE_STARTUP: return pageStartup;
                case UI2_PAGE_SERVICES: return pageServices;
                case UI2_PAGE_USERS: return pageUsers;
                default: return null;
            }
        }

        /** 列表区的顶部（标题下方） */
        private int ui2TblBodyTop() { return ui2MainY() + 48; }

        /** 一屏能放几行 */
        private int ui2TblRows() {
            int h = layout.h - 16 - ui2TblBodyTop();
            return Math.max(1, h / UI2_TBL_ROW_H);
        }

        private int ui2TblMaxScroll() {
            UiTablePage p = ui2TblPage(ui2Selected);
            if (p == null) return 0;
            return Math.max(0, (p.rows.size() - ui2TblRows()) * UI2_TBL_ROW_H);
        }

        /** 列几何：[x, w, x, w, ...]，宽度已按各列相对比例归一 */
        private double[] ui2TblCols() {
            UiTablePage p = ui2TblPage(ui2Selected);
            if (p == null) return new double[0];
            int total = ui2MainW() - 24;
            double sum = 0;
            for (double w : p.colW) sum += w;
            if (sum <= 0) sum = 1;
            double[] xs = new double[p.headers.length + 1];
            for (int i = 0; i < p.headers.length; i++) {
                xs[i + 1] = xs[i] + total * p.colW[i] / sum;
            }
            double[] out = new double[p.headers.length * 2];
            for (int i = 0; i < p.headers.length; i++) {
                out[i * 2] = ui2MainX() + 12 + xs[i];
                out[i * 2 + 1] = xs[i + 1] - xs[i] - 8;
            }
            return out;
        }

        private Rectangle ui2TblRowRect(int row) {
            int first = ui2TblScroll / UI2_TBL_ROW_H;
            int y = ui2TblBodyTop() + UI2_TBL_HEAD_H + (row - first) * UI2_TBL_ROW_H;
            return new Rectangle(ui2MainX() + 4, y, ui2MainW() - 8, UI2_TBL_ROW_H);
        }

        /** 由鼠标纵坐标反查行号；不在列表区内返回 -1 */
        private int ui2TblRowAt(double y) {
            UiTablePage p = ui2TblPage(ui2Selected);
            if (p == null) return -1;
            int top = ui2TblBodyTop() + UI2_TBL_HEAD_H;
            if (y < top) return -1;
            int first = ui2TblScroll / UI2_TBL_ROW_H;
            int r = first + (int) ((y - top) / UI2_TBL_ROW_H);
            if (r < 0 || r >= p.rows.size()) return -1;
            return r;
        }

        /** 页面右上角的动作按钮标签（宽度见 ui2TblActionWidths，两者必须一一对应） */
        private String[] ui2TblActionLabels(int idx) {
            switch (idx) {
                case UI2_PAGE_STARTUP:
                    return new String[]{t("启用 / 禁用", "Enable / disable"), t("刷新", "Refresh")};
                case UI2_PAGE_SERVICES:
                    return new String[]{t("启动", "Start"), t("停止", "Stop"),
                            t("重启", "Restart"), t("刷新", "Refresh")};
                case UI2_PAGE_USERS:
                    return new String[]{t("锁定", "Lock"), t("注销", "Sign out"),
                            t("关闭", "Shut down"), t("重启", "Restart"), t("刷新", "Refresh")};
                default: return new String[0];
            }
        }

        /** 自绘按钮没有字体度量可用，宽度取经验值：容纳 CJK 字符加内边距 */
        private int[] ui2TblActionWidths(int idx) {
            switch (idx) {
                case UI2_PAGE_STARTUP: return new int[]{82, 52};
                case UI2_PAGE_SERVICES: return new int[]{52, 52, 52, 52};
                case UI2_PAGE_USERS: return new int[]{52, 52, 52, 52, 52};
                default: return new int[0];
            }
        }

        private Rectangle[] ui2TblActionRects(int idx) {
            String[] labs = ui2TblActionLabels(idx);
            int[] ws = ui2TblActionWidths(idx);
            Rectangle[] out = new Rectangle[labs.length];
            int x = ui2MainX() + ui2MainW(), y = ui2MainY() + 4, bh = 24, gap = 6;
            for (int i = labs.length - 1; i >= 0; i--) {
                x -= ws[i];
                out[i] = new Rectangle(x, y, ws[i], bh);
                x -= gap;
            }
            return out;
        }

        /** 表格页整体绘制 */
        private void drawWinUITablePage(Graphics2D g, int idx, int rx, int ry, int rw) {
            drawWinUITitle(g, idx, rx, ry, rw);
            UiTablePage p = ui2TblPage(idx);
            // 动作按钮画在标题栏右侧
            Rectangle[] bts = ui2TblActionRects(idx);
            String[] labs = ui2TblActionLabels(idx);
            for (int i = 0; i < bts.length; i++) drawUi2TableButton(g, bts[i], labs[i]);
            if (p == null) {
                txt(g, t("正在采集…", "Collecting…"), ui2MainX() + 12, ui2TblBodyTop() + 30,
                        cjk(Font.PLAIN, 12), theme.HINT);
                return;
            }
            double[] cols = ui2TblCols();
            int top = ui2TblBodyTop();
            // 列头
            for (int c = 0; c < p.headers.length && c * 2 + 1 < cols.length; c++) {
                String h = p.headers[c];
                if (p.sortCol == c) h = h + (p.sortDir > 0 ? " ▲" : " ▼");
                txt(g, h, (int) cols[c * 2] + 4, top + 18, cjk(Font.BOLD, 10), theme.SUBTEXT);
            }
            g.setColor(theme.BORDER);
            g.setStroke(STROKE_1);
            g.drawLine(rx, top + UI2_TBL_HEAD_H, rx + rw, top + UI2_TBL_HEAD_H);
            // 行（裁剪到列表区，避免溢出到窗口底部）
            int first = ui2TblScroll / UI2_TBL_ROW_H;
            int last = Math.min(p.rows.size(), first + ui2TblRows());
            java.awt.Shape oldClip = g.getClip();
            g.setClip(new Rectangle(ui2MainX(), top + UI2_TBL_HEAD_H,
                    ui2MainW(), (last - first) * UI2_TBL_ROW_H));
            for (int i = first; i < last; i++) {
                UiTableRow r = p.at(i);
                if (r == null) continue;
                Rectangle rowR = ui2TblRowRect(i);
                if (i == ui2TblSel) {
                    g.setColor(theme.light ? new Color(0, 0, 0, 12) : new Color(255, 255, 255, 16));
                    g.fill(rr(rowR.x, rowR.y, rowR.width, rowR.height, 4));
                }
                for (int c = 0; c < p.headers.length && c * 2 + 1 < cols.length; c++) {
                    String v = r.cells[c] == null ? "" : r.cells[c];
                    Font cf = cjk(c == 0 ? Font.BOLD : Font.PLAIN, 11);
                    txt(g, ui2Ellipsize(v, g, (int) cols[c * 2 + 1] - 8, cf),
                            (int) cols[c * 2] + 4, rowR.y + 15, cf,
                            c == 0 ? theme.TEXT : theme.SUBTEXT);
                }
                if (r.sub != null && !r.sub.isEmpty()) {
                    Font sf = mono(Font.PLAIN, 9);
                    txt(g, ui2Ellipsize(r.sub, g, ui2MainW() - 32, sf),
                            ui2MainX() + 16, rowR.y + 28, sf, theme.HINT);
                }
            }
            g.setClip(oldClip);
            // 滚动条
            int listH = (last - first) * UI2_TBL_ROW_H;
            if (p.rows.size() > ui2TblRows()) {
                drawUi2Scrollbar(g, ui2MainX(), ui2TblBodyTop() + UI2_TBL_HEAD_H,
                        ui2MainW(), listH, p.rows.size() * UI2_TBL_ROW_H, ui2TblScroll);
            }
        }

        /** 表格页的动作按钮：与「运行新任务」按钮同一套视觉 */
        private void drawUi2TableButton(Graphics2D g, Rectangle r, String label) {
            g.setColor(alpha(theme.TEXT, 16));
            g.fill(rr(r.x, r.y, r.width, r.height, r.height / 2));
            g.setColor(alpha(theme.TEXT, 70));
            g.setStroke(STROKE_1);
            g.draw(rr(r.x + 0.5f, r.y + 0.5f, r.width - 1, r.height - 1, r.height / 2));
            Font f = cjk(Font.PLAIN, 10);
            g.setFont(f);
            int tw = g.getFontMetrics().stringWidth(label);
            txt(g, label, r.x + (r.width - tw) / 2, r.y + r.height / 2 + 4, f, theme.SUBTEXT);
        }

        /** 超出列宽时截断并加省略号（自绘没有 JTable 的自动省略）；f 必须与 txt() 实际绘制用的字体一致 */
        private String ui2Ellipsize(String s, Graphics2D g, int maxW, Font f) {
            if (s == null) return "";
            Font old = g.getFont();
            g.setFont(fontFor(s, f));
            java.awt.FontMetrics fm = g.getFontMetrics();
            g.setFont(old);
            if (fm.stringWidth(s) <= maxW) return s;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < s.length(); i++) {
                sb.append(s.charAt(i));
                if (fm.stringWidth(sb + "…") > maxW) return sb + "…";
            }
            return s;
        }

        /**
         * 表格页点击：动作按钮 → 列头排序 → 行选中。
         * 服务 / 用户的破坏性操作先弹确认框，确认后再起后台线程执行。
         */
        private void ui2TableClick(double x, double y) {
            int idx = ui2Selected;
            UiTablePage p = ui2TblPage(idx);
            Rectangle[] bts = ui2TblActionRects(idx);
            for (int i = 0; i < bts.length; i++) {
                if (bts[i].contains(x, y)) {
                    ui2RunTableAction(idx, i, p == null ? -1 : ui2TblRowAt(y));
                    return;
                }
            }
            // 列头：点击排序
            if (p != null) {
                int top = ui2TblBodyTop();
                if (y >= top && y <= top + UI2_TBL_HEAD_H) {
                    double[] cols = ui2TblCols();
                    for (int c = 0; c < p.headers.length && c * 2 + 1 < cols.length; c++) {
                        if (x >= cols[c * 2] && x <= cols[c * 2] + cols[c * 2 + 1] + 8) {
                            p.sort(c);
                            getContentPane().repaint();
                            return;
                        }
                    }
                }
            }
            int row = ui2TblRowAt(y);
            if (row >= 0) {
                ui2TblSel = row;
                getContentPane().repaint();
            }
        }

        /**
         * 执行表格页动作。
         * 最后一项永远是「刷新」，直接后台重新采集；
         * 破坏性动作（停止 / 重启服务、注销、关机、重启）先弹确认框。
         */
        private void ui2RunTableAction(int idx, int action, int row) {
            UiTablePage p = ui2TblPage(idx);
            UiTableRow r = p == null ? null : p.at(row);
            Object tgt = r == null ? null : r.target;
            String[] labels = ui2TblActionLabels(idx);
            if (labels.length == 0) return;
            if (action == labels.length - 1) { scheduleUiPageRefresh(); return; }
            if (action < 0 || action >= labels.length) return;
            String head = labels[action];
            boolean needConfirm = (idx == UI2_PAGE_USERS && action >= 1)
                    || (idx == UI2_PAGE_SERVICES && action >= 1);
            if (needConfirm && !confirmAction(t("请确认", "Please confirm"), ui2DeviceTitle(idx),
                    t("确定要执行「" + head + "」吗？",
                            "Are you sure you want to \"" + head + "\"?"), head)) {
                return;
            }
            new Thread(() -> {
                String err = null;
                switch (idx) {
                    case UI2_PAGE_STARTUP:
                        err = toggleStartup(tgt instanceof StartupEntry
                                ? (StartupEntry) tgt : null);
                        break;
                    case UI2_PAGE_SERVICES: {
                        ServiceEntry se = tgt instanceof ServiceEntry ? (ServiceEntry) tgt : null;
                        err = controlService(se, action == 0 ? "start"
                                : action == 1 ? "stop" : "restart");
                        break;
                    }
                    case UI2_PAGE_USERS:
                        if (action == 0) err = lockWorkStation();
                        else if (action == 1)
                            err = signOutSession(tgt instanceof UserSession
                                    ? (UserSession) tgt : null);
                        else if (action == 2) err = powerAction("shutdown");
                        else if (action == 3) err = powerAction("restart");
                        break;
                }
                final String f = err;
                SwingUtilities.invokeLater(() -> {
                    scheduleUiPageRefresh();
                    if (f != null) showNotice(t("操作结果", "Result"), f);
                });
            }).start();
        }

        /**
         * 绘制 WinUI 主区主体（2x2 四象限 + 底部参数区）。
         * 不含标题——标题由调用方单独控制透明度与位移。
         */
        private void drawWinUIBody(Graphics2D g, int idx, int rx, int ry, int rw,
                                   int statsH, int qy, int qw, int qh, int qGap,
                                   float alpha, float dx) {
            int H = layout.h, pad = 16;
            java.awt.Composite oldC = g.getComposite();
            if (dx != 0f) g.translate(dx, 0);

            if (alpha < 0.999f) {
                g.setComposite(java.awt.AlphaComposite.getInstance(
                        java.awt.AlphaComposite.SRC_OVER, Math.max(0f, alpha)));
            }

            Object[][] quads = ui2Quads(idx);
            for (int i = 0; i < 4; i++) {
                int qx = rx + (i % 2) * (qw + qGap);
                int yy = qy + (i / 2) * (qh + qGap);
                if ("BARS".equals(quads[i][0])) {
                    drawWinUIBars(g, qx, yy, qw, qh, (String) quads[i][1], (Color) quads[i][2]);
                } else {
                    drawWinUIGraph(g, qx, yy, qw, qh, (String) quads[i][1],
                            (String) quads[i][2], (Color) quads[i][3], (double[]) quads[i][4]);
                }
            }
            drawWinUIStats(g, rx, H - pad - statsH, rw, statsH, idx);

            if (dx != 0f) g.translate(-dx, 0);
            if (alpha < 0.999f) g.setComposite(oldC);
        }

        /** 「运行新任务」按钮（次要样式胶囊） */
        private void drawRunTaskButton(Graphics2D g, Rectangle r) {
            String label = t("运行新任务", "Run new task");
            g.setColor(alpha(theme.TEXT, 16));
            g.fill(rr(r.x, r.y, r.width, r.height, r.height / 2));
            g.setColor(alpha(theme.TEXT, 70));
            g.setStroke(STROKE_1);
            g.draw(rr(r.x + 0.5f, r.y + 0.5f, r.width - 1, r.height - 1, r.height / 2));
            g.setStroke(STROKE_1);
            Font f = cjk(Font.PLAIN, 10);
            g.setFont(f);
            int tw = g.getFontMetrics().stringWidth(label);
            txt(g, label, r.x + (r.width - tw) / 2, r.y + r.height / 2 + 4, f, theme.SUBTEXT);
        }

        /** 「结束进程」胶囊按钮（禁用态置灰） */
        private void drawEndTaskButton(Graphics2D g, Rectangle r, boolean enabled) {
            String label = t("结束进程", "End task");
            Font f = cjk(enabled ? Font.BOLD : Font.PLAIN, 10);
            g.setFont(f);
            int tw = g.getFontMetrics().stringWidth(label);
            int tx = r.x + (r.width - tw) / 2;
            int ty = r.y + r.height / 2 + 4;
            if (enabled) {
                g.setColor(alpha(theme.ACCENT, 44));
                g.fill(rr(r.x, r.y, r.width, r.height, r.height / 2));
                g.setColor(alpha(theme.ACCENT, 165));
                g.setStroke(STROKE_1);
                g.draw(rr(r.x + 0.5f, r.y + 0.5f, r.width - 1, r.height - 1, r.height / 2));
                g.setStroke(STROKE_1);
                txt(g, label, tx, ty, f, theme.TEXT);
            } else {
                g.setColor(alpha(theme.TEXT, 14));
                g.fill(rr(r.x, r.y, r.width, r.height, r.height / 2));
                txt(g, label, tx, ty, f, theme.HINT);
            }
        }

        /** 进程内存：统一用 MB，小于 1MB 显示 0.x，避免混用 B/KB/MB 造成视觉杂乱 */
        private String fmtProcMem(long bytes) {
            if (bytes <= 0) return "--";
            if (bytes < 1024L * 1024L) return fmt("%.1f MB", bytes / (1024.0 * 1024.0));
            return fmtSize(bytes);
        }

        /** 进程磁盘 IO 速率格式化（字节/秒） */
        private String fmtBps(double bps) {
            if (bps < 1) return "--";
            if (bps < 1024) return fmt("%.0f B/s", bps);
            if (bps < 1024 * 1024) return fmt("%.0f KB/s", bps / 1024.0);
            return fmt("%.1f MB/s", bps / (1024.0 * 1024.0));
        }


        // ---- 绘制原语 ----
        /**
         * 圆角矩形路径（供填充/描边复用）。
         *
         * 性能：一帧要画几十个圆角矩形（面板/按钮/进度条），
         * 每次 new RoundRectangle2D 会产生大量短命对象与 GC 压力。
         * 这里复用一个可变实例——所有调用方都是「取到即用」（fill/draw 立即消费），
         * 不会持有引用，因此复用是安全的。
         */
        private final java.awt.geom.RoundRectangle2D.Float rrTmp = new java.awt.geom.RoundRectangle2D.Float();

        /** 圆角矩形路径（供填充/描边复用） */
        private java.awt.geom.RoundRectangle2D rr(int x, int y, int w, int h, int r) {
            int rad = Math.min(r, Math.min(w, h) / 2);
            rrTmp.setRoundRect(x, y, w, h, rad * 2, rad * 2);
            return rrTmp;
        }

        /** 圆角矩形路径（浮点版，用于 0.5 像素对齐的描边） */
        private java.awt.geom.RoundRectangle2D rr(float x, float y, float w, float h, int r) {
            int rad = Math.min(r, (int) (Math.min(w, h) / 2));
            rrTmp.setRoundRect(x, y, w, h, rad * 2, rad * 2);
            return rrTmp;
        }



        /** 卡片：柔和阴影 + 圆角底 + 圆角描边 */
        private void panel(Graphics2D g, int x, int y, int w, int h) {
            panel(g, x, y, w, h, 12);
        }

        private void panel(Graphics2D g, int x, int y, int w, int h, int radius) {
            // 纯透明卡片（透明度固定 100%），壁纸能完整透出。
            // 阴影单独压淡：全透之下若沿用 theme.shadow（alpha 90）会在卡片下缘
            // 露出一条明显黑边，与「纯透」相悖，这里只保留极淡的层次提示。
            g.setColor(new Color(theme.shadow.getRed(), theme.shadow.getGreen(),
                    theme.shadow.getBlue(), theme.shadow.getAlpha() / 4));
            g.fill(rr(x, y + 2, w, h, radius));

            g.setColor(theme.BORDER);
            g.setStroke(STROKE_1);
            g.draw(rr(x + 0.5f, y + 0.5f, w - 1, h - 1, radius));
        }

        /** 菜单项图标：用简单的几何符号区分四个入口 */
        private void drawMenuItemIcon(Graphics2D g, int i, int x, int cy) {
            Color c = i == 0 ? theme.MEM : i == 1 ? theme.ACCENT : i == 2 ? theme.GPU : theme.CPU;
            g.setColor(alpha(c, 210));
            if (i == 0) {           // 背景：层叠相框
                g.drawRect(x, cy - 6, 13, 11);
                g.drawLine(x + 2, cy + 2, x + 6, cy - 2);
                g.drawLine(x + 6, cy - 2, x + 9, cy + 1);
                g.fillOval(x + 9, cy - 5, 2, 2);
            } else if (i == 1) {    // 主题：调色盘圆点
                g.fillOval(x + 1, cy - 6, 7, 7);
                g.fillOval(x + 7, cy - 2, 6, 6);
            } else if (i == 2) {    // 字体：字形 A
                g.setFont(mono(Font.BOLD, 12));
                g.drawString("A", x, cy + 5);
            } else {                // 语言：地球经纬
                g.drawOval(x + 1, cy - 6, 11, 11);
                g.drawLine(x + 1, cy, x + 12, cy);
                g.drawLine(x + 6, cy - 6, x + 6, cy + 5);
            }
        }

        /**
         * 圆角下拉菜单浮层。
         * 动画三段叠加：整体按 ease-out 从上往下展开高度、透明度淡入、位置轻微上移归位。
         */
        private void drawMenuOverlay(Graphics2D g) {
            float p = (float) Math.max(0, Math.min(1, animMenu.shown));
            if (p <= 0.001f) return;
            Rectangle mr = menuRect();
            // ease-out cubic
            float e = 1f - (1f - p) * (1f - p) * (1f - p);
            int fullH = mr.height;
            int showH = Math.max(1, Math.round(fullH * e));
            int slide = Math.round((1f - e) * -10);   // 从下方 10px 滑上来

            Graphics2D mg = (Graphics2D) g.create();
            mg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            // 淡入完成后撤掉 AlphaComposite，避免文字/图标全程带透明合成开销
            if (p < 0.95f) {
                mg.setComposite(java.awt.AlphaComposite.getInstance(
                        java.awt.AlphaComposite.SRC_OVER, Math.min(1f, p * 1.6f)));
            }

            int mx = mr.x, my = mr.y + slide;
            // 阴影
            mg.setColor(theme.shadow);
            mg.fill(rr(mx + 1, my + 3, mr.width, showH, 12));
            // 主体（高度随动画增长，超出部分靠 clip 裁掉）
            java.awt.Shape oldClip = mg.getClip();
            mg.clip(new Rectangle(mx, my, mr.width, showH));
            mg.setColor(theme.PANEL);
            mg.fill(rr(mx, my, mr.width, fullH, 12));
            mg.setColor(theme.BORDER);
            mg.setStroke(STROKE_1);
            mg.draw(rr(mx + 0.5f, my + 0.5f, mr.width - 1, fullH - 1, 12));

            String[] labels = {
                    t("背景设置", "Background"), t("主题设计", "Theme"),
                    t("字体设置", "Font"), t("中 / EN", "EN / 中")
            };
            for (int i = 0; i < MENU_ITEM_COUNT; i++) {
                Rectangle ir = menuItemRect(i);
                int iy = ir.y + slide;
                float hov = (float) Math.max(0, Math.min(1, animMenuItems[i].shown));
                // 悬停高亮
                if (hov > 0.01f) {
                    mg.setColor(alpha(theme.ACCENT, (int) (54 * hov)));
                    mg.fill(rr(ir.x, iy, ir.width, ir.height, 7));
                }
                // 图标 + 文字
                drawMenuItemIcon(mg, i, ir.x + 10, iy + ir.height / 2 + 1);
                mg.setFont(cjk(Font.PLAIN, 12));
                int tw = mg.getFontMetrics().stringWidth(labels[i]);
                mg.setColor(hov > 0.4f ? theme.TEXT : theme.SUBTEXT);
                mg.drawString(labels[i], ir.x + MI_TEXT_X, iy + ir.height / 2 + 4);
                // 右端小箭头提示可进入
                mg.setColor(alpha(theme.HINT, 150));
                int ax = ir.x + ir.width - 16;
                mg.drawLine(ax - 2, iy + ir.height / 2 - 3, ax + 1, iy + ir.height / 2);
                mg.drawLine(ax + 1, iy + ir.height / 2, ax - 2, iy + ir.height / 2 + 3);
                // 分隔线（最后一项不画）
                if (i < MENU_ITEM_COUNT - 1) {
                    mg.setColor(alpha(theme.BORDER, 120));
                    mg.drawLine(ir.x + 6, iy + ir.height + 1, ir.x + ir.width - 6, iy + ir.height + 1);
                }
            }
            mg.setClip(oldClip);
            mg.dispose();
        }

        private void txt(Graphics2D g, String s, int x, int y, Font f, Color c) {
            Font use = fontFor(s, f);
            g.setFont(use);
            // 文字发光（Win7 Aero 风格）已整体停用：
            // 动态数值每帧都会生成辉光位图，是界面卡顿的来源之一。
            // 现在只画文字本体，不再走离屏渲染 + 高斯模糊。
            g.setColor(c);
            g.drawString(s, x, y);
        }

    }

    public static void main(String[] args) {
        // 提权子进程入口：以管理员身份写入/清除任务管理器替换项后提示并退出
        for (int i = 0; i < args.length; i++) {
            if ("--set-taskmgr".equals(args[i])) {
                boolean en = i + 1 < args.length && "on".equalsIgnoreCase(args[i + 1]);
                boolean ok = setTaskMgrReplacement(en);
                try {
                    javax.swing.JOptionPane.showMessageDialog(null,
                            ok ? (en ? "已开启：任务栏右键「任务管理器」、Ctrl+Alt+Del 和 Ctrl+Shift+Esc 将启动 PolarStar 任务管理器。"
                                     : "已关闭：已恢复系统自带任务管理器。")
                               : "操作失败：无法写入系统注册表。",
                            "PolarStar 任务管理器", javax.swing.JOptionPane.INFORMATION_MESSAGE);
                } catch (Throwable ignored) { }
                System.exit(ok ? 0 : 1);
            }
        }
        // 启动日志：Win7 虚拟机等环境若无法建窗，%TEMP%\PolarStar-startup.log 会记录环境与异常，
        // 方便定位问题（javaw 启动时没有控制台输出）。
        Thread.setDefaultUncaughtExceptionHandler((t, e) ->
                logStartupError("Uncaught in thread " + t.getName(), e));
        StringBuilder boot = new StringBuilder();
        boot.append("=== PolarStar startup ").append(new java.util.Date()).append(" ===\n");
        boot.append("os.name=").append(System.getProperty("os.name", "")).append('\n');
        boot.append("os.version=").append(System.getProperty("os.version", "")).append('\n');
        boot.append("os.arch=").append(System.getProperty("os.arch", "")).append('\n');
        boot.append("java.version=").append(System.getProperty("java.version", "")).append('\n');
        boot.append("java.home=").append(System.getProperty("java.home", "")).append('\n');
        boot.append("user.dir=").append(System.getProperty("user.dir", "")).append('\n');

        // 必须在任何 AWT/Swing 类初始化之前设置，否则不生效。
        //
        // Windows 10/11 用 OpenGL 管线：默认 D3D 管线会占用 DWM 重定向表面，
        // 窗口移动/销毁时可能残留白色矩形，并让深色标题栏属性无法生效。
        // Windows 7/8 不做强制：虚拟机 / 基本显示驱动常常没有可用 OpenGL，
        // 强制 OpenGL 可能导致无法创建窗口；且 Win7 本来也没有深色标题栏需求，
        // 因此恢复默认 D3D/GDI 管线最稳。
        boolean modernWindows = false;
        try {
            String osv = System.getProperty("os.version", "");
            modernWindows = osv.startsWith("10.") || osv.startsWith("11.");
        } catch (Throwable ignored) { }
        if (modernWindows) {
            if (System.getProperty("sun.java2d.opengl") == null) {
                System.setProperty("sun.java2d.opengl", "true");
            }
            // 关闭 D3D 管线，避免与 OpenGL 管线并存
            System.setProperty("sun.java2d.d3d", "false");
            System.setProperty("sun.java2d.noddraw", "true");
        } else {
            // 清掉旧快捷方式 / 启动参数里可能残留的 OpenGL 强制开关
            System.clearProperty("sun.java2d.opengl");
            System.setProperty("sun.java2d.d3d", "true");
            System.setProperty("sun.java2d.noddraw", "false");
        }
        boot.append("modernWindows=").append(modernWindows).append('\n');
        boot.append("sun.java2d.opengl=").append(System.getProperty("sun.java2d.opengl", "(default)")).append('\n');
        boot.append("sun.java2d.d3d=").append(System.getProperty("sun.java2d.d3d", "")).append('\n');
        boot.append("sun.java2d.noddraw=").append(System.getProperty("sun.java2d.noddraw", "")).append('\n');
        logStartupInfo(boot.toString());

        // 主动声明「按显示器感知 DPI」。
        // jpackage 生成的 exe 若被标记为 DPI-unaware，Windows 会做位图拉伸，
        // 而 Java 自身又按系统缩放渲染一次 —— 双重缩放会让文字与图表曲线发糊。
        // Win10 1703+ 用 PER_MONITOR_AWARE_V2，Win7/8 自动回退 SetProcessDPIAware()。
        enableDpiAwareness();

        SwingUtilities.invokeLater(() -> {
            try {
                new PerfMonitor().setVisible(true);
            } catch (Throwable e) {
                logStartupError("Startup failed", e);
                try {
                    javax.swing.JOptionPane.showMessageDialog(null,
                            "PolarStar 任务管理器启动失败：\n" + e
                                    + "\n\n详细信息已写入：\n" + startupLogFile().getAbsolutePath(),
                            "PolarStar 任务管理器", javax.swing.JOptionPane.ERROR_MESSAGE);
                } catch (Throwable ignored) { }
            }
        });
    }

    /** 启动诊断日志路径（%TEMP%\PolarStar-startup.log） */
    private static File startupLogFile() {
        String tmp = System.getProperty("java.io.tmpdir", ".");
        return new File(tmp, "PolarStar-startup.log");
    }

    private static void logStartupInfo(String text) {
        try (java.io.FileOutputStream fo = new java.io.FileOutputStream(startupLogFile(), false);
             java.io.OutputStreamWriter w = new java.io.OutputStreamWriter(fo, "UTF-8")) {
            w.write(text);
        } catch (Throwable ignored) { }
    }

    private static void logStartupError(String head, Throwable e) {
        try (java.io.FileOutputStream fo = new java.io.FileOutputStream(startupLogFile(), true);
             java.io.PrintWriter pw = new java.io.PrintWriter(new java.io.OutputStreamWriter(fo, "UTF-8"))) {
            pw.println();
            pw.println("[" + new java.util.Date() + "] " + head);
            if (e != null) e.printStackTrace(pw);
        } catch (Throwable ignored) { }
    }

    /** 向启动日志追加一行普通诊断信息（不打断程序） */
    private static void logStartupLine(String line) {
        try (java.io.FileOutputStream fo = new java.io.FileOutputStream(startupLogFile(), true);
             java.io.PrintWriter pw = new java.io.PrintWriter(new java.io.OutputStreamWriter(fo, "UTF-8"))) {
            pw.println("[" + new java.util.Date() + "] " + line);
        } catch (Throwable ignored) { }
    }
}
