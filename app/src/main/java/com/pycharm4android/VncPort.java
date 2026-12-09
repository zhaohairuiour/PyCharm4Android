package com.pycharm4android;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/**
 * 读取 run-ide.sh 在 /opt/host/vnc_port 写下的实际 VNC 端口。
 *
 * 启动脚本会依次尝试 display :1..:5，端口随之为 5901..5905；固定写死 5901
 * 会在旧 x11vnc 仍占用端口时连到错误实例（甚至弹密码框）或直接失败。
 * 文件不存在或内容非法时回退 Const.VNC_PORT。
 */
public final class VncPort {
    public static int read(Context c) {
        File f = new File(Dirs.runtime(c), "vnc_port");
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line = r.readLine();
            if (line != null) {
                int p = Integer.parseInt(line.trim());
                if (p >= 5900 && p <= 5999) return p;
            }
        } catch (Throwable ignored) {
            // 启动早期文件可能尚未写入，回退默认端口
        }
        return Const.VNC_PORT;
    }

    private VncPort() {}
}
