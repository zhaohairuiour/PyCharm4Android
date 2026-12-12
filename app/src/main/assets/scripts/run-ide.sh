#!/bin/bash
# 容器内启动链：Xvfb -> x11vnc（带参数回退与端口探测）-> openbox / PyCharm
# 每个服务单独日志：/root/xvfb.log、/root/vnc.log；关键事件追加到 /root/ide.log
set -uo pipefail
export HOME=/root
export LANG=C.UTF-8
export XDG_RUNTIME_DIR=/tmp/xdg
unset JAVA_HOME JDK_HOME PYCHARM_JDK XAUTHORITY
mkdir -p /tmp/xdg /tmp/.X11-unix "$HOME/.config/JetBrains" /dev/shm 2>/dev/null

SCREEN="${PYCHARM_SCREEN:-1280x800}"
IDE_DIR="${PYCHARM_DIR:-/opt/pycharm}"
LOG=/root/ide.log
XL=/root/xvfb.log
VL=/root/vnc.log
START=$(date +%s)
: > "$LOG"; : > "$XL"; : > "$VL"
PORT_FILE=/opt/host/vnc_port
STATE_FILE=/opt/host/ide_state
rm -f "$PORT_FILE" /root/.vnc_port
# 状态机：starting → running → restarting → running / exited | crashed
state() { printf '%s\n' "$1" > "$STATE_FILE" 2>/dev/null || true; }
state starting

say() { echo "[run-ide +$(( $(date +%s) - START ))s] $*" | tee -a "$LOG"; }
say "run-ide.sh v1.14.9 · 自动分配 display 与 VNC 端口 · IDE 内重启不断线，退出后容器停止"

# 精确按进程名清理上一次残留。pkill -f 在 proot 下可能因 /proc 参数匹配不到，
# 这里用 -x 匹配 comm，并轮询等待真正退出；旧 Xvfb 会占住 /tmp/.X11-unix/X1，
# 导致新 Xvfb 报 “server already running” 后 exit=1、整个容器退出。
kill_stale() {
  local name="$1" i
  pkill -9 -x "$name" >/dev/null 2>&1 || true
  for i in $(seq 1 10); do
    pgrep -x "$name" >/dev/null 2>&1 || return 0
    sleep 0.2
  done
  say "警告：残留 $name 进程 $(pgrep -ax "$name" 2>/dev/null | tr '\n' ' ')"
}
kill_stale Xvfb
kill_stale x11vnc
kill_stale openbox
pkill -9 -x pycharm >/dev/null 2>&1 || true
pkill -9 -f "$IDE_DIR/" >/dev/null 2>&1 || true
for d in 1 2 3 4 5; do
  rm -f "/tmp/.X${d}-lock" "/tmp/.X11-unix/X${d}" 2>/dev/null || true
done

cleanup() {
  [ -n "${CLIP_WATCH_PID:-}" ] && kill -9 "$CLIP_WATCH_PID" >/dev/null 2>&1
  pkill -9 -x pycharm >/dev/null 2>&1 || true
  pkill -9 -f "$IDE_DIR/" >/dev/null 2>&1 || true
  pkill -9 -x Xvfb >/dev/null 2>&1 || true
  pkill -9 -x openbox >/dev/null 2>&1 || true
  pkill -9 -x x11vnc >/dev/null 2>&1 || true
}
trap 'cleanup' EXIT
trap 'cleanup; exit 143' INT TERM HUP

# proot 把 Android 的 gid 直接透传，容器 /etc/group 里没有这些 GID，bash 每次
# 启终端都会打一行 “groups: cannot find name for group ID 3003”。按当前进程的
# groups 补齐占位项，只影响显示，不动权限。
fill_groups() {
  local gid
  for gid in $(awk '/^Groups:/ {for (i=2; i<=NF; i++) print $i}' /proc/self/status 2>/dev/null); do
    grep -q "^[^:]*:[^:]*:$gid:" /etc/group 2>/dev/null && continue
    printf 'aid_%s:x:%s:\n' "$gid" "$gid" >> /etc/group 2>/dev/null || true
  done
}
fill_groups

