package com.pycharm4android;

import android.content.Context;
import android.util.Base64;

import java.io.File;

/**
 * 容器内 xclip 剪贴板桥。
 *
 * x11vnc 的 ClientCutText/ServerCutText 在部分发行版/构建下不转发 CLIPBOARD 选择
 * （实测 Ubuntu 24.04 的 0.9.16 只写 CUTBUFFER0，PyCharm 读的是 CLIPBOARD，
 * 所以「复制了粘贴不出来」）。这里改成走 X 选择本身：
 *   App 写 /opt/host/clip_in.txt  → 容器内 watch 循环 xclip -i 写入 CLIPBOARD
 *   容器内 watch 循环 xclip -o    → 写 /opt/host/clip_out.txt，App 读取
 * 两端都是普通文件读写，不额外拉起 proot 进程。
 */
public final class ClipboardBridge {
    private static final String IN = "clip_in.txt";
    private static final String OUT = "clip_out.txt";

    /** 本机 → 容器；内容以 Base64 传输，避免换行/编码问题 */
    public static boolean push(Context c, String text) {
        if (text == null || text.isEmpty()) return false;
        try {
            String b64 = Base64.encodeToString(text.getBytes("UTF-8"), Base64.NO_WRAP);
            File f = new File(Dirs.runtime(c), IN);
            Io.writeText(f, b64);
            // 容器没起来时目录可能不可写，长度对不上就认为失败
            return f.length() == b64.length();
        } catch (Throwable ignored) {
            // 交给 RFB ClientCutText 兜底
            return false;
        }
    }

    /** 容器 → 本机；没有新内容时返回 null */
    public static String pull(Context c) {
        File f = new File(Dirs.runtime(c), OUT);
        try {
            if (!f.exists() || f.length() == 0 || f.length() > 4 * 1024 * 1024) return null;
            String b64 = Io.readAll(f).trim();
            if (b64.isEmpty()) return null;
            byte[] raw = Base64.decode(b64, Base64.DEFAULT);
            return new String(raw, "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    private ClipboardBridge() {}
}
