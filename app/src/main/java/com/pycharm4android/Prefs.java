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
        boolean user = p.getBoolean("heap_user", false);
        int target = suggestHeap(c);
        if (v <= 0) {
            p.edit().putInt("heap", target).apply();
            return target;
        }
        // 1.14.8 的迁移只抬到 1536，实测 2025.x 在 1 GB 级堆上 GC 停顿明显；
        // 用户没手动调过就按物理内存抬到建议值，手动设过的保持不动。
        if (!user && v < target) {
            p.edit().putInt("heap", target).apply();
            LogBus.append("[设置] 堆内存 " + v + " → " + target + " MB（按物理内存 " + ramMb(c)
                    + " MB 自适应，重启 PyCharm 生效）");
            return target;
        }
        return v;
    }

    /** 按物理内存给 PyCharm 的堆建议值：2025.x 官方最低 2048，缓存/索引都吃堆 */
    public static int suggestHeap(Context c) {
        long ram = ramMb(c);
        if (ram >= 11 * 1024) return 3072;
        if (ram >= 7680) return 2560;
        if (ram >= 5632) return 2048;
        if (ram >= 4096) return 1536;
        return Const.DEFAULT_HEAP_MB;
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
        sp(c).edit().putInt("heap", v).putBoolean("heap_user", true).apply();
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
