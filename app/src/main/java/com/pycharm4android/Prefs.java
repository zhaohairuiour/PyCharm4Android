package com.pycharm4android;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;

/** 用户可调参数 */
public final class Prefs {
    private static final String NAME = "settings";

    public static String screen(Context c) {
        return sp(c).getString("screen", Const.DEFAULT_SCREEN);
    }

    public static void setScreen(Context c, String v) {
        sp(c).edit().putString("screen", v).apply();
    }

    public static int heapMb(Context c) {
        SharedPreferences p = sp(c);
        int v = p.getInt("heap", 0);
        if (v > 0) {
            // 旧默认值 1024 MB 对 2025.x 偏小：大内存机型一次性抬到 1536 MB，
            // 减少索引/分析期间的 GC 停顿；用户之后手动改过就不再覆盖。
            if (v == Const.DEFAULT_HEAP_MB && !p.getBoolean("heap_migrated", false)
                    && ramMb(c) >= 7 * 1024) {
                p.edit().putInt("heap", 1536).putBoolean("heap_migrated", true).apply();
                LogBus.append("[设置] 堆内存 1024 → 1536 MB（2025.x 建议值，重启 PyCharm 生效）");
                return 1536;
            }
            return v;
        }
        int def = ramMb(c) >= 7 * 1024 ? 1536 : Const.DEFAULT_HEAP_MB;
        p.edit().putInt("heap", def).apply();
        return def;
    }

    /** 物理内存 MB；取不到时返回 0 */
    public static long ramMb(Context c) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return 0;
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.totalMem / 1048576L;
        } catch (Throwable t) {
            return 0;
        }
    }

    public static void setHeap(Context c, int v) {
        // 用户手动设置过就标记，避免下一次 heapMb() 再按自适应规则覆盖其选择
        sp(c).edit().putInt("heap", v).putBoolean("heap_migrated", true).apply();
    }

    public static String aptMirror(Context c) {
        return sp(c).getString("apt_mirror", Const.APT_MIRROR);
    }

    public static void setAptMirror(Context c, String v) {
        sp(c).edit().putString("apt_mirror", v).apply();
    }

    /** rootfs 下载镜像索引，见 Mirrors.NAMES（0 = 自动） */
    public static int mirrorIndex(Context c) {
        return sp(c).getInt("mirror_index", 0);
    }

    public static void setMirrorIndex(Context c, int v) {
        sp(c).edit().putInt("mirror_index", v).apply();
    }

    /** 选择的 PyCharm 版本，空串表示最新 ARM64 版本 */
    public static String ideVersion(Context c) {
        return sp(c).getString("ide_version", "");
    }

    public static void setIdeVersion(Context c, String v) {
        sp(c).edit().putString("ide_version", v).apply();
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    private Prefs() {}
}
