package com.pycharm4android;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 远程桌面显示页：VncView + 自绘软键盘 + 启动日志面板。
 * 启动阶段持续显示 ide.log（Xvfb / x11vnc / PyCharm）与 LogBus，VNC 未就绪时自动重连。
 */
public class DisplayActivity extends Activity implements VncClient.Listener {

    private VncView vncView;
    private VncKeyboardView imeInput;
    /** 系统输入法是否处于我们主动打开的状态（用于「键盘」按钮做开关） */
    private boolean imeOn = false;
    private TextView status;
    private LinearLayout logPanel;
    private LinearLayout dock;
    private TextView dockHandle;
    private FrameLayout.LayoutParams vncParams, logParams;
    private boolean dockCollapsed = false;
    private TextView logStage, logText;
    private ScrollView logScroll;
    private VncClient client;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean finished = false;
    private volatile boolean connected = false;
    private volatile boolean resumed = false;
    private final Runnable reconnect = this::connectAttempt;
    private boolean logsPinned = false;
    private final long startedAt = System.currentTimeMillis();
    private String shownLog = "";
    private String shownStage = "";
    private boolean logStickBottom = true;   // 用户滚到底部才自动跟随
    private boolean applyingLog = false;
    // 剪贴板双向同步：远端 ServerCutText → 本机；本机 → ClientCutText。
    // cbLast 记录最近一次同步内容，避免两端互相覆盖形成回环。
    private ClipboardManager cbMgr;
    /** 必须是同一个实例，remove 才能摘掉（方法引用每次都是新对象） */
    private final ClipboardManager.OnPrimaryClipChangedListener clipListener = this::pushClipboard;
    private String cbLast = null;
    /** 本次剪贴板变化来自容器（PyCharm 复制），不要再推回去，避免抖动/回环 */
    private boolean cbFromRemote = false;
    private Runnable logPump;
    private ExecutorService logIo;
    private volatile boolean logReadPending = false;
    private long lastIdeLength = -1, lastIdeModified = -1, lastIdeLogVersion = -1;
    private String cachedIde = "";
    private String connectHost = "127.0.0.1";
    private int connectPort = Const.VNC_PORT;
    private int retryCount = 0;

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // 系统输入法弹出时把画布让上去（标准行为），不要盖住底部、也不要把整个窗口推走
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);

        vncView = new VncView(this, null);
        FrameLayout.LayoutParams vp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        vp.bottomMargin = dp(90);   // 给底部控制坞让位
        vncParams = vp;
        root.addView(vncView, vp);

        imeInput = new VncKeyboardView(this);
        root.addView(imeInput, new FrameLayout.LayoutParams(2, 2, Gravity.LEFT | Gravity.TOP));


        buildLogPanel(root);
        buildToolbar(root);
        setContentView(root);
        cbMgr = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        // 之前只在「连上」和「窗口重新获得焦点」时推剪贴板，本 App 内复制后不会触发，
        // 于是复制了却同步不到 PyCharm。这里挂系统回调，任何一次复制都立即推送。
        if (cbMgr != null) {
            cbMgr.addPrimaryClipChangedListener(clipListener);
        }

        reportLastCrash();
        if (!IdeService.RUNNING) IdeService.start(this);
        logIo = Executors.newSingleThreadExecutor(r -> new Thread(r, "ide-log-tail"));
        startLogPump();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (!connected) connectAttempt();
        ui.removeCallbacks(statePoll);
        ui.postDelayed(statePoll, 800);
    }

    @Override
    protected void onPause() {
        resumed = false;
        ui.removeCallbacks(reconnect);
        ui.removeCallbacks(statePoll);
        if (client != null) client.close();     // 后台不再抓帧，避免息屏/切后台后仍在重连
        connected = false;
        super.onPause();
    }

    /** 上次崩溃的堆栈：写入 LogBus，日志面板可见，然后删除，避免重复 */
    private void reportLastCrash() {
        File f = new File(getFilesDir(), "crash.txt");
        if (!f.exists()) return;
        String s = Io.readAll(f);
        Io.rmRf(f);
        if (!s.isEmpty()) {
            LogBus.append("[上次崩溃]\n" + s);
        }
    }

    private void buildLogPanel(FrameLayout root) {
        logPanel = new LinearLayout(this);
        logPanel.setOrientation(LinearLayout.VERTICAL);
        logPanel.setBackgroundColor(0xE60E1013);
        logPanel.setPadding(dp(10), dp(10), dp(10), dp(10));

        logStage = new TextView(this);
        logStage.setTextColor(0xFF8AB4F8);
        logStage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        logStage.setTypeface(Typeface.DEFAULT_BOLD);
        logStage.setText("正在启动容器…");
        // 标题行右侧放「复制 / 分享」：日志面板禁止文本选择（否则会抢滚动），
        // 但复制需求必须满足，所以给显式按钮，长按正文也仍可整段复制。
        LinearLayout logHead = new LinearLayout(this);
        logHead.setOrientation(LinearLayout.HORIZONTAL);
        logHead.setGravity(Gravity.CENTER_VERTICAL);
        logHead.addView(logStage, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        logHead.addView(logPill("复制", v -> copyLogs(false)));
        logHead.addView(logPill("分享", v -> copyLogs(true)));
        logPanel.addView(logHead, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        logScroll = new ScrollView(this);
        logScroll.setFillViewport(true);
        logScroll.setVerticalScrollBarEnabled(true);
        logScroll.setScrollbarFadingEnabled(false);
        logText = new TextView(this);
        logText.setTextColor(0xFFCFD3D8);
        logText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        logText.setTypeface(Typeface.MONOSPACE);
        // 文本选择会抢走纵向拖拽手势；日志优先滚动，长按复制全文
        logText.setTextIsSelectable(false);
        logText.setOnLongClickListener(v -> {
            copyLogs(false);
            return true;
        });
        logScroll.addView(logText);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.topMargin = dp(6);
        logPanel.addView(logScroll, lp);
        logScroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
            if (applyingLog) return;
            View child = logScroll.getChildAt(0);
            if (child == null) return;
            logStickBottom = child.getHeight() - (y + logScroll.getHeight()) <= dp(24);
        });

        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        pp.topMargin = dp(8);
        pp.bottomMargin = dp(94);
        logParams = pp;
        root.addView(logPanel, pp);

        status = new TextView(this);
        status.setTextColor(0xFFFFFFFF);
        status.setTextSize(12);
        status.setGravity(Gravity.CENTER);
        status.setBackgroundColor(0xB3000000);
        status.setPadding(dp(12), dp(6), dp(12), dp(6));
        status.setVisibility(View.GONE);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        sp.topMargin = dp(8);
        root.addView(status, sp);
    }

    /** 日志面板标题行的小按钮 */
    private TextView logPill(String text, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFFE6E8EB);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF2A2D31);
        bg.setCornerRadius(dp(12));
        tv.setBackground(bg);
        tv.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        tv.setLayoutParams(lp);
        return tv;
    }

    /** 复制当前日志面板全文；share=true 时再拉起系统分享，方便直接发出来 */
    private void copyLogs(boolean share) {
        CharSequence cs = logText == null ? "" : logText.getText();
        String text = cs == null ? "" : cs.toString();
        if (text.isEmpty()) {
            Toast.makeText(this, "日志还是空的", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("PyCharm 日志", text));
            Toast.makeText(this, "已复制 " + text.length() + " 字", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "复制失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
        if (!share) return;
        try {
            android.content.Intent it = new android.content.Intent(android.content.Intent.ACTION_SEND);
            it.setType("text/plain");
            it.putExtra(android.content.Intent.EXTRA_SUBJECT, "PyCharm4Android 日志");
            it.putExtra(android.content.Intent.EXTRA_TEXT, text);
            startActivity(android.content.Intent.createChooser(it, "分享日志"));
        } catch (Throwable t) {
            LogBus.append("[日志] 分享失败：" + t);
        }
    }

    private void buildToolbar(FrameLayout root) {
        dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF21A1C20);
        bg.setCornerRadii(new float[]{dp(16), dp(16), dp(16), dp(16), 0, 0, 0, 0});
        bg.setStroke(dp(1), 0xFF34373D);
        dock.setBackground(bg);
        dock.setPadding(dp(6), dp(6), dp(6), dp(8));

        LinearLayout primary = new LinearLayout(this);
        primary.setOrientation(LinearLayout.HORIZONTAL);
        primary.setGravity(Gravity.CENTER_VERTICAL);
        primary.addView(pill("收起 ▾", v -> setDockCollapsed(true)));
        primary.addView(pill("键盘", v -> toggleIme()));
        primary.addView(pill("输入法", v -> pickIme()));
        primary.addView(pill("日志", v -> toggleLogs()));
        primary.addView(pill("诊断", v -> diagnose()));
        primary.addView(pill("重连", v -> {
            if (!IdeService.RUNNING) IdeService.start(this);
            if (client != null) client.close();
            retryCount = 0;
            connectAttempt();
        }));
        primary.addView(pillExit());

        HorizontalScrollView row1 = new HorizontalScrollView(this);
        row1.setHorizontalScrollBarEnabled(false);
        row1.addView(primary);
        dock.addView(row1, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout keys = new LinearLayout(this);
        keys.setOrientation(LinearLayout.HORIZONTAL);
        keys.setGravity(Gravity.CENTER_VERTICAL);
        keys.addView(pill("Ctrl", v -> toggleMod(VncKeyboardView.MOD_CTRL)));
        keys.addView(pill("Alt", v -> toggleMod(VncKeyboardView.MOD_ALT)));
        keys.addView(pill("Shift", v -> toggleMod(VncKeyboardView.MOD_SHIFT)));
        keys.addView(pill("Esc", v -> send(Keys.XK_ESCAPE)));
        keys.addView(pill("Tab", v -> send(Keys.XK_TAB)));
        keys.addView(pill("Enter", v -> send(Keys.XK_RETURN)));   // 确认对话框/提交默认按钮
        keys.addView(pill("空格", v -> send(Keys.XK_SPACE)));      // 勾选协议、接受补全
        keys.addView(pill("←", v -> send(Keys.XK_LEFT)));
        keys.addView(pill("→", v -> send(Keys.XK_RIGHT)));
        keys.addView(pill("↑", v -> send(Keys.XK_UP)));
        keys.addView(pill("↓", v -> send(Keys.XK_DOWN)));
        keys.addView(pill("PgUp", v -> send(Keys.XK_PAGE_UP)));
        keys.addView(pill("PgDn", v -> send(Keys.XK_PAGE_DOWN)));
        keys.addView(pill("右键", v -> vncView.setRightClickNext(true)));
        keys.addView(pill("放大", v -> vncView.setZoom(vncView.getZoom() * 1.25f)));
        keys.addView(pill("缩小", v -> vncView.setZoom(vncView.getZoom() / 1.25f)));
        keys.addView(pill("适配", v -> vncView.setZoom(1f)));

        HorizontalScrollView row2 = new HorizontalScrollView(this);
        row2.setHorizontalScrollBarEnabled(false);
        row2.addView(keys);
        LinearLayout.LayoutParams r2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2.topMargin = dp(4);
        dock.addView(row2, r2);

        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        root.addView(dock, bp);

        dockHandle = pill("控制栏 ▲", 0xFFB9F4FF, 0xE61A1C20, 0xFF3B5668, v -> setDockCollapsed(false));
        dockHandle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        dockHandle.setVisibility(View.GONE);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hp.bottomMargin = dp(8);
        root.addView(dockHandle, hp);
    }

    /** 收起/展开底部控制坞；收起后 VNC 画布与日志面板扩展到底部 */
    private void setDockCollapsed(boolean collapsed) {
        dockCollapsed = collapsed;
        dock.setVisibility(collapsed ? View.GONE : View.VISIBLE);
        dockHandle.setVisibility(collapsed ? View.VISIBLE : View.GONE);
        int bottom = dp(collapsed ? 42 : 90);
        vncParams.bottomMargin = bottom;
        vncView.setLayoutParams(vncParams);
        logParams.bottomMargin = collapsed ? dp(46) : dp(94);
        logPanel.setLayoutParams(logParams);
        if (collapsed) hideIme();
    }

    /** 圆角胶囊按钮 + 水波纹反馈，替代原来的灰色文字块 */
    private TextView pill(String text, View.OnClickListener l) {
        return pill(text, 0xFFE6E8EB, 0xFF2A2D31, 0xFF3B3E44, l);
    }

    private TextView pillExit() {
        return pill("退出", 0xFFFF8A80, 0xFF3A2323, 0xFF5A3434, v -> finish());
    }

    private TextView pill(String text, int textColor, int fill, int stroke, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextColor(textColor);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(12), dp(7), dp(12), dp(7));
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(17));
        shape.setStroke(dp(1), stroke);
        tv.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, null));
        tv.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        tv.setLayoutParams(lp);
        return tv;
    }

    private void addBtn(LinearLayout bar, String text, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFFE8EAED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setPadding(dp(10), dp(7), dp(10), dp(7));
        tv.setGravity(Gravity.CENTER);
        tv.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(2);
        bar.addView(tv, lp);
    }

    private void send(int keysym) {
        imeInput.sendKeyTap(keysym);
    }

    private void toggleMod(int mask) {
        imeInput.setLatched(imeInput.getLatched() ^ mask);
        int latched = imeInput.getLatched();
        status.setVisibility(latched == 0 ? View.GONE : View.VISIBLE);
        if (latched != 0) status.setText("修饰键锁定：" +
                (((latched & VncKeyboardView.MOD_CTRL) != 0) ? "Ctrl " : "") +
                (((latched & VncKeyboardView.MOD_ALT) != 0) ? "Alt " : "") +
                (((latched & VncKeyboardView.MOD_SHIFT) != 0) ? "Shift" : ""));
    }

    /** 键盘按钮 = 系统输入法（Gboard/搜狗/讯飞都可以），不再使用内置自绘键盘 */
    private void toggleIme() {
        if (imeOn) { hideIme(); return; }
        imeInput.setFocusableInTouchMode(true);
        imeInput.requestFocus();
        imeOn = true;
        // 少数输入法要求视图先完成一次布局/焦点变化才肯弹出，延迟 80 ms 再 show 一次
        imeInput.postDelayed(() -> VncKeyboardView.showIme(this, imeInput), 80);
        LogBus.append("[输入法] 打开系统键盘");
    }

    /** 让用户选输入法（多语言/五笔/手写等），走系统设置而不是自己画键盘 */
    private void pickIme() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showInputMethodPicker();
        } catch (Throwable t) {
            LogBus.append("[输入法] 打开选择器失败：" + t);
        }
    }

    private void hideIme() {
        imeOn = false;
        VncKeyboardView.hideIme(this, imeInput);
    }

    /** 收集容器内 X/VNC 状态到 LogBus，日志面板「服务日志」段可见 */
    private void diagnose() {
        android.widget.Toast.makeText(this, "正在收集诊断信息…", android.widget.Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                Proot.run(this, "echo '=== DIAG START ==='; "
                        + "date; "
                        + "ls -l /tmp/.X11-unix 2>&1; "
                        + "pgrep -a Xvfb 2>&1; pgrep -a x11vnc 2>&1; pgrep -af pycharm 2>&1 | head -2; "
                        + "top -bn1 2>/dev/null | head -14; "
                        + "echo '--- GC ---'; tail -n 12 /root/gc.log 2>&1; "
                        + "grep -c 'Pause' /root/gc.log 2>/dev/null; "
                        + "tail -n 25 /root/xvfb.log 2>&1; tail -n 25 /root/vnc.log 2>&1; "
                        + "echo '=== DIAG END ==='");
            } catch (Throwable t) {
                LogBus.append("[诊断] 失败：" + t);
            }
        }, "diag").start();
    }

    private void toggleLogs() {
        boolean show = logPanel.getVisibility() != View.VISIBLE;
        logsPinned = show;
        logPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            startLogPump();
            pumpLogs();
        } else if (connected) {
            stopLogPump();
        }
    }

    // ---------------- 启动日志 ----------------

    /** 启动/日志面板可见时轮询；连接成功且面板隐藏后完全停止，避免后台读 200KB 日志 */
    private void startLogPump() {
        if (finished || logPump != null) return;
        logPump = new Runnable() {
            @Override public void run() {
                if (finished) { logPump = null; return; }
                pumpLogs();
                boolean keep = !connected || logsPinned || logPanel.getVisibility() == View.VISIBLE;
                if (keep) {
                    ui.postDelayed(this, connected ? 1500 : 700);
                } else {
                    logPump = null;
                }
            }
        };
        ui.postDelayed(logPump, 200);
    }

    private void stopLogPump() {
        if (logPump != null) ui.removeCallbacks(logPump);
        logPump = null;
    }

    /** UI 线程只投递任务；读 200 KB 日志、拼关键事件全部在单线程后台完成，避免启动期卡顿 */
    private void pumpLogs() {
        final ExecutorService io = logIo;
        if (finished || io == null || logReadPending) return;
        logReadPending = true;
        final File ideLog = new File(Dirs.rootfs(this), "root/ide.log");
        io.execute(() -> {
            String body = null;
            String stageText = null;
            try {
                long len = ideLog.exists() ? ideLog.length() : 0;
                long mod = ideLog.exists() ? ideLog.lastModified() : 0;
                long busVer = LogBus.version();
                boolean ideChanged = len != lastIdeLength || mod != lastIdeModified;
                if (ideChanged) {
                    cachedIde = composeLog(tail(ideLog, 200_000));
                    lastIdeLength = len;
                    lastIdeModified = mod;
                }
                if (!ideChanged && busVer == lastIdeLogVersion) {
                    stageText = stage(cachedIde);
                } else {
                    lastIdeLogVersion = busVer;
                    body = cachedIde + "\n\n── 服务日志 ──\n" + LogBus.text(120);
                    if (body.length() > 6000) body = body.substring(body.length() - 6000);
                    stageText = stage(cachedIde);
                }
            } catch (Throwable t) {
                body = "日志读取失败：" + t;
                stageText = "日志读取失败";
            }
            final String fBody = body;
            final String fStage = stageText;
            ui.post(() -> {
                logReadPending = false;
                if (finished) return;
                if (fBody != null) applyLog(fBody);
                if (fStage != null && !fStage.equals(shownStage)) {
                    shownStage = fStage;
                    logStage.setText(fStage);
                }
            });
        });
    }

    /** 主线程只做 TextView 增量追加；用户上滑后停止自动跟随，避免每 1.5 s 被拉回底部 */
    private void applyLog(String body) {
        if (body.equals(shownLog)) return;
        int oldY = logScroll.getScrollY();
        applyingLog = true;
        if (!shownLog.isEmpty() && body.startsWith(shownLog)) {
            logText.append(body.substring(shownLog.length()));
        } else {
            logText.setText(body);
        }
        shownLog = body;
        logScroll.post(() -> {
            View child = logScroll.getChildAt(0);
            int max = child == null ? 0 : Math.max(0, child.getHeight() - logScroll.getHeight());
            logScroll.scrollTo(0, logStickBottom ? max : Math.min(oldY, max));
            applyingLog = false;
        });
    }

    /** 关键事件优先：run-ide / VNC / Xvfb / 诊断行，再附末尾 25 行原始输出 */
    private static String composeLog(String ide) {
        if (ide.isEmpty()) return "（ide.log 尚未生成）";
        String[] lines = ide.split("\n");
        java.util.ArrayList<String> key = new java.util.ArrayList<>();
        for (String ln : lines) {
            if (ln.contains("[run-ide") || ln.contains("VNC_") || ln.contains("X11VNC")
                    || ln.contains("x11vnc") || ln.contains("Xvfb") || ln.contains("=== DIAG")) {
                key.add(ln);
                if (key.size() > 150) key.remove(0);
            }
        }
        StringBuilder sb = new StringBuilder("── 关键事件 ──\n");
        for (String ln : key) sb.append(ln).append('\n');
        sb.append("\n── 末尾输出 ──\n");
        int from = Math.max(0, lines.length - 25);
        for (int i = from; i < lines.length; i++) sb.append(lines[i]).append('\n');
        return sb.toString();
    }

    private String stage(String ide) {
        int sec = (int) ((System.currentTimeMillis() - startedAt) / 1000);
        String s;
        if (connected) {
            s = "已连接";
        } else if (ide.contains("VNC_FAIL")) {
            s = "x11vnc 启动失败，点「诊断」查看 vnc.log";
        } else if (ide.contains("X 套接字未出现")) {
            s = "Xvfb 启动失败（见 xvfb.log）";
        } else if (ide.contains("PyCharm 启动")) {
            s = "PyCharm JVM 启动中（首次 1~3 分钟，之后会快）";
        } else if (ide.contains("x11vnc")) {
            s = "启动 x11vnc / 窗口管理器";
        } else if (ide.contains("虚拟屏")) {
            s = "启动 Xvfb 虚拟屏";
        } else if (IdeService.RUNNING) {
            s = "容器已启动，等待 run-ide.sh 输出";
        } else {
            s = "正在拉起容器（proot + Ubuntu）";
        }
        return s + " · 已等待 " + sec + " s";
    }

    /** 读取文件末尾 maxBytes，从第一个换行后开始，避免截断半行 */
    private static String tail(File f, int maxBytes) {
        if (f == null || !f.exists()) return "";
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long len = raf.length();
            long start = Math.max(0, len - maxBytes);
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            int off = 0;
            if (start > 0) {
                while (off < buf.length && buf[off] != '\n') off++;
                off++;
            }
            return new String(buf, off, buf.length - off, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    // ---------------- VNC 连接 ----------------

    private void connectAttempt() {
        if (finished || connected || !resumed) return;
        status.setVisibility(View.VISIBLE);
        connectPort = VncPort.read(this);
        status.setText("连接 " + connectHost + ":" + connectPort + " …");
        if (client != null) client.close();
        vncView.clearPending();
        client = new VncClient(connectHost, connectPort, this);
        vncView.setClient(client);
        imeInput.setClient(client);
        new Thread(client, "vnc").start();
    }

    @Override
    public void onConnected(int w, int h) {
        connected = true;
        ui.post(() -> {
            status.setVisibility(View.GONE);
            if (!logsPinned) {
                logPanel.setVisibility(View.GONE);
                stopLogPump();
            }
            vncView.onConnected(w, h);
        });
        pushClipboard();          // 连上后先推一次本机剪贴板，避免用户还得手动再复制一次
    }

    @Override
    public void onUpdate(List<int[]> rects) {
        vncView.queueUpdate(rects);   // VNC 线程直接入队，按帧合并，避免刷爆主线程 Handler
    }

    @Override
    public void onClipboard(String text) {
        if (text == null || text.isEmpty() || text.equals(cbLast)) return;
        cbLast = text;
        cbFromRemote = true;
        ui.post(() -> {
            try {
                if (cbMgr == null) return;
                cbMgr.setPrimaryClip(ClipData.newPlainText("PyCharm", text));
                LogBus.append("[剪贴板] 远端 → 本机 " + text.length() + " 字符");
            } catch (Throwable t) {
                LogBus.append("[剪贴板] 写入本机失败：" + t);
            }
        });
    }

    /** 本机剪贴板 → 远端；只在内容变化且发送成功时更新 cbLast */
    private void pushClipboard() {
        try {
            if (cbMgr == null || !cbMgr.hasPrimaryClip()) return;
            ClipData clip = cbMgr.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return;
            CharSequence cs = clip.getItemAt(0).coerceToText(this);
            if (cs == null) return;
            String s = cs.toString();
            if (s.isEmpty() || s.equals(cbLast)) return;
            cbLast = s;
            if (cbFromRemote) {          // 刚从容器同步过来的内容，不再回写
                cbFromRemote = false;
                return;
            }
            // 主通道：容器内 xclip 直接写 X CLIPBOARD（x11vnc 的 CutText 在部分构建不可用）
            boolean ok = ClipboardBridge.push(this, s);
            // 兜底：RFB ClientCutText（部分 x11vnc 只写 CUTBUFFER0，对 PyCharm 无效）
            if (!ok && client != null) client.sendClipboard(s);
            if (ok) LogBus.append("[剪贴板] 手机 → 容器 " + s.length() + " 字符");
        } catch (Throwable t) {
            LogBus.append("[剪贴板] 读取本机失败：" + t);
        }
    }

    /** 容器内 CLIPBOARD 变化 → 本机剪贴板（1 s 轮询 clip_out.txt，纯本地文件读） */
    private void pullClipboardFromContainer() {
        try {
            String t = ClipboardBridge.pull(this);
            if (t == null || t.isEmpty() || t.equals(cbLast)) return;
            cbLast = t;
            cbFromRemote = true;
            if (cbMgr != null) cbMgr.setPrimaryClip(ClipData.newPlainText("PyCharm", t));
            LogBus.append("[剪贴板] 容器 → 手机 " + t.length() + " 字符");
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // 从别的 App 复制后切回来：Android 10+ 后台读不到剪贴板，只能靠窗口获得焦点时补推
        if (hasFocus) pushClipboard();
    }

    // ---------------- IDE 生命周期提示 ----------------
    private String lastIdeState = "";
    private final Runnable statePoll = new Runnable() {
        @Override public void run() {
            if (finished || !resumed) return;
            pullClipboardFromContainer();
            String st = IdeState.read(DisplayActivity.this);
            if (!st.isEmpty() && !st.equals(lastIdeState)) {
                onIdeStateChanged(lastIdeState, st);
                lastIdeState = st;
            }
            ui.postDelayed(this, 1000);
        }
    };

    private void onIdeStateChanged(String from, String to) {
        switch (to) {
            case IdeState.RESTARTING:
                status.setVisibility(View.VISIBLE);
                status.setText("PyCharm 正在重启，桌面与 VNC 保持，稍候…");
                Toast.makeText(this, "PyCharm 正在重启…", Toast.LENGTH_SHORT).show();
                LogBus.append("[ide] PyCharm 内重启，X/VNC 不中断");
                break;
            case IdeState.RUNNING:
                if (IdeState.RESTARTING.equals(from) || IdeState.CRASHED.equals(from)) {
                    status.setVisibility(View.GONE);
                    Toast.makeText(this, "PyCharm 已重新就绪", Toast.LENGTH_SHORT).show();
                    LogBus.append("[ide] PyCharm 已重新就绪");
                }
                break;
            case IdeState.EXITED:
                status.setVisibility(View.VISIBLE);
                status.setText("PyCharm 已退出，容器已停止。点「重连」可重新启动");
                Toast.makeText(this, "PyCharm 已退出，容器已停止", Toast.LENGTH_LONG).show();
                LogBus.append("[ide] PyCharm 正常退出，容器已停止");
                break;
            case IdeState.CRASHED:
                status.setVisibility(View.VISIBLE);
                status.setText("PyCharm 异常退出，正在自动重启…");
                LogBus.append("[ide] PyCharm 异常退出，等待自动重启");
                break;
            default:
                break;
        }
    }

    @Override
    public void onSlowClick(long ms) {
        // 点击后 5 s 仍没有一帧画面：基本可断定卡在 IDE 进程（EDT/GC/索引），
        // 而非 VNC 传输。给 JVM 发 SIGQUIT 让其把线程栈写进 /root/ide.log 以便定位。
        LogBus.append("[vnc] 点击 " + ms + " ms 无画面，抓取 IDE 线程栈…");
        new Thread(() -> {
            try {
                Proot.run(this, "echo '=== SLOW CLICK " + ms + " ms ===' >> /root/ide.log; "
                        + "pkill -3 -f '/opt/pycharm/bin' 2>/dev/null; sleep 2; "
                        + "tail -n 80 /root/ide.log");
            } catch (Throwable t) {
                LogBus.append("[vnc] 线程栈抓取失败：" + t);
            }
        }, "slowclick").start();
    }

    @Override
    public void onError(Throwable t) {
        connected = false;
        ui.post(() -> {
            if (finished || !resumed) return;
            String msg = t == null ? "未知错误" : String.valueOf(t.getMessage());
            status.setVisibility(View.VISIBLE);
            if (msg.contains("Connection refused") || msg.contains("ECONNREFUSED")) {
                status.setText("x11vnc 尚未监听 " + connectHost + ":" + connectPort + "（属正常），1.5 s 后换端口/地址重试");
            } else {
                status.setText("VNC 断开 " + connectHost + ":" + connectPort + "：" + msg + "，1.5 s 后重连");
            }
            // 优先 127.0.0.1；每 4 次失败才换 ::1 试一轮
            retryCount++;
            if (retryCount % 4 == 0) {
                connectHost = "127.0.0.1".equals(connectHost) ? "::1" : "127.0.0.1";
            }
            if (!IdeService.RUNNING) {
                status.setText("容器已停止（IDE 已退出），点「重连」会重新拉起容器");
                return;                      // 容器不在，不再空转重连
            }
            startLogPump();
            ui.postDelayed(reconnect, 1500);
        });
    }

    @Override
    protected void onDestroy() {
        finished = true;
        resumed = false;
        ui.removeCallbacks(statePoll);
        if (cbMgr != null) {
            try { cbMgr.removePrimaryClipChangedListener(clipListener); } catch (Throwable ignored) {}
        }
        stopLogPump();
        if (logIo != null) logIo.shutdownNow();
        if (client != null) client.close();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