# PyCharm 新建解释器要用 venv/ensurepip；老装机器的 rootfs 里可能没有 pip，
# 在后台补齐，不阻塞 IDE 启动；成功后打标记，之后不再检查。
ensure_pip() {
  [ -f /opt/host/.pip_ready ] && return 0
  if command -v pip3 >/dev/null 2>&1 && python3 -c 'import venv, ensurepip' >/dev/null 2>&1; then
    touch /opt/host/.pip_ready; return 0
  fi
  say "后台补齐 python3-pip / python3-venv（首次约 1 分钟，不影响 IDE 使用）"
  { dpkg --configure -a || true; } >>"$LOG" 2>&1
  if apt-get install -y --no-install-recommends python3 python3-pip python3-venv >>"$LOG" 2>&1; then
    ln -sf "$(command -v pip3 2>/dev/null || echo /usr/bin/pip3)" /usr/local/bin/pip 2>/dev/null || true
    touch /opt/host/.pip_ready
    say "python3-pip / python3-venv 就绪，新建 venv 可直接用 pip"
  else
    say "python3-pip 安装失败（可稍后重试，或在终端用 python3 -m ensurepip）"
  fi
}
ensure_pip &

# 读 /proc/net/tcp 判断某端口是否 LISTEN（不依赖 bash /dev/tcp，也不依赖 ss/netstat）
port_listen() {
  local p=":$(printf '%04X' "$1")"
  awk -v p="$p" '$2 ~ p && $4 == "0A" {f=1} END {exit !f}' /proc/net/tcp /proc/net/tcp6 2>/dev/null
}

# 依次尝试 display :1..:5；跳过端口已被占用的 display。
# 这样即使旧 Xvfb / 别人的 VNC 服务杀不掉，也能换一个干净的 display 和端口，
# App 从 /opt/host/vnc_port 读取实际端口，不会连到需要密码的旧 x11vnc。
DISP=""
VNC_PORT=""
XVFB_PID=""
for d in 1 2 3 4 5; do
  if port_listen $((5900 + d)); then
    say "端口 $((5900 + d)) 已被占用，跳过 display :$d"
    continue
  fi
  say "尝试虚拟屏 :$d（${SCREEN}x24）"
  rm -f "/tmp/.X${d}-lock" "/tmp/.X11-unix/X${d}" 2>/dev/null || true
  Xvfb ":$d" -screen 0 "${SCREEN}x24" -nolisten tcp -ac -dpi 96 >"$XL" 2>&1 &
  XVFB_PID=$!
  READY=0
  for i in $(seq 1 12); do
    if [ -S "/tmp/.X11-unix/X$d" ] && kill -0 "$XVFB_PID" 2>/dev/null; then
      READY=1
      break
    fi
    kill -0 "$XVFB_PID" 2>/dev/null || break
    sleep 0.5
  done
  if [ "$READY" = 1 ]; then
    DISP=$d
    VNC_PORT=$((5900 + d))
    break
  fi
  kill -9 "$XVFB_PID" 2>/dev/null || true
  wait "$XVFB_PID" 2>/dev/null
  say "Xvfb :$d 未就绪（exit=$?）"
  tail -n 8 "$XL" | sed 's/^/[xvfb] /' >>"$LOG"
done

if [ -z "$DISP" ]; then
  say "X 启动失败：display :1..:5 均不可用"
  say "残留 Xvfb：$(pgrep -ax Xvfb 2>/dev/null | tr '\n' ' ')"
  {
    echo "--- /tmp/.X11-unix ---"
    ls -l /tmp/.X11-unix 2>&1
    echo "--- xvfb.log ---"
    tail -n 30 "$XL"
  } >>"$LOG"
  exit 2
fi
export DISPLAY=":$DISP"
printf '%s\n' "$VNC_PORT" > "$PORT_FILE" 2>/dev/null || say "警告：无法写入 $PORT_FILE"
say "X 就绪（display=:$DISP，Xvfb pid=$XVFB_PID，VNC 端口=$VNC_PORT）"

if ! command -v x11vnc >/dev/null 2>&1; then
  say "X11VNC_MISSING：容器内没有 x11vnc 可执行文件"
  exit 3
fi

