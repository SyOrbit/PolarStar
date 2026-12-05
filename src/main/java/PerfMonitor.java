import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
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
 * PolarStar 性能监视器 - 16:9 横屏 · 专业数据面板
 * 自绘逻辑画布(960x540) + 整体等比缩放：任意窗口/全屏下不变形、不留白
 * CPU / RAM / GPU / 磁盘 / 网络 + 每线程占用 + 进程列表
 * 双主题（自动跟随 Windows）+ 自定义背景；纯 JDK，零第三方依赖，Java 8+ / x86 / x64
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

        Theme(boolean light, Palette p) {
            this.light = light;
            BG_TOP = p.bg; BG_BOTTOM = p.bg;
            SIDEBAR = p.panel; PANEL = p.panel; BORDER = p.border; GRID = p.grid;
            TEXT = p.text; SUBTEXT = p.sub; HINT = p.hint;
            CPU = p.cpu; GPU = p.gpu; MEM = p.mem; WARN = p.warn; DANGER = p.danger; ACCENT = p.accent;
            BUTTON_BG = light ? new Color(240, 240, 240) : new Color(26, 26, 26);
            BUTTON_BORDER = p.border;
            int scrimA = light ? 224 : 232;
            Color sc = light ? new Color(255, 255, 255, scrimA) : new Color(0, 0, 0, scrimA);
            SCRIM_L = sc; SCRIM_R = sc; SCRIM_TOP_L = sc; SCRIM_TOP_R = sc;
        }
    }

    // 预设方案 ID
    private static final String[] PALETTE_IDS = {"mono", "amber", "phosphor", "classic", "ocean", "paper", "custom"};
    private static final String[] PALETTE_ZH = {"黑白灰", "琥珀终端", "磷光绿", "经典仪表盘", "深海蓝", "复古纸面", "自定义主色"};
    private static final String[] PALETTE_EN = {"Monochrome", "Amber CRT", "Phosphor", "Classic", "Ocean", "Paper", "Custom"};

    // 系统默认字体（微软雅黑），白色文字，关闭文本抗锯齿走硬边缘
    private static final String MONO = "Microsoft YaHei";
    private static final String CJK = "Microsoft YaHei";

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

    private static final String BUILD_TAG = "build 2306";
    private static final int LW = 960, LH = 540; // 逻辑画布基准尺寸（仅用于最小窗口与比例参考）

    private volatile Theme theme;
    private String themeMode = "auto";
    private String paletteId = "mono";          // 当前配色方案
    private int customAccent = 0x4A90D9;        // 自定义主色 RGB
    private boolean langZh = true;   // true=中文 / false=英文

    private BufferedImage bgBase;
    private BufferedImage sourceImage;

    private Object osBean;
    private Method mTotalMem, mFreeMem, mCpuLoad;

    private final double[] cpuHistory = new double[60];
    private final double[] memHistory = new double[60];
    private final double[] gpuHistory = new double[60];

    // 当前大图显示的指标：0=CPU / 1=RAM / 2=GPU
    private volatile int chartIndex = 0;

    // 硬件信息（显示文本，按语言由原始值生成）
    private String cpuName = "", cpuSpec = "", gpuName = "", gpuSpec = "";
    private String memName = "", memSpec = "";
    private String cpuModel = "", gpuModel = "", memModel = "", ddrType = "";
    private int cpuCores = 0, cpuThreads = 0;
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

    // 每线程 / 进程
    private volatile double[] threadLoads;
    // volatile 保证引用可见性，从而保证被引用的 List 内容安全发布
    private volatile java.util.List<Proc> procs = new java.util.ArrayList<>();
    private volatile int procScroll = 0;      // 进程列表滚动偏移（行数）
    private volatile int procSelected = -1;   // 选中的进程行索引（-1=无）
    private volatile int threadScroll = 0;    // CPU 线程列表滚动偏移（行数）

    // 系统级统计
    private volatile int sysProcCount = 0;
    private volatile int sysThreadCount = 0;
    private volatile int sysHandleCount = 0;
    private volatile double cpuFreqGHz = 0;   // CPU 实时主频（MHz，来自性能计数器）
    private volatile double cpuMaxFreqGHz = 0; // CPU 标称/最高主频（GHz）

    private String gpuNameText = "显卡";
    private long gpuMemTotal = -1;
    private boolean gpuShared = false;

    // 画布缩放参数（供鼠标命中使用）
    private double viewScale = 1.0;
    private int viewOx = 0, viewOy = 0;

    // 头部按钮（逻辑坐标）
    // 画布宽 960：时钟在 706 之前，三个按钮 712 起，最右到 946（留 14px 边距）

    // 顶部三张指标卡：响应式布局后位置由 computeLayout 计算，仅间距为固定值
    private static final int CARD_GAP = 10;
    /** 指标卡矩形（响应式，随布局计算） */
    private Rectangle cardRect(int i) {
        Layout L = layout;
        return new Rectangle(L.mainX + i * (L.cardW + CARD_GAP), L.cardY, L.cardW, L.cardH);
    }

    // 进程面板：几何由响应式布局计算，行高为固定值
    private static final int PROC_ROW_H = 18;   // 进程列表行高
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
        int procX, procW;         // 进程面板
        int footerY;              // 页脚基线
        int btnBgX, btnThemeX, btnLangX;  // 顶部按钮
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
        int pad = 14;             // 外边距
        int gap = 10;             // 面板间距
        L.headerH = 44;

        int top = L.headerH + pad;              // 内容区顶部
        int bottom = h - pad - 18;               // 内容区底部（预留页脚）
        // 内容区高度不能小于 0：窗口极矮时若强行抬高，会让底栏与图表相互重叠
        int contentH = Math.max(0, bottom - top);

        // 顶部按钮（靠右排列）
        int btnY = 11, btnH = 22, btnW = 76, btnGap = 6;
        L.btnLangX = w - pad - 70;
        L.btnThemeX = L.btnLangX - btnGap - btnW;
        L.btnBgX = L.btnThemeX - btnGap - btnW;

        // 左侧栏宽度：随窗口宽度按比例增长，但不喧宾夺主
        int sideW = (int) Math.round(w * 0.248);
        sideW = Math.max(200, Math.min(300, sideW));
        L.sidebarX = pad; L.sidebarY = top; L.sidebarW = sideW; L.sidebarH = contentH;

        // 右侧主区域
        L.mainX = pad + sideW + gap;
        L.mainW = w - L.mainX - pad;

        // 指标卡行：高度固定，宽度三等分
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
        L.procX = L.mainX + L.threadW + botGap;
        L.procW = w - L.procX - pad;

        L.footerY = h - pad + 1;
    }

    /** 线程面板可见行数（按面板实际高度推算） */
    private int threadVisibleRows() {
        int listH = layout.botH - 30;
        return Math.max(1, listH / THREAD_ROW_H);
    }

    /** 进程面板可见行数（按面板实际高度推算，预留底部提示行空间避免末行被裁切） */
    private int procVisibleRows() {
        // 列表区顶部偏移 42，首行基线 +14，行高 18，底部还要留 12px 给提示行
        int usable = layout.botH - 42 - 14 - 12;
        return Math.max(1, usable / PROC_ROW_H);
    }

    /**
     * 同步布局：命中检测依赖 layout，而 layout 在 paintComponent 中更新。
     * 窗口尺寸变化到下一次重绘之间存在时间差，这里在事件前主动重算，
     * 保证「刚拖完窗口就点按钮」也能准确命中。
     */
    private void syncLayout() {
        int w = getContentPane().getWidth(), h = getContentPane().getHeight();
        if (w > 0 && h > 0 && (w != layout.w || h != layout.h)) {
            computeLayout(w, h);
        }
    }

    /** 顶部三个按钮的矩形（随窗口宽度右对齐，绘制与命中检测共用同一份） */
    private Rectangle btnBgRect() { return new Rectangle(layout.btnBgX, 11, 76, 22); }
    private Rectangle btnThemeRect() { return new Rectangle(layout.btnThemeX, 11, 76, 22); }
    private Rectangle btnLangRect() { return new Rectangle(layout.btnLangX, 11, 70, 22); }

    /** 线程面板几何（供绘制与命中检测共用） */
    private Rectangle threadRect() {
        return new Rectangle(layout.mainX, layout.botY, layout.threadW, layout.botH);
    }

    /** 进程面板几何 */
    private Rectangle procRect() {
        return new Rectangle(layout.procX, layout.botY, layout.procW, layout.botH);
    }

    // CPU 线程面板：几何由响应式布局计算，行高见 THREAD_ROW_H

    static final class Proc {
        String name;
        int pid;
        long mem;
        double cpu;
        int threads;
        int handles;
        Proc(String name, int pid, long mem, double cpu) {
            this.name = name; this.pid = pid; this.mem = mem; this.cpu = cpu;
        }
    }

    public PerfMonitor() {
        super("PolarStar · 性能监视器");
        themeMode = loadThemeMode();
        paletteId = loadPaletteId();
        customAccent = loadCustomAccent();
        theme = resolveTheme();
        langZh = loadLang();
        setIconImage(loadIcon());
        initMXBean();

        setDefaultCloseOperation(EXIT_ON_CLOSE);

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
        new Timer(2000, e -> {
            if (!gpuBusy.compareAndSet(false, true)) return;
            new Thread(() -> {
                try { queryGpuLoad(); } finally { gpuBusy.set(false); }
            }).start();
        }).start();
        // CPU 实时主频：常驻 typeperf 进程持续采集（每秒更新，零启动开销）
        new Timer(2000, e -> {
            if (!threadBusy.compareAndSet(false, true)) return;
            new Thread(() -> {
                try { queryThreadLoads(); } finally { threadBusy.set(false); }
            }).start();
        }).start();
        new Timer(2000, e -> {
            if (!procBusy.compareAndSet(false, true)) return;
            new Thread(() -> {
                try { queryProcesses(); } finally { procBusy.set(false); }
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
            @Override public void windowOpened(WindowEvent e) { applyTitleBarTheme(); }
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

    private void rebuildBackground() {
        int w = getWidth(), h = getHeight();
        if (w < 8 || h < 8) return;
        // 尺寸未变且图已存在则跳过
        if (w == bgW && h == bgH && bgBase != null) return;
        // 节流：60ms 内不重复构建（拖拽时约每秒触发数十次）
        long now = System.currentTimeMillis();
        if (now - bgLastBuild < 60) return;
        bgLastBuild = now;
        bgW = w; bgH = h;
        BufferedImage scaled = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = scaled.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        if (sourceImage != null) {
            double s = Math.max(w / (double) sourceImage.getWidth(), h / (double) sourceImage.getHeight());
            int nw = Math.max(1, (int) Math.round(sourceImage.getWidth() * s));
            int nh = Math.max(1, (int) Math.round(sourceImage.getHeight() * s));
            g.drawImage(sourceImage, (w - nw) / 2, (h - nh) / 2, nw, nh, this);
        } else {
            g.setPaint(new GradientPaint(0, 0, theme.BG_TOP, 0, h, theme.BG_BOTTOM));
            g.fillRect(0, 0, w, h);
        }
        if (sourceImage != null) {
            g.setPaint(new GradientPaint(0, 0, theme.SCRIM_L, w * 0.72f, 0, theme.SCRIM_R));
            g.fillRect(0, 0, w, h);
            g.setPaint(new GradientPaint(0, 0, theme.SCRIM_TOP_L, 0, 46, theme.SCRIM_TOP_R));
            g.fillRect(0, 0, w, 46);
        }
        g.dispose();
        bgBase = scaled;
        getContentPane().repaint();
    }

    private void chooseBackground() {
        String[] opts = sourceImage == null
                ? new String[]{t("选择图片", "Choose Image"), t("取消", "Cancel")}
                : new String[]{t("选择图片", "Choose Image"), t("恢复黑色壁纸", "Restore Black"), t("取消", "Cancel")};
        int pick = JOptionPane.showOptionDialog(this,
                sourceImage == null ? t("当前为黑色壁纸，可选择本地图片作为背景", "Black wallpaper is active. Choose a local image as background.")
                        : t("更换背景图片", "Change background image"),
                t("背景设置", "Background"), JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE,
                null, opts, opts[0]);
        if (pick == 0) {
            JFileChooser fc = new JFileChooser();
            fc.setDialogTitle(t("选择背景图片", "Choose Background Image"));
            fc.setFileFilter(new FileNameExtensionFilter(
                    t("图片 (jpg/png/bmp/gif)", "Images (jpg/png/bmp/gif)"), "jpg", "jpeg", "png", "bmp", "gif"));
            if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
            try {
                BufferedImage img = ImageIO.read(fc.getSelectedFile());
                if (img == null) throw new IOException(t("无法识别该图片", "Unsupported image"));
                sourceImage = img;
                rebuildBackground();
            } catch (Exception e) {
                JOptionPane.showMessageDialog(this, t("读取图片失败：", "Failed to read image: ") + e.getMessage(),
                        "PolarStar", JOptionPane.ERROR_MESSAGE);
            }
        } else if (pick == 1 && sourceImage != null) {
            sourceImage = null;
            rebuildBackground();
        }
    }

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
        double shown = -1;
        /** 当前是否仍在动画中 */
        boolean animating() {
            if (target < 0) return false;
            if (shown < 0) return true;
            return Math.abs(target - shown) > 0.002;
        }
        /** 推进一帧，返回是否仍在动画 */
        boolean step() {
            if (target < 0) return false;
            if (shown < 0) { shown = target; return false; }
            double d = target - shown;
            if (Math.abs(d) <= 0.002) { shown = target; return false; }
            // 每帧走 18% 的剩余距离，指数收敛，约 300ms 内到位
            shown += d * 0.18;
            return true;
        }
    }

    /** 三个主指标的动画值（显示用） */
    private final AnimValue animCpu = new AnimValue();
    private final AnimValue animMem = new AnimValue();
    private final AnimValue animGpu = new AnimValue();
    /** 磁盘占用动画值（按盘符索引） */
    private final java.util.Map<String, AnimValue> animDisks = new java.util.concurrent.ConcurrentHashMap<>();
    /** 三张卡片的悬停动画值（0=未悬停，1=完全悬停） */
    private final AnimValue[] animHover = {new AnimValue(), new AnimValue(), new AnimValue()};

    /** 动画定时器：仅在有动画进行时启动，收敛后自动停止 */
    private javax.swing.Timer animTimer = null;
    /** 悬停高亮的卡片索引，-1 表示无 */
    private volatile int hoverCard = -1;

    /**
     * 启动动画帧循环（若已在运行则忽略）。
     * 每帧推进所有动画值，有任何一项仍在动就重绘，否则停掉定时器。
     */
    private void ensureAnimating() {
        if (animTimer != null && animTimer.isRunning()) return;
        if (animTimer == null) {
            animTimer = new javax.swing.Timer(33, e -> {
                boolean moving = animCpu.step() | animMem.step() | animGpu.step();
                for (AnimValue av : animDisks.values()) {
                    if (av.step()) moving = true;
                }
                for (AnimValue av : animHover) {
                    if (av.step()) moving = true;
                }
                if (moving) {
                    getContentPane().repaint();
                } else {
                    // 全部收敛，停止定时器，恢复零开销
                    ((javax.swing.Timer) e.getSource()).stop();
                }
            });
            animTimer.setCoalesce(true);
        }
        animTimer.start();
    }

    // ------------------------------------------------------------------
    // 刷新
    // ------------------------------------------------------------------
    private void update() {
        clockText = new SimpleDateFormat("HH:mm:ss").format(new Date());

        double cpu = cpuLoad();
        if (cpu >= 0) {
            cpuVal = cpu;
            animCpu.target = cpu;              // 真实值交给动画平滑过渡
            push(cpuHistory, cpu);
        }

        long total = totalMemory(), free = freeMemory();
        if (total > 0) {
            memVal = (total - free) / (double) total;
            animMem.target = memVal;
            memAvail = t("可用 ", "free ") + fmtSize(free);
            memDetail = fmtSize(total - free) + " / " + fmtSize(total) + t(" 已用", " used");
            push(memHistory, memVal);
        }

        updateDisks();
        updateNet();
        SwingUtilities.invokeLater(() -> {
            ensureAnimating();
            getContentPane().repaint();
        });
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
                // 记录动画目标值，进度条平滑过渡
                animDisks.computeIfAbsent(drive, k -> new AnimValue()).target = pct;
                rows.add(drive + "|" + (int) Math.round(pct * 100) + "|"
                        + fmtSize(total - free) + " / " + fmtSize(total));
            }
        }
        diskRows = rows.toArray(new String[0]);
    }

    private void updateNet() {
        long[] c = readNetCounters();
        if (c == null) return;
        long now = System.currentTimeMillis();
        if (lastRecv >= 0 && lastNetMs > 0 && now > lastNetMs) {
            double sec = (now - lastNetMs) / 1000.0;
            long r = Math.max(0, (long) ((c[0] - lastRecv) / sec));
            long s = Math.max(0, (long) ((c[1] - lastSent) / sec));
            netRecv = fmtRate(r);
            netSent = fmtRate(s);
        }
        lastRecv = c[0];
        lastSent = c[1];
        lastNetMs = now;
    }

    // ------------------------------------------------------------------
    // 每线程 CPU：typeperf \Processor(*)\% Processor Time
    // ------------------------------------------------------------------
    private void queryThreadLoads() {
        if (!isWindows()) return;
        // 安全执行：合并 stderr、限时、显式关闭流，避免管道写满导致永久阻塞
        String out = execOutput(new String[]{
                "typeperf", "\\Processor(*)\\% Processor Time", "-sc", "1"
        }, 6000);
        if (out == null) return;
        java.util.List<String> lines = java.util.Arrays.asList(out.split("\n"));
        String header = null;
        int dataIdx = -1;
        for (int i = 0; i < lines.size(); i++) {
            String ln = lines.get(i);
            if (header == null) {
                if (ln.contains("\\Processor(")) header = ln;
                continue;
            }
            dataIdx = i;
            break;
        }
        if (header == null || dataIdx < 0) return;
        java.util.List<String> cols = splitCsvLine(header);
        java.util.List<String> vals = splitCsvLine(lines.get(dataIdx));
        if (cols.size() != vals.size() || cols.size() < 2) return;
        java.util.regex.Pattern pat = java.util.regex.Pattern.compile(
                "\\\\Processor\\((\\d+)\\)\\\\% Processor Time");
        java.util.List<Double> res = new java.util.ArrayList<>();
        for (int i = 0; i < cols.size() && i < vals.size(); i++) {
            if (!pat.matcher(cols.get(i)).find()) continue;
            try {
                double v = parseLocaleNumber(vals.get(i).trim().replace("\"", "")) / 100.0;
                res.add(Math.max(0, Math.min(v, 1)));
            } catch (Exception ignored) { }
        }
        if (res.isEmpty()) return;
        double[] a = new double[res.size()];
        for (int i = 0; i < a.length; i++) a[i] = res.get(i);
        threadLoads = a;
        // 线程数变化时重置滚动位置，避免越界
        int maxScroll = Math.max(0, a.length - threadVisibleRows());
        if (threadScroll > maxScroll) threadScroll = maxScroll;
        SwingUtilities.invokeLater(() -> getContentPane().repaint());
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
            int[] lay = detectProcLayout(buf, ret.getValue());
            int off = 0, limit = ret.getValue();
            while (off < limit) {
                int pid = buf.getInt(off + lay[0]);
                if (pid > 0 && pid < 65536) {
                    ProcSnap s = new ProcSnap();
                    s.cpuTime = buf.getLong(off + 40) + buf.getLong(off + 48);  // user + kernel
                    s.mem = buf.getLong(off + 144);                            // workingSetSize
                    s.threads = buf.getInt(off + 4);
                    s.handles = buf.getInt(off + lay[1]);
                    // ImageName 是 UNICODE_STRING：Length(56) / MaxLen(58) / Buffer(64，x64 对齐)
                    int nameLen = buf.getShort(off + 56) & 0xFFFF;
                    if (nameLen > 0 && nameLen < 1024) {
                        try {
                            Pointer np = buf.getPointer(off + 64);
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

        java.util.List<Proc> filtered = new java.util.ArrayList<>();
        for (java.util.Map.Entry<Integer, ProcSnap> en : snap.entrySet()) {
            ProcSnap s = en.getValue();
            if (s.name.isEmpty()) continue;
            String n = s.name.toLowerCase();
            // 过滤无实际占用意义的系统占位进程
            if (n.startsWith("system idle") || n.equals("system") || n.equals("registry")
                    || n.equals("memory compression")) continue;
            Proc pr = new Proc(s.name, en.getKey(), s.mem, 0);
            pr.threads = s.threads;
            pr.handles = s.handles;
            // CPU 占用：本次与上次的 CPU 时间差 / 采样间隔 / 核心数
            ProcSnap ps = havePrev ? prev.get(en.getKey()) : null;
            if (ps != null) {
                long delta = s.cpuTime - ps.cpuTime;   // 100ns 单位
                if (delta > 0) {
                    pr.cpu = (delta / 10000000.0) / dtSec * 100.0 / cores;
                }
            }
            filtered.add(pr);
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
        SwingUtilities.invokeLater(() -> getContentPane().repaint());
    }

    /** 进程详情弹窗：展示该进程的 CPU/内存/线程数/路径等信息 */
    private void showProcessDetail(Proc p) {
        if (p == null) return;
        JPanel box = new JPanel() {
            @Override public Dimension getPreferredSize() { return new Dimension(460, 236); }
        };
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setBorder(javax.swing.BorderFactory.createEmptyBorder(16, 18, 16, 18));

        JLabel title = new JLabel(p.name);
        title.setFont(new Font("Microsoft YaHei", Font.BOLD, 15));
        title.setAlignmentX(LEFT_ALIGNMENT);
        box.add(title);
        box.add(javax.swing.Box.createVerticalStrut(12));

        String[][] rows = {
                {t("进程 ID", "PID"), String.valueOf(p.pid)},
                {t("CPU 占用", "CPU"), fmt("%.1f %%", p.cpu)},
                {t("内存占用", "Memory"), fmtMemMB(p.mem) + "  (" + fmtSize(p.mem) + ")"},
                {t("线程数", "Threads"), String.valueOf(p.threads)},
                {t("句柄数", "Handles"), p.handles > 0 ? String.valueOf(p.handles) : "--"},
                {t("映像路径", "Path"), processPath(p.pid)},
                {t("状态", "Status"), p.cpu > 0.05 ? t("正在占用资源", "Active") : t("空闲", "Idle")}
        };
        for (String[] r : rows) {
            JPanel line = new JPanel(new BorderLayout(12, 0));
            line.setOpaque(false);
            line.setAlignmentX(LEFT_ALIGNMENT);
            line.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
            JLabel k = new JLabel(r[0]);
            k.setFont(new Font("Microsoft YaHei", Font.PLAIN, 12));
            k.setPreferredSize(new Dimension(92, 20));
            JLabel v = new JLabel(r[1]);
            v.setFont(new Font("Microsoft YaHei", Font.PLAIN, 12));
            line.add(k, BorderLayout.WEST);
            line.add(v, BorderLayout.CENTER);
            box.add(line);
            box.add(javax.swing.Box.createVerticalStrut(6));
        }
        box.add(javax.swing.Box.createVerticalStrut(6));
        JLabel tip = new JLabel(t("提示：滚轮可在进程列表中上下滚动查看更多程序", "Tip: use the mouse wheel to scroll the process list"));
        tip.setFont(new Font("Microsoft YaHei", Font.PLAIN, 10));
        tip.setForeground(new Color(130, 130, 130));
        tip.setAlignmentX(LEFT_ALIGNMENT);
        box.add(tip);

        JOptionPane.showMessageDialog(this, box,
                t("进程详情 - ", "Process Details - ") + p.name, JOptionPane.PLAIN_MESSAGE);
    }

    /** 查询进程可执行文件路径 */
    private String processPath(int pid) {
        String out = execOutput(new String[]{
                "powershell", "-NoProfile", "-NonInteractive", "-Command",
                "(Get-Process -Id " + pid + " -ErrorAction SilentlyContinue).Path"
        }, 5000);
        if (out != null) {
            for (String line : out.split("\\n")) {
                if (line.trim().isEmpty() || line.contains("Exception")) continue;
                return line.trim();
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
        if (regCpu == null || regCpu.trim().isEmpty()) regCpu = System.getenv("PROCESSOR_IDENTIFIER");
        if (regCpu != null && !regCpu.trim().isEmpty()) cpu = regCpu.trim();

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
        // 物理核心数：多键名候选（Intel 用 NumberOfCores，AMD 部分驱动用 ~ProcessorCount 等）
        int physical = 0;
        boolean coreRead = false;
        for (String k : new String[]{"NumberOfCores", "~ProcessorCount", "ProcessorCount"}) {
            int v = regQueryDword(cpuKey, k);
            if (v > 0 && v <= threads) { physical = v; coreRead = true; break; }
        }
        // 注册表没给出可信值时，只显示线程数（宁可少显示，也不要显示错的）
        if (!coreRead) physical = threads;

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

    /** 按当前语言生成硬件显示文本（原始值已存，切换语言时无需重新检测） */
    private void applyHardwareLang() {
        if (!hwReady) {
            cpuName = gpuName = memName = t("检测中…", "Detecting…");
            cpuSpec = gpuSpec = memSpec = "";
            return;
        }
        cpuName = cpuModel;
        cpuSpec = t(cpuCores + " 核 / " + cpuThreads + " 线程",
                cpuCores + " cores / " + cpuThreads + " threads");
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
                BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
                java.util.List<String> cols = null;
                java.util.List<Integer> freqCols = new java.util.ArrayList<>();
                java.util.List<Integer> perfCols = new java.util.ArrayList<>();
                String line;
                while ((line = r.readLine()) != null) {
                    if (cols == null) {
                        if (line.contains("Processor Frequency")) {
                            cols = splitCsvLine(line);
                            // 按列名精确归类：哪些列是频率、哪些列是性能百分比
                            // （不能用「起始列 + 一路扫到底」，否则两个计数器的列会混在一起）
                            for (int i = 0; i < cols.size(); i++) {
                                String c = cols.get(i);
                                if (c.contains("% Processor Performance")) {
                                    perfCols.add(i);
                                } else if (c.contains("Processor Frequency")) {
                                    freqCols.add(i);
                                }
                            }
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

                    // 基准频率：计数器给的固定频率（Windows 的 Processor Frequency 即标称频率）
                    // 优先用计数器，型号名里的 @ x.xxGHz 作为兜底
                    double baseMhz = freqN > 0 ? freqSum / freqN : 0;
                    if (baseMhz <= 0 && cpuMaxFreqGHz > 0) baseMhz = cpuMaxFreqGHz * 1000.0;

                    double live = 0;
                    if (baseMhz > 0 && perfN > 0) {
                        // 任务管理器算法：实际频率 = 基准 × Performance%
                        // （Performance% 反映睿频状态，空闲时约 100%，满载睿频时可 >100%）
                        double ratio = perfSum / perfN / 100.0;
                        live = baseMhz * ratio;
                    } else if (freqN > 0) {
                        live = freqSum / freqN;
                    }
                    if (live > 0) {
                        cpuFreqGHz = live;
                        // 基准频率同步更新，供「基准速度」显示
                        if (freqN > 0) cpuMaxFreqGHz = freqSum / freqN / 1000.0;
                        SwingUtilities.invokeLater(() -> getContentPane().repaint());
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
    private static String execOutput(String[] cmd, int timeoutMs) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            String out;
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), "UTF-8"))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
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
    private void queryGpuLoad() {
        // 负载取数与厂商无关：typeperf \GPU Engine(*) 是 Windows 通用计数器，
        // AMD / Intel / NVIDIA 都适用。nvidia-smi 仅在识别到 NVIDIA 显卡时优先使用
        // （它能额外给出精确的显存用量），避免 AMD 机器上误取到 NVIDIA 设备数据。
        GpuResult r = null;
        String model = gpuModel == null ? "" : gpuModel.toLowerCase();
        boolean isNvidia = model.contains("nvidia") || model.contains("geforce")
                || model.contains("quadro") || model.contains("tesla");
        if (isNvidia) r = queryNvidia();
        if (r == null) r = queryTypeperf();
        final GpuResult res = r;
        SwingUtilities.invokeLater(() -> {
            // 无可用 GPU 计数器时 res 可能为 null，必须判空，否则每 2 秒抛一次 NPE
            if (res == null) { repaint(); return; }
            if (res.load >= 0) {
                gpuVal = res.load;
                animGpu.target = res.load;
                push(gpuHistory, gpuVal);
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

    private GpuResult queryNvidia() {
        String out = execOutput(new String[]{
                "nvidia-smi",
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
        if (!isWindows()) return null;
        // 安全执行：合并 stderr、限时、显式关闭流
        String out = execOutput(new String[]{
                "typeperf", "\\GPU Engine(*)\\Utilization Percentage", "-sc", "1"
        }, 6000);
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
            java.util.List<String> vals = splitCsvLine(data);            java.util.regex.Pattern pLuid = java.util.regex.Pattern.compile(
                    "luid_(0x[0-9A-Fa-f]+_0x[0-9A-Fa-f]+)");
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
            if (byType.isEmpty()) return null;
            double best = -1;
            for (String luid : luids) {
                String prefix = luid + "|";
                double gpuMax = 0;
                for (java.util.Map.Entry<String, Double> e : byType.entrySet()) {
                    if (e.getKey().startsWith(prefix) && e.getValue() > gpuMax) gpuMax = e.getValue();
                }
                if (gpuMax > best) best = gpuMax;
            }
            if (best < 0) return null;
            GpuResult g = new GpuResult();
            g.name = gpuNameText;
            g.load = Math.min(best / 100.0, 1.0);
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

    private double cpuLoad() {
        try {
            if (mCpuLoad == null) return -1;
            double v = ((Number) mCpuLoad.invoke(osBean)).doubleValue();
            return Double.isNaN(v) || v < 0 ? -1 : Math.min(v, 1.0);
        } catch (Exception e) { return -1; }
    }

    private long totalMemory() {
        try { return mTotalMem == null ? 0 : (Long) mTotalMem.invoke(osBean); }
        catch (Exception e) { return 0; }
    }

    private long freeMemory() {
        try { return mFreeMem == null ? 0 : (Long) mFreeMem.invoke(osBean); }
        catch (Exception e) { return 0; }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private long[] readNetCounters() {
        return isWindows() ? windowsNet() : linuxNet();
    }

    private long[] windowsNet() {
        String out = execOutput(new String[]{"netstat", "-e"}, 5000);
        if (out == null) return null;
        for (String line : out.split("\\n")) {
            String[] a = line.trim().split("\\s+");
            if (a.length >= 3 && a[1].matches("\\d+") && a[2].matches("\\d+")) {
                try {
                    return new long[]{Long.parseLong(a[1]), Long.parseLong(a[2])};
                } catch (NumberFormatException ignored) { }
            }
        }
        return null;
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
        java.util.List<String> lines = regQuery("query", key, "/v", valueName);
        return regValue(lines, valueName);
    }

    /** 查询注册表键下的全部数值型值：名称 -> 整数（DWORD/QWORD） */
    private static java.util.Map<String, Integer> regQueryAllValues(String key) {
        java.util.Map<String, Integer> map = new java.util.HashMap<>();
        java.util.List<String> lines = regQuery("query", key);
        if (lines == null) return map;
        for (String line : lines) {
            // 形如：    ~MHz    REG_DWORD    0x9c4
            int i = line.indexOf("REG_DWORD");
            if (i < 0) i = line.indexOf("REG_QWORD");
            if (i < 0) continue;
            String name = line.substring(0, i).trim();
            String rest = line.substring(i).trim();
            String[] parts = rest.split("\\s+", 3);
            if (parts.length < 3) continue;
            try {
                String v = parts[2].trim();
                int val = v.startsWith("0x") || v.startsWith("0X")
                        ? (int) Long.parseLong(v.substring(2), 16)
                        : Integer.parseInt(v);
                map.put(name, val);
            } catch (Exception ignored) { }
        }
        return map;
    }

    /** 用 JNA 直接读注册表 DWORD 值（不依赖外部 reg.exe） */
    private static Integer regDwordViaJna(String subKey, String valueName) {
        try {
            com.sun.jna.ptr.IntByReference hk = new com.sun.jna.ptr.IntByReference();
            if (AdvapiApi.INSTANCE.RegOpenKeyExW(HKEY_LOCAL_MACHINE, subKey, 0, KEY_READ, hk) != 0) return null;
            Pointer h = new Pointer(hk.getValue());
            try {
                com.sun.jna.ptr.IntByReference type = new com.sun.jna.ptr.IntByReference();
                com.sun.jna.ptr.IntByReference size = new com.sun.jna.ptr.IntByReference();
                AdvapiApi.INSTANCE.RegQueryValueExW(h, valueName, null, type, null, size);
                int cb = size.getValue();
                if (cb <= 0) return null;
                com.sun.jna.Memory buf = new com.sun.jna.Memory(cb + 8);
                buf.clear();
                size.setValue(cb + 8);
                if (AdvapiApi.INSTANCE.RegQueryValueExW(h, valueName, null, type, buf, size) != 0) return null;
                if (type.getValue() != 4) return null;   // REG_DWORD
                return buf.getInt(0);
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
        try {
            com.sun.jna.ptr.IntByReference hk = new com.sun.jna.ptr.IntByReference();
            if (AdvapiApi.INSTANCE.RegOpenKeyExW(HKEY_LOCAL_MACHINE, subKey, 0, KEY_READ, hk) != 0) return null;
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
     * JNA 枚举注册表子键名（不含完整路径）。
     * 替代 reg.exe 的「query 键」批量列举，避免每次几百毫秒的进程启动开销。
     */
    private static java.util.List<String> regEnumSubKeys(String subKey) {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            com.sun.jna.ptr.IntByReference hk = new com.sun.jna.ptr.IntByReference();
            if (AdvapiApi.INSTANCE.RegOpenKeyExW(HKEY_LOCAL_MACHINE, subKey, 0, KEY_READ, hk) != 0) return out;
            Pointer h = new Pointer(hk.getValue());
            try {
                int idx = 0;
                while (idx < 512) {          // 防御性上限，防止异常键导致死循环
                    char[] buf = new char[256];
                    com.sun.jna.ptr.IntByReference nameLen = new com.sun.jna.ptr.IntByReference(buf.length);
                    com.sun.jna.ptr.IntByReference cls = new com.sun.jna.ptr.IntByReference();
                    com.sun.jna.ptr.IntByReference opts = new com.sun.jna.ptr.IntByReference();
                    int rc = AdvapiApi.INSTANCE.RegEnumKeyExW(h, idx, buf, nameLen,
                            null, cls, null, null, opts);
                    if (rc != 0) break;       // ERROR_NO_MORE_ITEMS
                    out.add(new String(buf, 0, Math.max(0, nameLen.getValue())));
                    idx++;
                }
            } finally {
                AdvapiApi.INSTANCE.RegCloseKey(h);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** JNA 直读注册表 QWORD 值（REG_QWORD = 11） */
    private static Long regQwordViaJna(String subKey, String valueName) {
        try {
            com.sun.jna.ptr.IntByReference hk = new com.sun.jna.ptr.IntByReference();
            if (AdvapiApi.INSTANCE.RegOpenKeyExW(HKEY_LOCAL_MACHINE, subKey, 0, KEY_READ, hk) != 0) return null;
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

    private static java.util.List<String> gpuFromRegistry() {
        java.util.List<String> out = new java.util.ArrayList<>();
        String base = "HKLM\\SYSTEM\\CurrentControlSet\\Control\\Class\\{4d36e968-e325-11ce-bfc1-08002be10318}";
        // JNA 直接枚举子键（原本要 spawn reg.exe 一次，耗时数百毫秒）
        for (String sub : regEnumSubKeys(base)) {
            if (!sub.matches("00\\d\\d")) continue;
            String key = base + "\\" + sub;
            String name = regQueryValue(key, "DriverDesc");
            if (name == null || name.trim().isEmpty()) continue;
            long vram = gpuVramFromRegistry(key);
            out.add("GPU|" + name.trim() + "|" + vram);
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
        // 2) MemorySize：字节
        vram = regQueryQword(key, "HardwareInformation.MemorySize");
        if (vram > 0) return vram;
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
        // JNA 直接枚举子键（原本要 spawn reg.exe）
        java.util.List<String> subKeys = new java.util.ArrayList<>();
        for (String sub : regEnumSubKeys(base)) {
            if (sub.matches("\\d+")) subKeys.add(base + "\\" + sub);
        }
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
        String script = "Get-CimInstance Win32_VideoController|ForEach-Object{"
                + "Write-Output ('GPU|'+$_.Name+'|'+$_.AdapterRAM)}";
        java.util.List<String> lines = psLines(script);
        if (lines == null) return out;
        for (String line : lines) if (line.startsWith("GPU|")) out.add(line);
        return out;
    }

    private static String[] memoryFromPowerShell() {
        String script = "$m=Get-CimInstance Win32_PhysicalMemory|Where-Object{$_.PartNumber -and "
                + "$_.PartNumber.Trim() -ne ''}|Select-Object -First 1;"
                + "Write-Output ('MEM|'+$m.Manufacturer+'|'+$m.PartNumber+'|'+$m.Speed+'|'"
                + "+$m.ConfiguredClockSpeed+'|'+$m.SMBIOSMemoryType)";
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

    private boolean isLightMode() {
        if ("dark".equals(themeMode)) return false;
        if ("light".equals(themeMode)) return true;
        return windowsLightTheme();
    }

    private Theme resolveTheme() {
        boolean light = isLightMode();
        return new Theme(light, buildPalette(paletteId, light));
    }

    /** 由方案 ID + 明暗模式生成配色；自定义主色走 HSL 派生 */
    private Palette buildPalette(String id, boolean light) {
        if ("custom".equals(id)) return accentPalette(new Color(customAccent), light);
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
        // mono 黑白灰（默认）
        return light
            ? new Palette(new Color(255,255,255), new Color(252,252,252), new Color(200,200,200), new Color(0,0,0,20),
                new Color(16,16,16), new Color(72,72,72), new Color(124,124,124),
                new Color(110,110,110), new Color(110,110,110), new Color(110,110,110), new Color(60,60,60), new Color(32,32,32), new Color(16,16,16))
            : new Palette(new Color(0,0,0), new Color(14,14,14), new Color(58,58,58), new Color(255,255,255,14),
                new Color(255,255,255), new Color(190,190,190), new Color(130,130,130),
                // mono 配色下三个指标色统一为中性灰：卡片本身不靠颜色区分，
                // 只在选中时用 brighten() 提亮，避免 CPU 卡片显得「常亮」
                new Color(190,190,190), new Color(190,190,190), new Color(190,190,190), new Color(220,220,220), new Color(255,255,255), new Color(255,255,255));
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
        // 自绘主题设置面板：明暗模式 + 配色方案网格 + 自定义主色
        JPanel panel = new JPanel() {
            @Override public Dimension getPreferredSize() { return new Dimension(560, 330); }
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setColor(new Color(250, 250, 250)); g.fillRect(0, 0, getWidth(), getHeight());
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                super.paintComponent(g);
                g.dispose();
            }
        };
        panel.setLayout(null);
        Font lab = new Font("Microsoft YaHei", Font.BOLD, 12);
        Font reg = new Font("Microsoft YaHei", Font.PLAIN, 12);

        JLabel modeLab = new JLabel(t("明暗模式", "Mode"));
        modeLab.setFont(lab); modeLab.setBounds(20, 14, 120, 24); panel.add(modeLab);
        String[] modes = {t("跟随系统", "System"), t("深色", "Dark"), t("浅色", "Light")};
        JComboBox<String> modeBox = new JComboBox<>(modes);
        modeBox.setFont(reg);
        modeBox.setSelectedIndex("auto".equals(themeMode) ? 0 : "dark".equals(themeMode) ? 1 : 2);
        modeBox.setBounds(150, 14, 180, 26); panel.add(modeBox);

        JLabel palLab = new JLabel(t("配色方案", "Palette"));
        palLab.setFont(lab); palLab.setBounds(20, 52, 120, 24); panel.add(palLab);
        JComboBox<String> palBox = new JComboBox<>(langZh ? PALETTE_ZH : PALETTE_EN);
        palBox.setFont(reg);
        int cur = 0;
        for (int i = 0; i < PALETTE_IDS.length; i++) if (PALETTE_IDS[i].equals(paletteId)) cur = i;
        palBox.setSelectedIndex(cur);
        palBox.setBounds(150, 52, 180, 26); panel.add(palBox);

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
                int w = getWidth() / cs.length;
                for (int i = 0; i < cs.length; i++) {
                    g.setColor(cs[i]); g.fillRect(i * w, 0, w, getHeight());
                    g.setColor(new Color(0, 0, 0, 60)); g.drawRect(i * w, 0, w - 1, getHeight() - 1);
                }
                g.dispose();
            }
        };
        preview.setBounds(350, 14, 190, 54); panel.add(preview);
        java.util.function.IntConsumer refresh = v -> preview.repaint();
        modeBox.addActionListener(e -> refresh.accept(0));
        palBox.addActionListener(e -> refresh.accept(0));

        // 自定义主色取色器
        JLabel cusLab = new JLabel(t("自定义主色（选「自定义主色」方案后生效）", "Custom accent (used with Custom palette)"));
        cusLab.setFont(reg); cusLab.setBounds(20, 92, 520, 24); panel.add(cusLab);
        JButton colorBtn = new JButton(t("选择颜色...", "Pick color..."));
        colorBtn.setFont(reg); colorBtn.setBounds(20, 122, 130, 28); panel.add(colorBtn);
        final int[] picked = {customAccent};
        JPanel swatch = new JPanel() {
            @Override public Dimension getPreferredSize() { return new Dimension(48, 28); }
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setColor(new Color(picked[0])); g.fillRect(0, 0, getWidth(), getHeight());
                g.setColor(Color.GRAY); g.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
                g.dispose();
            }
        };
        swatch.setBounds(160, 122, 48, 28); panel.add(swatch);
        colorBtn.addActionListener(e -> {
            Color c = JColorChooser.showDialog(this, t("选择主色", "Choose accent"), new Color(picked[0]));
            if (c != null) { picked[0] = c.getRGB(); swatch.repaint(); palBox.setSelectedIndex(6); preview.repaint(); }
        });

        // 说明
        JTextArea tip = new JTextArea(t(
                "提示：选一套预设快速换肤；或选「自定义主色」后点「选择颜色」，程序会自动派生整套配色。所有选择都会被记住。",
                "Tip: pick a preset for a quick reskin, or choose Custom palette then Pick color - the whole scheme is derived automatically. Your choice is remembered."));
        tip.setFont(new Font("Microsoft YaHei", Font.PLAIN, 11));
        tip.setLineWrap(true); tip.setWrapStyleWord(true); tip.setEditable(false); tip.setOpaque(false);
        tip.setBounds(20, 166, 520, 60); panel.add(tip);

        int r = JOptionPane.showConfirmDialog(this, panel, t("主题设计", "Theme Designer"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (r != JOptionPane.OK_OPTION) return;
        themeMode = modeBox.getSelectedIndex() == 0 ? "auto" : modeBox.getSelectedIndex() == 1 ? "dark" : "light";
        paletteId = PALETTE_IDS[palBox.getSelectedIndex()];
        customAccent = picked[0];
        saveThemeMode();
        savePalette();
        applyTheme();
    }

    private void applyTheme() {
        theme = resolveTheme();
        applyTitleBarTheme();
        rebuildBackground();
        getContentPane().repaint();
    }

    /** Windows DWM 接口：让系统标题栏跟随应用的深色/浅色主题 */
    private interface DwmApi extends Library {
        int DwmSetWindowAttribute(Pointer hwnd, int attr, int[] value, int size);
    }

    /** Win32 user32：重绘非客户区（标题栏），让深色设置立即生效 */
    private interface User32Api extends Library {
        User32Api INSTANCE = Native.load("user32", User32Api.class);
        boolean RedrawWindow(Pointer hwnd, Pointer updateRect, Pointer updateRgn, int flags);
    }

    /** Win32 kernel32：查询进程句柄数 */

    /** ntdll：NtQuerySystemInformation 一次拿到全部进程的线程数与句柄数 */
    private interface NtApi extends Library {
        NtApi INSTANCE = Native.load("ntdll", NtApi.class);
        int NtQuerySystemInformation(int cls, Pointer buf, int len, com.sun.jna.ptr.IntByReference retLen);
    }

    /** advapi32：直接读注册表取 CPU 主频（不依赖外部 reg.exe） */
    private interface AdvapiApi extends Library {
        AdvapiApi INSTANCE = Native.load("advapi32", AdvapiApi.class);
        int RegOpenKeyExW(Pointer hKey, String subKey, int opts, int samDesired,
                com.sun.jna.ptr.IntByReference phkResult);
        int RegQueryValueExW(Pointer hKey, String valueName, com.sun.jna.ptr.IntByReference reserved,
                com.sun.jna.ptr.IntByReference type, Pointer data, com.sun.jna.ptr.IntByReference cbData);
        int RegCloseKey(Pointer hKey);
        int RegEnumKeyExW(Pointer hKey, int index, char[] name, com.sun.jna.ptr.IntByReference nameLen,
                com.sun.jna.ptr.IntByReference reserved, com.sun.jna.ptr.IntByReference cls,
                char[] className, com.sun.jna.ptr.IntByReference classLen, com.sun.jna.ptr.IntByReference options);
    }

    private static final Pointer HKEY_LOCAL_MACHINE = Pointer.createConstant(0x80000002L);
    private static final int KEY_READ = 0x20019;

    private static final int PROCESS_QUERY_LIMITED_INFORMATION = 0x1000;
    private static final int SYSTEM_PROCESS_INFORMATION = 5;


    /**
     * 探测结构体字段偏移：返回 {pidOffset, handleOffset}。
     * ANSI 布局 pid 在 80、句柄在 96；UNICODE 布局 pid 在 72、句柄在 88。
     * 用第一项（Idle，pid=0、句柄=0）之后的第二项做判断依据。
     */
    /**
     * 探测结构体字段偏移：返回 {pidOffset, handleOffset}。
     *
     * SYSTEM_PROCESSOR_INFORMATION 在 64 位 Windows 上固定为 UNICODE_STRING 布局：
     *   ImageName.Length@56、ImageName.Buffer@64(指针,x64 按 8 字节对齐)、
     *   UniqueProcessId@80、HandleCount@96
     * 曾保留过一个 ANSI 布局分支({72,88})，但那两处偏移实际是
     * BasePriority / InheritedFromUniqueProcessId，数值恰好能通过
     * 「像合法 pid」的校验，一旦首选探测失败就会误判、导致 pid 与句柄全部读错。
     * 由于进程名本身按 UTF-16LE 解码（只可能是 UNICODE 布局），该分支已移除。
     */
    private int[] detectProcLayout(com.sun.jna.Memory buf, int limit) {
        return new int[]{80, 96};
    }

    private static final int DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1 = 19;
    private static final int DWMWA_USE_IMMERSIVE_DARK_MODE = 20;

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

    private void applyTitleBarTheme() {
        if (!isWindows()) return;
        try {
            DwmApi dwm = Native.load("dwmapi", DwmApi.class);
            Pointer hwnd = Native.getComponentPointer(this);
            if (hwnd == null) return;
            int dark = theme.light ? 0 : 1;
            // Win10 2004+ 用 20，更早版本用 19，两个都设以兼容各版本
            dwm.DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, new int[]{dark}, 4);
            dwm.DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1, new int[]{dark}, 4);
            try {
                // 触发一次非客户区重绘，让标题栏立刻以目标颜色绘制
                User32Api.INSTANCE.RedrawWindow(hwnd, null, null,
                        0x0001 /*RDW_INVALIDATE*/ | 0x0080 /*RDW_FRAME*/);
            } catch (Throwable ignored) { }
        } catch (Throwable ignored) {
            // 非 Windows / 老系统 / JNA 加载失败时静默降级，标题栏保持系统默认
        }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------
    private static void push(double[] arr, double v) {
        System.arraycopy(arr, 1, arr, 0, arr.length - 1);
        arr[arr.length - 1] = v;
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

    private static String fmtPct(double v) {
        return fmt("%.1f%%", v * 100);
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
        JPopupMenu menu = new JPopupMenu();
        menu.setBorder(BorderFactory.createLineBorder(theme.BORDER, 1));
        menu.setBackground(theme.PANEL);

        JMenuItem miRefresh = menuItem(t("立即刷新", "Refresh now"), theme);
        miRefresh.addActionListener(ev -> {
            new Thread(this::update).start();
            new Thread(this::queryProcesses).start();
            new Thread(this::queryGpuLoad).start();
            new Thread(this::queryThreadLoads).start();
        });

        JMenuItem miBg = menuItem(t("背景设置...", "Background..."), theme);
        miBg.addActionListener(ev -> chooseBackground());

        JMenuItem miTheme = menuItem(t("主题设置...", "Theme..."), theme);
        miTheme.addActionListener(ev -> chooseTheme());

        JMenuItem miLang = menuItem(t("中 / EN", "EN / 中"), theme);
        miLang.addActionListener(ev -> toggleLang());

        menu.add(miRefresh);
        menu.add(menuSeparator(theme));
        menu.add(miBg);
        menu.add(miTheme);
        menu.add(miLang);
        menu.add(menuSeparator(theme));

        JMenuItem miExit = menuItem(t("退出程序", "Exit"), theme);
        miExit.setForeground(theme.DANGER);
        miExit.addActionListener(ev -> exitApp());

        menu.add(miExit);

        // 弹出定位：以事件来源组件为基准（组件内坐标），再按屏幕边界收边
        java.awt.Component comp = e.getComponent();
        if (comp == null) comp = getContentPane();
        Point p = comp.getLocationOnScreen();
        int px = p.x + e.getX();
        int py = p.y + e.getY();

        // 先用不可见方式测量菜单尺寸
        menu.setSize(menu.getPreferredSize());
        Dimension md = menu.getPreferredSize();
        java.awt.Dimension screen = java.awt.Toolkit.getDefaultToolkit().getScreenSize();
        java.awt.Insets ins = java.awt.Toolkit.getDefaultToolkit()
                .getScreenInsets(java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
                        .getDefaultScreenDevice().getDefaultConfiguration());

        int left = ins.left, top = ins.top;
        int right = screen.width - ins.right, bottom = screen.height - ins.bottom;

        // 默认向右下展开；空间不足则翻转
        int x = px, y = py;
        if (px + md.width > right) x = Math.max(left, px - md.width);
        if (py + md.height > bottom) y = Math.max(top, py - md.height);

        // 换算回组件内坐标
        menu.show(comp, x - p.x, y - p.y);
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

    /** 跟随主题的分隔线 */
    private JSeparator menuSeparator(Theme th) {
        JSeparator sep = new JSeparator();
        sep.setBackground(th.BORDER);
        sep.setBorder(BorderFactory.createEmptyBorder(3, 10, 3, 10));
        return sep;
    }

    /** 构造一个跟随主题、且带 Windows 风格悬停高亮的菜单项 */
    private JMenuItem menuItem(String text, Theme th) {
        JMenuItem mi = new JMenuItem(text);
        mi.setFont(new Font("Microsoft YaHei", Font.PLAIN, 12));
        mi.setBackground(th.PANEL);
        mi.setForeground(th.TEXT);
        mi.setBorder(BorderFactory.createEmptyBorder(6, 16, 6, 16));
        mi.setOpaque(true);
        mi.setHorizontalAlignment(SwingConstants.LEFT);
        // 悬停/选中时高亮，接近 Windows 原生菜单观感
        mi.getModel().addChangeListener(e -> {
            boolean sel = mi.getModel().isArmed() || mi.getModel().isSelected();
            mi.setBackground(sel ? th.ACCENT : th.PANEL);
            mi.setForeground(sel ? (th.light ? Color.WHITE : Color.WHITE) : th.TEXT);
        });
        return mi;
    }

    /** 退出程序：先停掉后台常驻进程，再退出 JVM */
    private void exitApp() {
        try {
            if (freqProcess != null) { try { freqProcess.destroy(); } catch (Exception ignored) { } }
        } catch (Exception ignored) { }
        System.exit(0);
    }

    private Color levelColor(double v) {
        if (v < 0.60) return theme.MEM;
        if (v < 0.85) return theme.WARN;
        return theme.DANGER;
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
    // 自绘画布：固定逻辑坐标 960x540，渲染时整体等比缩放
    // ==================================================================
    class DashPanel extends JPanel {
        @Override public Dimension getPreferredSize() { return new Dimension(LW, LH); }

        DashPanel() {
            setOpaque(false);
            MouseAdapter ma = new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    // 右键：弹出上下文菜单
                    if (SwingUtilities.isRightMouseButton(e) || e.getButton() == MouseEvent.BUTTON3) {
                        showContextMenu(e);
                        return;
                    }
                    syncLayout();
                    double x = (e.getX() - viewOx) / viewScale;
                    double y = (e.getY() - viewOy) / viewScale;
                    if (btnBgRect().contains(x, y)) chooseBackground();
                    else if (btnThemeRect().contains(x, y)) chooseTheme();
                    else if (btnLangRect().contains(x, y)) toggleLang();
                    else {
                        for (int i = 0; i < 3; i++) {
                            if (cardRect(i).contains(x, y)) {
                                if (chartIndex != i) {
                                    chartIndex = i;
                                    getContentPane().repaint();
                                }
                                break;
                            }
                        }
                        // 进程列表：点击选中某一行
                        Rectangle pr = procRect();
                        if (x >= pr.x && x <= pr.x + pr.width && y >= pr.y + 42 && y <= pr.y + pr.height) {
                            int listY = pr.y + 42;
                            int rowH = PROC_ROW_H;
                            int row = (int) ((y - (listY + 14) + 9) / rowH);
                            int idx = procScroll + row;
                            if (row >= 0 && idx >= 0 && idx < procs.size()) {
                                if (e.getClickCount() == 2) {
                                    showProcessDetail(procs.get(idx));
                                } else {
                                    procSelected = (procSelected == idx) ? -1 : idx;
                                }
                                getContentPane().repaint();
                            }
                        }
                    }
                }
                @Override public void mouseMoved(MouseEvent e) {
                    syncLayout();
                    double x = (e.getX() - viewOx) / viewScale;
                    double y = (e.getY() - viewOy) / viewScale;
                    boolean on = btnBgRect().contains(x, y) || btnThemeRect().contains(x, y)
                            || btnLangRect().contains(x, y);
                    // 悬停卡片：高亮并播放过渡动画
                    int hover = -1;
                    for (int i = 0; i < 3; i++) {
                        if (cardRect(i).contains(x, y)) { hover = i; on = true; break; }
                    }
                    if (hover != hoverCard) {
                        hoverCard = hover;
                        for (int i = 0; i < 3; i++) {
                            animHover[i].target = (i == hover) ? 1.0 : 0.0;
                        }
                        ensureAnimating();
                    }
                    // 进程列表悬停 → 手型光标（提示可点击查看详情）
                    Rectangle pr = procRect();
                    if (!on && x >= pr.x && x <= pr.x + pr.width
                            && y >= pr.y + 42 && y <= pr.y + pr.height) on = true;
                    setCursor(on ? new Cursor(Cursor.HAND_CURSOR) : Cursor.getDefaultCursor());
                }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);

            // 进程列表滚轮滚动（仅当鼠标位于进程面板内）
            addMouseWheelListener(e -> {
                syncLayout();
                double x = (e.getX() - viewOx) / viewScale;
                double y = (e.getY() - viewOy) / viewScale;
                int step = e.getWheelRotation() > 0 ? 3 : -3;
                // 进程面板：滚轮浏览进程列表
                Rectangle pr = procRect();
                if (x >= pr.x && x <= pr.x + pr.width && y >= pr.y && y <= pr.y + pr.height) {
                    int maxScroll = Math.max(0, procs.size() - procVisibleRows());
                    if (maxScroll <= 0) return;
                    int next = Math.min(Math.max(0, procScroll + step), maxScroll);
                    if (next != procScroll) {
                        procScroll = next;
                        getContentPane().repaint();
                    }
                    return;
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
            // 用户要求：文字不加平滑边缘，用硬边缘渲染
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);

            int w = getWidth(), h = getHeight();
            if (bgBase != null) g.drawImage(bgBase, 0, 0, w, h, this);
            else {
                g.setPaint(new GradientPaint(0, 0, theme.BG_TOP, 0, h, theme.BG_BOTTOM));
                g.fillRect(0, 0, w, h);
            }

            // 响应式布局：按实际像素计算各面板几何，铺满整个画布，不留黑边
            computeLayout(w, h);
            // 命中检测用：视图变换为单位变换
            viewScale = 1.0;
            viewOx = 0;
            viewOy = 0;

            drawDashboard(g);
            g.dispose();
        }

        private void drawDashboard(Graphics2D g) {
            drawHeader(g);
            drawSidebar(g);
            drawMetrics(g);
            drawChart(g);
            drawThreads(g);
            drawProcesses(g);
            drawFooter(g);
        }

        private void drawHeader(Graphics2D g) {
            Layout L = layout;
            g.setColor(theme.SIDEBAR);
            g.fillRect(0, 0, L.w, L.headerH);
            g.setColor(theme.BORDER);
            g.setStroke(new BasicStroke(1f));
            g.drawLine(0, L.headerH, L.w, L.headerH);

            // 品牌标记：圆角胶囊竖条
            g.setColor(theme.ACCENT);
            g.fill(rr(14, 12, 4, 20, 2));
            txt(g, "POLARSTAR", 26, 28, mono(Font.BOLD, 17), theme.TEXT);

            String host = System.getenv("COMPUTERNAME");
            if (host == null || host.isEmpty()) host = "HOST";
            String meta = host + " / " + System.getProperty("os.name", "Windows")
                    .replace("Windows ", "Win ") + " " + System.getProperty("os.arch", "")
                    + " / " + t("uptime", "uptime") + " " + uptime();
            txt(g, meta, 140, 27, mono(Font.PLAIN, 11), theme.SUBTEXT);

            Font clockFont = mono(Font.PLAIN, 12);
            g.setFont(clockFont);
            int cw = g.getFontMetrics().stringWidth(clockText);
            txt(g, clockText, L.btnBgX - 12 - cw, 27, clockFont, theme.SUBTEXT);
            drawButton(g, btnBgRect(), t("背景", "background"));
            drawButton(g, btnThemeRect(), t("主题:", "theme: ") + themeMode);
            drawButton(g, btnLangRect(), langZh ? "中 / EN" : "EN / 中");
        }

        private void drawSidebar(Graphics2D g) {
            Layout L = layout;
            int x = L.sidebarX, y = L.sidebarY, w = L.sidebarW, h = L.sidebarH;
            panel(g, x, y, w, h);

            // 内容按可用高度裁剪，避免磁盘过多时溢出面板
            java.awt.Shape oldClip = g.getClip();
            g.clip(new java.awt.Rectangle(x + 1, y + 1, w - 2, h - 2));

            int cx = x + 14;
            int cy = y + 22;
            section(g, t("硬件", "HARDWARE"), cx, cy);
            cy += 18;

            cy = block(g, t("处理器", "PROCESSOR"), cpuName, cpuSpec, cx, cy, w - 28);
            // CPU 速度（实时主频），数据源与任务管理器一致：
            // \Processor Information(*)\Processor Frequency 性能计数器（随负载波动、支持睿频）
            // 与任务管理器一样，「速度」为实时值、「基准速度」为标称值，分两行显示
            if (cpuFreqGHz > 0) {
                txt(g, t("速度", "Speed") + "  " + fmt("%.2f GHz", cpuFreqGHz / 1000.0),
                        cx, cy - 2, mono(Font.PLAIN, 10), theme.TEXT);
                cy += 14;
            }
            if (cpuMaxFreqGHz > 0) {
                txt(g, t("基准速度", "Base speed") + "  " + fmt("%.2f GHz", cpuMaxFreqGHz),
                        cx, cy - 2, mono(Font.PLAIN, 10), theme.SUBTEXT);
                cy += 14;
            }
            // 任务管理器 CPU 详细信息同样列出进程/线程/句柄，这里保持一致
            if (sysProcCount > 0) {
                txt(g, t("进程", "procs") + " " + sysProcCount
                                + "   " + t("线程", "threads") + " " + sysThreadCount
                                + "   " + t("句柄", "handles") + " " + sysHandleCount,
                        cx, cy - 2, mono(Font.PLAIN, 9), theme.HINT);
                cy += 14;
            }
            cy = sep(g, cx, cy, w - 28);
            cy = block(g, t("显卡", "GRAPHICS"), gpuName, gpuSpec, cx, cy, w - 28);
            cy = sep(g, cx, cy, w - 28);
            cy = block(g, t("内存", "MEMORY"), memName, memSpec, cx, cy, w - 28);
            cy = sep(g, cx, cy, w - 28);

            section(g, t("磁盘", "DISKS"), cx, cy); cy += 16;
            for (String row : diskRows) {
                String[] a = row.split("\\|", 3);
                if (a.length < 3) continue;
                txt(g, a[0], cx, cy, mono(Font.BOLD, 11), theme.TEXT);
                int pct = 0;
                try { pct = Integer.parseInt(a[1]); } catch (Exception ignored) { }
                // 进度条用动画值平滑过渡
                AnimValue av = animDisks.get(a[0]);
                int barPct = av != null && av.shown >= 0
                        ? (int) Math.round(Math.max(0, Math.min(1, av.shown)) * 100)
                        : pct;
                miniBar(g, cx + 30, cy - 8, 74, barPct, theme.CPU);
                txt(g, a[2], cx + 112, cy, mono(Font.PLAIN, 9), theme.SUBTEXT);
                cy += 18;
            }

            cy = sep(g, cx, cy, w - 28);
            section(g, t("网络", "NETWORK"), cx, cy); cy += 18;
            txt(g, t("下行", "down") + "  " + netRecv, cx, cy, mono(Font.PLAIN, 11), theme.TEXT); cy += 18;
            txt(g, t("上行", "up") + "    " + netSent, cx, cy, mono(Font.PLAIN, 11), theme.TEXT);

            g.setClip(oldClip);
        }

        private int block(Graphics2D g, String label, String name, String spec,
                          int x, int y, int w) {
            section(g, label, x, y);
            y += 15;
            y = wrapMono(g, name, x, y, w, mono(Font.PLAIN, 11), theme.TEXT, 14);
            y += 2;
            y = wrapMono(g, spec, x, y, w, mono(Font.PLAIN, 10), theme.SUBTEXT, 13);
            return y + 8;
        }

        private int sep(Graphics2D g, int x, int y, int w) {
            // 渐隐分隔线：两端淡出中间实，比硬线更现代
            int mid = x + w / 2;
            g.setPaint(new GradientPaint(x, 0, alpha(theme.BORDER, 0), mid, 0, theme.BORDER));
            g.setStroke(new BasicStroke(1f));
            g.drawLine(x, y, mid, y);
            g.setPaint(new GradientPaint(mid, 0, theme.BORDER, x + w, 0, alpha(theme.BORDER, 0)));
            g.drawLine(mid, y, x + w, y);
            return y + 12;
        }

        private void drawMetrics(Graphics2D g) {
            Layout L = layout;
            int x = L.mainX, y = L.cardY, w = L.mainW;
            // CPU 卡片副标题显示实时主频（与任务管理器一致：利用率旁边显示速度）
            String cpuSub = cpuFreqGHz > 0
                    ? fmt("%.2f GHz", cpuFreqGHz / 1000.0)
                    : "load";
            // 卡片数值取动画插值后的显示值（shown），真实值在 animXxx.target 中
            double cpuShown = animCpu.shown >= 0 ? animCpu.shown : cpuVal;
            double memShown = animMem.shown >= 0 ? animMem.shown : memVal;
            double gpuShown = animGpu.shown >= 0 ? animGpu.shown : gpuVal;
            Metric[] ms = {
                    // CPU：百分比作为大字显示在右侧，频率紧邻其左；
                    // 左下/右下均不再重复（与任务管理器一致）
                    new Metric("CPU", cpuShown, cpuHistory, theme.CPU,
                            "", ""),
                    new Metric("RAM", memShown, memHistory, theme.MEM,
                            memAvail, memDetail),
                    new Metric("GPU", gpuShown, gpuHistory, theme.GPU,
                            gpuDetail, "util")
            };            int gap = 10;
            int mw = L.cardW;
            for (int i = 0; i < ms.length; i++) {
                drawMetric(g, x + i * (mw + gap), y, mw, L.cardH, ms[i], i == chartIndex, i);
            }
        }

        /**
         * 指标色的提亮版：选中卡片用提亮色，未选中用原色。
         * 避免统一用白色 —— 在 mono 配色下 CPU 本身即白色，选中态会与其他指标混淆。
         */
        private Color brighten(Color c) {
            if (c == null) return theme.TEXT;
            float[] hsb = Color.RGBtoHSB(c.getRed(), c.getGreen(), c.getBlue(), null);
            // 灰阶色（mono 配色的三个指标色）保持无彩色：提亮只改亮度，
            // 否则会凭空染上暖色，与整套黑白灰主题不协调
            if (hsb[1] < 0.06f) {
                float b = theme.light
                        ? Math.max(0.25f, hsb[2] * 0.72f)
                        : Math.min(1f, Math.max(hsb[2], 0.96f));
                return new Color(Color.HSBtoRGB(hsb[0], 0f, b));
            }
            // 有彩色：饱和度提升、亮度提升到接近满值，得到醒目的高亮色
            float s = Math.min(1f, hsb[1] * 1.25f + 0.15f);
            float b = Math.min(1f, Math.max(hsb[2], 0.92f));
            if (theme.light) {
                // 浅色主题下压暗亮度，保证深色文字可读
                s = Math.min(1f, hsb[1] * 1.35f + 0.2f);
                b = Math.max(0.25f, hsb[2] * 0.82f);
            }
            int rgb = Color.HSBtoRGB(hsb[0], s, b);
            return new Color(rgb);
        }


        private void drawMetric(Graphics2D g, int x, int y, int w, int h, Metric m, boolean selected, int index) {
            panel(g, x, y, w, h);
            // 悬停效果：边框与背景随 animHover 平滑提亮
            float hov = (float) Math.max(0, Math.min(1, animHover[index].shown));
            if (hov > 0.01f) {
                g.setColor(alpha(theme.TEXT, (int) (hov * 46)));
                g.fill(rr(x + 1, y + 1, w - 2, h - 2, 12));
                g.setColor(alpha(theme.TEXT, (int) (hov * 120)));
                g.setStroke(new BasicStroke(1.2f));
                g.draw(rr(x + 0.5f, y + 0.5f, w - 1, h - 1, 12));
                g.setStroke(new BasicStroke(1f));
            }
            // 三张卡片未选中时文字亮度一致（都用主题文字色），只有被选中的那张提亮；
            // 指标色只用于进度条，避免 CPU 因配色偏白而显得「常亮」
            Color titleColor = theme.SUBTEXT;
            Color valueColor = theme.TEXT;
            Color subColor = theme.HINT;
            Color sub2Color = theme.HINT;
            Color hi = selected ? brighten(m.color) : m.color;
            if (selected) {
                g.setColor(alpha(hi, theme.light ? 24 : 30));
                g.fill(rr(x + 1, y + 1, w - 2, h - 2, 12));
                g.setColor(hi);
                g.setStroke(new BasicStroke(1.4f));
                g.draw(rr(x + 1, y + 1, w - 2, h - 2, 12));
                g.setStroke(new BasicStroke(1f));
                titleColor = hi;          // 标题提亮为该指标的高亮色
                valueColor = theme.TEXT;  // 百分比保持主题文字色
                subColor = theme.SUBTEXT;
                sub2Color = theme.SUBTEXT;
            }
            int px = x + 12;
            txt(g, m.label, px, y + 18, mono(Font.BOLD, 11), titleColor);
            if (m.value >= 0) {
                String p = fmtPct(m.value);
                Font pf = mono(Font.BOLD, 15);
                int pw = g.getFontMetrics(pf).stringWidth(p);
                txt(g, p, x + w - 12 - pw, y + 19, pf, valueColor);
                // CPU 卡片：在利用率左边追加实时主频（任务管理器样式：77% 3.42 GHz）
                if (m.label.equals("CPU") && cpuFreqGHz > 0) {
                    String f = fmt("%.2f GHz", cpuFreqGHz / 1000.0);
                    Font ff = mono(Font.BOLD, 11);
                    int fw = g.getFontMetrics(ff).stringWidth(f);
                    txt(g, f, x + w - 12 - pw - fw - 8, y + 21, ff, subColor);
                }
                // 进度条统一用中性灰：三张卡片视觉权重一致，
                // 指标色只在选中态出现，避免 CPU 因配色偏白而显得「常亮」
                thinBar(g, px, y + 30, w - 24, m.value,
                        selected ? hi : theme.SUBTEXT);
            } else {
                thinBar(g, px, y + 30, w - 24, 0, theme.SUBTEXT);
            }
            if (!m.sub1.isEmpty()) {
                txt(g, m.sub1, px, y + 48, mono(Font.PLAIN, 10), subColor);
            }
            if (!m.sub2.isEmpty()) {
                Font f = mono(Font.PLAIN, 9);
                int sw = g.getFontMetrics().stringWidth(m.sub2);
                txt(g, m.sub2, x + w - 12 - sw, y + 48, f, sub2Color);
            }
        }

        private void drawChart(Graphics2D g) {
            Layout L = layout;
            int x = L.mainX, y = L.chartY, w = L.mainW, h = L.chartH;
            panel(g, x, y, w, h);
            String[] names = {"CPU", "RAM", "GPU"};
            double[] data = chartIndex == 0 ? cpuHistory : chartIndex == 1 ? memHistory : gpuHistory;
            Color lineColor = chartIndex == 0 ? theme.CPU : chartIndex == 1 ? theme.MEM : theme.GPU;
            String title = t(names[chartIndex] + " 历史 · 60 个样本",
                    names[chartIndex] + " HISTORY · 60 samples");
            txt(g, title, x + 14, y + 18, mono(Font.BOLD, 10), theme.SUBTEXT);

            int gx = x + 42, gy = y + 30, gw = w - 56, gh = h - 48;
            String[] labels = {"100", "50", "0"};
            for (int i = 0; i < 3; i++) {
                int ly = gy + i * gh / 2;
                g.setColor(theme.GRID);
                g.drawLine(gx, ly, gx + gw, ly);
                txt(g, labels[i], x + 8, ly + 4, mono(Font.PLAIN, 9), theme.HINT);
            }
            for (int i = 1; i < 4; i++) {
                int lx = gx + i * gw / 4;
                g.setColor(theme.GRID);
                g.drawLine(lx, gy, lx, gy + gh);
            }

            int n = data.length;
            // 至少需要两个采样点才能连线，否则除零/越界
            if (n < 2) { g.setStroke(new BasicStroke(1f)); return; }
            // 计算采样点
            int[] px = new int[n], py = new int[n];
            for (int i = 0; i < n; i++) {
                px[i] = gx + i * gw / (n - 1);
                py[i] = gy + gh - (int) Math.round(data[i] * gh);
            }
            // Catmull-Rom 平滑曲线
            java.awt.geom.GeneralPath path = new java.awt.geom.GeneralPath();
            if (n >= 2) {
                path.moveTo(px[0], py[0]);
                for (int i = 0; i < n - 1; i++) {
                    int x0 = px[i > 0 ? i - 1 : 0], y0 = py[i > 0 ? i - 1 : 0];
                    int x3 = px[i + 2 < n ? i + 2 : n - 1], y3 = py[i + 2 < n ? i + 2 : n - 1];
                    path.curveTo(
                        px[i] + (px[i + 1] - x0) / 6f, py[i] + (py[i + 1] - y0) / 6f,
                        px[i + 1] - (x3 - px[i]) / 6f, py[i + 1] - (y3 - py[i]) / 6f,
                        px[i + 1], py[i + 1]);
                }
            }
            // 渐变面积填充（曲线下方）
            java.awt.geom.GeneralPath area = new java.awt.geom.GeneralPath(path);
            area.lineTo(px[n - 1], gy + gh);
            area.lineTo(px[0], gy + gh);
            area.closePath();
            g.setPaint(new GradientPaint(0, gy, alpha(lineColor, 64), 0, gy + gh, alpha(lineColor, 0)));
            g.fill(area);
            // 曲线本体
            g.setColor(lineColor);
            g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(path);
            // 末端圆点
            g.fill(rr(px[n - 1] - 2.5f, py[n - 1] - 2.5f, 5, 5, 3));
            g.setStroke(new BasicStroke(1f));
        }

        /** 同色但带 alpha */
        private Color alpha(Color c, int a) {
            return new Color(c.getRed(), c.getGreen(), c.getBlue(), a);
        }

        private void drawThreads(Graphics2D g) {
            Rectangle r = threadRect();
            int x = r.x, y = r.y, w = r.width, h = r.height;
            panel(g, x, y, w, h);
            // 该计数器(\Processor(*)\% Processor Time) 每个「逻辑处理器」一条，
            // 展示的是各核心占用率而非线程级占用，标题据此命名以免误导
            txt(g, t("CPU 核心", "CPU CORES"), x + 14, y + 18, mono(Font.BOLD, 10), theme.SUBTEXT);

            double[] loads = threadLoads;
            if (loads == null || loads.length == 0) {
                txt(g, "--", x + 14, y + 40, mono(Font.PLAIN, 11), theme.HINT);
                return;
            }
            int total = loads.length;
            int visible = threadVisibleRows();
            if (total > visible) {
                String cnt = total + " " + t("核心", "cores");
                int cwid = g.getFontMetrics(mono(Font.PLAIN, 8)).stringWidth(cnt);
                txt(g, cnt, x + w - 16 - cwid, y + 18, mono(Font.PLAIN, 8), theme.HINT);
            }

            // 列表区域裁剪，滚出部分不绘制
            int listX = x + 1, listY = y + 30, listW = w - 2, listH = h - 30;
            java.awt.Shape oldClip = g.getClip();
            g.clip(new java.awt.Rectangle(listX, listY, listW, listH));

            int maxScroll = Math.max(0, total - visible);
            int scroll = Math.min(Math.max(0, threadScroll), maxScroll);
            int rowH = THREAD_ROW_H;
            int ry = listY + 12;

            for (int i = scroll; i < total && i < scroll + visible; i++) {
                txt(g, fmt("%02d", i), x + 14, ry + (rowH - 11) / 2 + 9,
                        mono(Font.PLAIN, 10), theme.SUBTEXT);
                miniBar(g, x + 44, ry + 3, w - 100, (int) Math.round(loads[i] * 100), theme.CPU);
                txt(g, fmt("%.0f%%", loads[i] * 100), x + w - 48, ry + (rowH - 11) / 2 + 9,
                        mono(Font.PLAIN, 9), theme.TEXT);
                ry += rowH;
            }
            g.setClip(oldClip);

            // 右侧细滚动条
            if (maxScroll > 0) {
                int trackX = x + w - 6, trackY = listY + 2, trackH = listH - 6;
                g.setColor(alpha(theme.BORDER, 90));
                g.fill(rr(trackX, trackY, 3, trackH, 2));
                int thumbH = Math.max(18, trackH * visible / total);
                int thumbY = trackY + (int) ((trackH - thumbH) * (scroll / (double) maxScroll));
                g.setColor(theme.HINT);
                g.fill(rr(trackX, thumbY, 3, thumbH, 2));
            }
        }

        private void drawProcesses(Graphics2D g) {
            Rectangle r = procRect();
            int x = r.x, y = r.y, w = r.width, h = r.height;
            panel(g, x, y, w, h);
            int total = procs.size();
            int visible = procVisibleRows();
            txt(g, t("进程 · 按 CPU 排序", "PROCESSES · sort CPU"),
                    x + 14, y + 18, mono(Font.BOLD, 10), theme.SUBTEXT);
            if (total > visible) {
                String cnt = total + " " + t("个", "");
                int cwid = g.getFontMetrics(mono(Font.PLAIN, 8)).stringWidth(cnt);
                txt(g, cnt, x + w - 16 - cwid, y + 18, mono(Font.PLAIN, 8), theme.HINT);
            }
            txt(g, "PID", x + 14, y + 34, mono(Font.PLAIN, 9), theme.HINT);
            txt(g, t("名称", "NAME"), x + 56, y + 34, mono(Font.PLAIN, 9), theme.HINT);
            txt(g, "CPU%", x + w - 152, y + 34, mono(Font.PLAIN, 9), theme.HINT);
            txt(g, "HANDLE", x + w - 100, y + 34, mono(Font.PLAIN, 9), theme.HINT);
            txt(g, "MEM", x + w - 50, y + 34, mono(Font.PLAIN, 9), theme.HINT);

            // 列表区域裁剪，滚出部分不绘制
            int listX = x + 1, listY = y + 42, listW = w - 2, listH = h - 42;
            java.awt.Shape oldClip = g.getClip();
            g.clip(new java.awt.Rectangle(listX, listY, listW, listH));

            int maxScroll = Math.max(0, total - visible);
            int scroll = Math.min(Math.max(0, procScroll), maxScroll);
            int rowH = PROC_ROW_H;
            int ry = listY + 14;

            // 交替行底色，提升可读性
            for (int i = scroll; i < total && i < scroll + visible; i++) {
                int row = i - scroll;
                int rowY = ry - 11;
                if (i == procSelected) {
                    g.setColor(alpha(theme.ACCENT, 46));
                    g.fill(rr(listX + 2, rowY, listW - 4, rowH, 5));
                } else if (row % 2 == 1) {
                    g.setColor(theme.light ? new Color(0, 0, 0, 10) : new Color(255, 255, 255, 8));
                    g.fillRect(listX + 1, rowY, listW - 2, rowH);
                }
                Proc p = procs.get(i);
                txt(g, String.valueOf(p.pid), x + 14, ry, mono(Font.PLAIN, 9), theme.SUBTEXT);
                String nm = p.name;
                if (nm.length() > 20) {
                    // 避免把代理对（emoji、扩展汉字）从中间截断产生非法字符
                    nm = nm.substring(0, 20);
                    if (!nm.isEmpty() && Character.isHighSurrogate(nm.charAt(nm.length() - 1))) {
                        nm = nm.substring(0, nm.length() - 1);
                    }
                }
                txt(g, nm, x + 56, ry, mono(Font.PLAIN, 9), theme.TEXT);
                txt(g, fmt("%.1f", p.cpu), x + w - 152, ry, mono(Font.PLAIN, 9), theme.TEXT);
                txt(g, p.handles > 0 ? String.valueOf(p.handles) : "--",
                        x + w - 100, ry, mono(Font.PLAIN, 9), theme.SUBTEXT);
                txt(g, fmtProcMem(p.mem), x + w - 50, ry, mono(Font.PLAIN, 9), theme.SUBTEXT);
                ry += rowH;
            }
            g.setClip(oldClip);
            if (total == 0) {
                txt(g, t("正在采集...", "collecting..."), x + 14, listY + 14, mono(Font.PLAIN, 9), theme.HINT);
            } else if (maxScroll > 0) {
                // 右侧细滚动条
                int trackX = x + w - 6, trackY = listY + 2, trackH = listH - 6;
                g.setColor(alpha(theme.BORDER, 90));
                g.fill(rr(trackX, trackY, 3, trackH, 2));
                int thumbH = Math.max(18, trackH * visible / total);
                int thumbY = trackY + (int) ((trackH - thumbH) * (scroll / (double) maxScroll));
                g.setColor(theme.HINT);
                g.fill(rr(trackX, thumbY, 3, thumbH, 2));
            }
            // 底栏提示可滚动
            if (total > visible) {
                String hint = t("共 " + total + " 个进程 · 滚轮查看", total + " processes · scroll");
                txt(g, hint, x + 14, y + h - 6, mono(Font.PLAIN, 8), theme.HINT);
            }
        }

        /** 进程内存：统一用 MB，小于 1MB 显示 0.x，避免混用 B/KB/MB 造成视觉杂乱 */
        private String fmtProcMem(long bytes) {
            if (bytes <= 0) return "--";
            if (bytes < 1024L * 1024L) return fmt("%.1f MB", bytes / (1024.0 * 1024.0));
            return fmtSize(bytes);
        }

        private void drawFooter(Graphics2D g) {
            Layout L = layout;
            int fy = L.footerY;
            g.setColor(theme.BORDER);
            g.drawLine(14, fy - 6, L.w - 14, fy - 6);
            txt(g, t("紧凑视图 · 1秒刷新 · ", "compact view · 1s refresh · ") + BUILD_TAG,
                    14, fy, mono(Font.PLAIN, 9), theme.HINT);
            String s = t("采样 1000ms", "sample 1000ms");
            Font f = mono(Font.PLAIN, 9);
            int sw = g.getFontMetrics().stringWidth(s);
            txt(g, s, L.w - 14 - sw, fy, f, theme.HINT);
        }

        // ---- 绘制原语 ----
        /** 圆角矩形路径（供填充/描边复用） */
        private java.awt.geom.RoundRectangle2D rr(int x, int y, int w, int h, int r) {
            int rad = Math.min(r, Math.min(w, h) / 2);
            return new java.awt.geom.RoundRectangle2D.Float(x, y, w, h, rad * 2, rad * 2);
        }

        /** 圆角矩形路径（浮点版，用于 0.5 像素对齐的描边） */
        private java.awt.geom.RoundRectangle2D rr(float x, float y, float w, float h, int r) {
            int rad = Math.min(r, (int) (Math.min(w, h) / 2));
            return new java.awt.geom.RoundRectangle2D.Float(x, y, w, h, rad * 2, rad * 2);
        }

        /** 卡片：柔和阴影 + 圆角底 + 圆角描边 */
        private void panel(Graphics2D g, int x, int y, int w, int h) {
            panel(g, x, y, w, h, 12);
        }

        private void panel(Graphics2D g, int x, int y, int w, int h, int radius) {
            // 阴影：向下偏移的半透明圆角，深色主题用黑色、浅色主题用灰
            Color sh = theme.light ? new Color(0, 0, 0, 16) : new Color(0, 0, 0, 90);
            g.setColor(sh);
            g.fill(rr(x, y + 2, w, h, radius));
            g.setColor(theme.PANEL);
            g.fill(rr(x, y, w, h, radius));
            g.setColor(theme.BORDER);
            g.setStroke(new BasicStroke(1f));
            g.draw(rr(x + 0.5f, y + 0.5f, w - 1, h - 1, radius));
        }

        /** 胶囊按钮：圆角填充 + 圆角描边 */
        private void drawButton(Graphics2D g, Rectangle r, String text) {
            int radius = r.height / 2;
            g.setColor(theme.BUTTON_BG);
            g.fill(rr(r.x, r.y, r.width, r.height, radius));
            g.setColor(theme.BUTTON_BORDER);
            g.setStroke(new BasicStroke(1f));
            g.draw(rr(r.x + 0.5f, r.y + 0.5f, r.width - 1, r.height - 1, radius));
            Font f = mono(Font.PLAIN, 11);
            g.setFont(f);
            int tw = g.getFontMetrics().stringWidth(text);
            txt(g, text, r.x + (r.width - tw) / 2, r.y + 15, f, theme.TEXT);
        }

        /** 细进度条：胶囊底 + 胶囊填充 */
        private void thinBar(Graphics2D g, int x, int y, int w, double v, Color c) {
            int h = 5, r = h / 2;
            g.setColor(theme.BORDER);
            g.fill(rr(x, y, w, h, r));
            int fw = (int) Math.round(w * Math.max(0, Math.min(v, 1)));
            if (fw > 0) {
                g.setColor(c);
                g.fill(rr(x, y, Math.max(fw, h), h, r));
            }
        }

        private void miniBar(Graphics2D g, int x, int y, int w, int pct, Color c) {
            thinBar(g, x, y + 2, w, pct / 100.0, c);
        }

        private void txt(Graphics2D g, String s, int x, int y, Font f, Color c) {
            Font use = fontFor(s, f);
            g.setFont(use);
            g.setColor(c);
            g.drawString(s, x, y);
        }

        private void section(Graphics2D g, String label, int x, int y) {
            txt(g, label, x, y, mono(Font.BOLD, 10), theme.HINT);
        }

        private int wrapMono(Graphics2D g, String s, int x, int y, int maxW,
                             Font f, Color c, int lh) {
            Font use = fontFor(s, f);
            g.setFont(use);
            StringBuilder line = new StringBuilder();
            for (String tok : s.trim().split("\\s+")) {
                String test = line.length() == 0 ? tok : line + " " + tok;
                if (g.getFontMetrics().stringWidth(test) > maxW && line.length() > 0) {
                    txt(g, line.toString(), x, y, use, c);
                    y += lh;
                    line = new StringBuilder(tok);
                } else {
                    line = new StringBuilder(test);
                }
            }
            if (line.length() > 0) { txt(g, line.toString(), x, y, use, c); y += lh; }
            return y;
        }

        private String uptime() {
            long ms = ManagementFactory.getRuntimeMXBean().getUptime();
            long min = ms / 60000;
            return (min / 60) + "h" + (min % 60) + "m";
        }
    }

    static final class Metric {
        final String label, sub1, sub2;
        final double value;
        final double[] history;
        final Color color;
        Metric(String label, double value, double[] history, Color color, String sub1, String sub2) {
            this.label = label; this.value = value; this.history = history;
            this.color = color; this.sub1 = sub1; this.sub2 = sub2;
        }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new PerfMonitor().setVisible(true));
    }
}
