package com.pycharm4android;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/**
 * 读取 run-ide.sh 写入 /opt/host/ide_state 的 IDE 生命周期状态。
 *
 * run-ide.sh 在「PyCharm 内重启」和「用户退出 PyCharm」两种情况下行为不同：
 * 重启时保持 X/VNC 常驻并改状态为 restarting，退出时结束容器并写 exited。
 * App 轮询这个文件，用来给用户明确提示，而不是只在 VNC 断开时猜。
 */
public final class IdeState {
    public static final String STARTING = "starting";
    public static final String RUNNING = "running";
    public static final String RESTARTING = "restarting";
    public static final String EXITED = "exited";
    public static final String CRASHED = "crashed";

    /** 空字符串表示还没读到（容器未启动或文件被清理） */
    public static String read(Context c) {
        File f = new File(Dirs.runtime(c), "ide_state");
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line = r.readLine();
            if (line == null) return "";
            String s = line.trim();
            switch (s) {
                case STARTING:
                case RUNNING:
                case RESTARTING:
                case EXITED:
                case CRASHED:
                    return s;
                default:
                    return "";
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    private IdeState() {}
}