# 以 x11vnc 自己的 "Listening for VNC connections" 日志为准判断就绪
# （不要把还在监听的进程杀掉：之前用 /proc 端口探测出现假阴性，误杀导致客户端永远 Connection refused）
start_vnc() {
  local label="$1"; shift
  say "x11vnc 启动【$label】port=$VNC_PORT"
  echo "--- attempt: $label ---" >>"$VL"
  # XDamage：只抓真正变化的区域。旧参数 -noxdamage 会让 x11vnc 每 10 ms 全屏
  # XGetImage + memcmp（1280×800 约 4 MB/次），既抢 CPU 又拖慢出帧；
  # 实测滚动场景 5 s 内 XDamage 75 帧 / 无 Damage 仅 22 帧。
  # nice +5：编码是纯吞吐活，让它给 PyCharm 的 EDT 和 Xvfb 让出 CPU
  nice -n 5 x11vnc -display ":$DISP" -rfbport "$VNC_PORT" -norc -noshm -forever -shared -nopw \
         -repeat -wait 8 -wait_ui 4 -defer 5 -xdamage "$@" >>"$VL" 2>&1 &
  local pid=$!
  local i
  for i in $(seq 1 60); do
    if grep -q "Listening for VNC connections" "$VL" 2>/dev/null; then
      echo "$VNC_PORT" > /root/.vnc_port
      say "VNC 就绪【$label】$(grep -m1 'Listening for VNC connections' "$VL")"
      return 0
    fi
    if ! kill -0 "$pid" 2>/dev/null; then
      wait "$pid" 2>/dev/null
      say "x11vnc 已退出【$label】exit=$?"
      break
    fi
    sleep 0.25
  done
  if kill -0 "$pid" 2>/dev/null; then
    if port_listen "$VNC_PORT"; then
      echo "$VNC_PORT" > /root/.vnc_port
      say "VNC 就绪【$label】（端口探测兜底）"
      return 0
    fi
    say "x11vnc 进程存活，但日志与端口都未确认监听【$label】"
  fi
  tail -n 15 "$VL" | sed 's/^/[vnc] /' >>"$LOG"
  kill "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
  return 1
}

say "x11vnc 版本：$(x11vnc -version 2>&1 | head -1)"
start_vnc "localhost" -localhost \
  || start_vnc "allow 127.0.0.1" -allow 127.0.0.1 \
  || { say "VNC_FAIL：两种参数均未确认监听，见 /root/vnc.log"; tail -n 30 "$VL" >>"$LOG"; }

# 深色 Windows 风格 openbox 主题 + 窗口规则（标题栏 30 px 按钮、Alt+F9/F10 快捷键）
if [ -f /opt/host/openbox-theme.tar ]; then
  mkdir -p "$HOME/.themes" "$HOME/.config/openbox"
  rm -rf "$HOME/.themes/Breeze-PyCharm"
  tar -xf /opt/host/openbox-theme.tar -C "$HOME/.themes" 2>>"$LOG" || say "主题解包失败（继续用默认主题）"
  cp /opt/host/openbox-rc.xml "$HOME/.config/openbox/rc.xml" 2>>"$LOG" || true
  say "窗口主题 Breeze-PyCharm 已安装（深色标题栏）"
fi

say "窗口管理器 openbox"
openbox --sm-disable >>"$XL" 2>&1 &

# 兼容已有安装：容器内 inotify 不可靠，禁用 JetBrains 原生文件监听，避免
# “File watcher gave up to operate / External file changes sync might be slow”。
if [ -f "$IDE_DIR/bin/idea.properties" ]; then
  grep -q '^idea.filewatcher.disabled=' "$IDE_DIR/bin/idea.properties" \
    || echo 'idea.filewatcher.disabled=true' >>"$IDE_DIR/bin/idea.properties"
  grep -q '^ide.no.platform.update=' "$IDE_DIR/bin/idea.properties" \
    || echo 'ide.no.platform.update=true' >>"$IDE_DIR/bin/idea.properties"
  say "已禁用原生 file watcher（容器内 inotify 不可靠）"
fi

# EelFileWatcher 会把本地路径全部上报为 manual watch root；原生 watcher 关闭后
# 这些 root 无人接管，PyCharm 就误报“External file changes sync might be slow”。
# 本项目不使用远程开发，直接关闭 Eel watcher，避免误报和 manual root 刷新。
CFG_ROOT="$HOME/.config/JetBrains"
DATA_DIR=$(sed -n 's/.*"dataDirectoryName"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$IDE_DIR/product-info.json" 2>/dev/null | head -1)
if [ -z "$DATA_DIR" ]; then
  DATA_DIR=$(basename "$(ls -d "$CFG_ROOT"/PyCharm* 2>/dev/null | head -1)" 2>/dev/null)
fi
[ -z "$DATA_DIR" ] && DATA_DIR="PyCharm2024.3"
CFG_DIR="$CFG_ROOT/$DATA_DIR"
mkdir -p "$CFG_DIR" 2>/dev/null || true
EARLY="$CFG_DIR/early-access-registry.txt"
# registry 文件是「键一行、值一行」交替；按 key 覆盖，保留其它项
registry_set() {
  local key="$1" val="$2"
  if [ -f "$EARLY" ]; then
    awk -v k="$key" 'NR % 2 == 1 { key = $0; next } { if (key != k) { print key; print } }' \
      "$EARLY" > "$EARLY.tmp" 2>/dev/null \
      && mv "$EARLY.tmp" "$EARLY" 2>/dev/null || rm -f "$EARLY.tmp" 2>/dev/null
  fi
  printf '%s\n%s\n' "$key" "$val" >> "$EARLY" 2>/dev/null
}
registry_set use.eel.file.watcher false \
  && say "已关闭 Eel 文件监听（避免 proot 下误报同步缓慢）"
# 软件渲染（Xvfb + proot）下，新 UI 的淡入/滑动动画会持续整窗重绘，
# 每帧都要把像素经 proot 写进 Xvfb，是点击后长时间无响应的主要来源之一。
registry_set ide.animation.disable true \
  && say "已关闭 IDE UI 动画（降低整窗重绘）"
# 输入时不等后台分析结束再画字，点击/打字反馈更快
registry_set editor.zero.latency.typing true \
  && say "已开启零延迟输入渲染"

# 堆内存等 JVM 参数由 App 写入 runtime/vmoptions.txt；用 JetBrains 支持的
# PYCHARM_VM_OPTIONS 覆盖安装目录默认文件和用户配置副本，避免“改了没生效”。
if [ -f /opt/host/vmoptions.txt ]; then
  export PYCHARM_VM_OPTIONS=/opt/host/vmoptions.txt
  say "JVM 参数：PYCHARM_VM_OPTIONS=/opt/host/vmoptions.txt $(grep -m1 '^-Xmx' /opt/host/vmoptions.txt 2>/dev/null || echo '(未找到 -Xmx)')"
fi

# 旧版本安装可能保留无执行位的原生 launcher，启动前补齐权限
[ -f "$IDE_DIR/bin/pycharm" ] && chmod +x "$IDE_DIR/bin/pycharm" 2>/dev/null

if [ ! -x "$IDE_DIR/bin/pycharm" ] && [ ! -x "$IDE_DIR/bin/pycharm.sh" ]; then
  say "IDE 目录不存在或不可执行：$IDE_DIR"
  exit 4
fi
# 优先原生 launcher：JetBrains 在脚本启动时会提示切换到 bin/pycharm；
# 原生 launcher 也负责正确的 fsnotifier / Restarter 生命周期。
LAUNCHER="$IDE_DIR/bin/pycharm"
if [ ! -x "$LAUNCHER" ]; then LAUNCHER="$IDE_DIR/bin/pycharm.sh"; fi
say "启动器：$(basename "$LAUNCHER")"
# IDE 守护循环：PyCharm 自己「Restart IDE」会退出 JVM，旧脚本随之退出并杀掉 Xvfb/x11vnc，
# 表现为整个 App 关闭。这里保持 X/VNC 常驻，IDE 退出后自动重新拉起。
# 剪贴板桥：x11vnc 0.9.16 在部分构建里不转发 CLIPBOARD（只写 CUTBUFFER0），
# PyCharm 读 CLIPBOARD 就永远粘贴不到手机复制的内容。这里用容器内 xclip
# 直接操作 X 选择：App 写 clip_in.txt → 这里写入 CLIPBOARD；CLIPBOARD 变化
# → 写 clip_out.txt 供 App 读取。整个循环只有 xclip 子进程，不经过 proot。
ensure_xclip() {
  command -v xclip >/dev/null 2>&1 && return 0
  say "后台安装 xclip（剪贴板同步需要，约 20 s）"
  { dpkg --configure -a || true; } >>"$LOG" 2>&1
  apt-get install -y --no-install-recommends xclip >>"$LOG" 2>&1
  command -v xclip >/dev/null 2>&1
}

clip_watch() {
  local last_in="" last_out="" cur b64
  : > /opt/host/clip_out.txt 2>/dev/null || true
  while true; do
    if [ -s /opt/host/clip_in.txt ]; then
      b64=$(head -c 262144 /opt/host/clip_in.txt 2>/dev/null)
      if [ -n "$b64" ] && [ "$b64" != "$last_in" ]; then
        if printf '%s' "$b64" | base64 -d 2>/dev/null | DISPLAY=":$DISP" xclip -selection clipboard -i 2>/dev/null; then
          last_in="$b64"
          say "剪贴板：手机 → PyCharm 已写入"
        fi
      fi
    fi
    # 读回 CLIPBOARD：PyCharm 内 Ctrl+C 后 1.5 s 内同步到手机
    cur=$(DISPLAY=":$DISP" timeout 1 xclip -selection clipboard -o 2>/dev/null | base64 -w0 2>/dev/null)
    if [ -n "$cur" ] && [ "$cur" != "$last_out" ]; then
      last_out="$cur"
      printf '%s' "$cur" > /opt/host/clip_out.txt 2>/dev/null || true
    fi
    sleep 1.5
  done
}

if ensure_xclip; then
  clip_watch &
  CLIP_WATCH_PID=$!
  say "剪贴板桥已启动（双向，容器内 xclip）"
else
  say "xclip 不可用，剪贴板退回 RFB CutText 通道"
fi

FAILS=0
EXTERNAL_PID=""
while true; do
  if [ -n "$EXTERNAL_PID" ]; then
    # JetBrains Restarter 已经拉起新实例：只观察它，不再重复启动，否则会跑两个 IDE
    say "等待 Restarter 拉起的 PyCharm 结束 pid=$EXTERNAL_PID"
    TICKS=0
    while kill -0 "$EXTERNAL_PID" 2>/dev/null; do
      # 新实例通常 5~10 s 出窗口；到点后把状态切回 running，App 的「正在重启」提示收掉
      TICKS=$((TICKS + 1))
      if [ "$TICKS" = 5 ]; then state running; fi
      NEW=$(pgrep -f "$IDE_DIR/" 2>/dev/null | head -1)
      if [ -n "${NEW:-}" ] && [ "$NEW" != "$EXTERNAL_PID" ]; then
        say "PyCharm 再次重启（新 pid=$NEW）"
        EXTERNAL_PID="$NEW"
      fi
      sleep 2
    done
    state exited
    say "PyCharm 已退出，容器停止（桌面与 VNC 一并关闭）"
    cleanup
    exit 0
  fi

  state running
  say "PyCharm 启动（$(basename "$LAUNCHER")，JBR 冷启动，首次 1~3 分钟）"
  ( cd "$IDE_DIR" && "$LAUNCHER" ) >>"$LOG" 2>&1 &
  IDE_PID=$!
  say "PyCharm 进程已拉起 pid=$IDE_PID"
  wait "$IDE_PID"
  CODE=$?
  say "PyCharm 退出（exit=$CODE）"

  # 「File → Restart IDE」时 Restarter 先退出旧 JVM、再拉起新实例；
  # 给 10 s 观察窗，出现新进程就复用当前 X/VNC，容器不退出。
  state restarting
  NEWPID=""
  for i in $(seq 1 4); do
    CAND=$(pgrep -f "$IDE_DIR/" 2>/dev/null | head -1)
    # 启动器退出瞬间 pgrep 可能抓到即将消失的包装进程，要求候选还能活 2 s 才算重启
    if [ -n "${CAND:-}" ] && [ "$CAND" != "$IDE_PID" ] && kill -0 "$CAND" 2>/dev/null; then
      sleep 2
      if kill -0 "$CAND" 2>/dev/null; then NEWPID="$CAND"; break; fi
    fi
    sleep 1
  done
  if [ -n "$NEWPID" ]; then
    say "检测到 PyCharm 正在自行重启（新 pid=$NEWPID），桌面与 VNC 保持"
    EXTERNAL_PID="$NEWPID"
    FAILS=0
    continue
  fi

  # 没有新实例：用户主动退出（0/130/143）就结束容器，App 的前台服务随之停止
  case "$CODE" in
    0|130|143)
      state exited
      say "PyCharm 已退出，容器停止（桌面与 VNC 一并关闭）"
      cleanup
      exit 0
      ;;
  esac

  # 非正常退出（崩溃/OOM）：最多自愈 2 次，仍失败则停容器并留 crashed 状态
  FAILS=$((FAILS + 1))
  state crashed
  if [ "$FAILS" -gt 2 ]; then
    say "PyCharm 连续异常退出（exit=$CODE），停止容器；详见 /root/ide.log"
    cleanup
    exit "$CODE"
  fi
  say "PyCharm 异常退出（exit=$CODE），5 s 后自动重启（第 $FAILS 次）"
  sleep 5
done
