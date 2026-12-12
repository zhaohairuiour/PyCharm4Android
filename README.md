<div align="center">

# PyCharm for Android

**在 Android 手机上运行 JetBrains 官方 PyCharm 桌面版**

[![Platform](https://img.shields.io/badge/platform-Android%208.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](#)
[![Arch](https://img.shields.io/badge/arch-arm64-00E5FF?style=flat-square)](#)
[![Root](https://img.shields.io/badge/root-not%20required-41E3A0?style=flat-square)](#)
[![UI](https://img.shields.io/badge/UI-v1.15.4-3D7BFF?style=flat-square)](#)

[介绍页](https://zhaohairuiour.github.io/PyCharm4Android/) · [下载最新版](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.15.4-arm64.apk) · [全部版本](#全部版本) · [构建](#构建)

</div>

---

## 这是什么

不是远程开发客户端，也不是重编译的“安卓版 PyCharm”。这个 APK 把三层运行时装进手机：

- **Linux 用户态**：Ubuntu 24.04 arm64 rootfs，Termux 版 proot 免 root 运行；
- **X 显示**：Xvfb 虚拟屏 + openbox 窗口管理 + x11vnc 自动分配 5901–5905 端口；
- **渲染与输入**：自研原生 RFB 客户端直接写 `Bitmap`，单指移动/轻点/长按拖拽、双指缩放、双指上下滑=滚轮、双指轻点=右键、**系统输入法（IME）**直连 X keysym（中文走 Unicode keysym，服务端动态映射 keycode）。

IDE 本体是 JetBrains 官方 Linux arm64 发行版，安装时按需下载，不塞进 APK。社区版 2022.3–2025.3、专业版 2022.3–2026.3.0.1 可选。

![PyCharm 欢迎页](docs/screenshots/screenshot-welcome.png)

## v1.15.4 更新：堆内存按物理内存自适应、GC 取证

排查过程：用本机 Xvfb + x11vnc 0.9.16（与线上同参 `-wait 8 -wait_ui 4 -defer 5 -xdamage`）跑真实 RFB 负载，同一个解码器实测 **Hextile 解码 0.10 ms/帧（p95 0.12 ms）、59 帧/s、2.5 KB/帧**；Raw 全量也只有 0.23 ms。结论：客户端解码、传输、绘制调度都不是延迟来源，瓶颈在 PyCharm 进程本身。

- 用户日志里 `-Xmx1024m` 是重点：PyCharm 2025.x 官方推荐 2048 MB，1 GB 堆在索引和补全期间会持续 GC，表现就是“点一下先卡住”。改为按物理内存自适应：≥11 GB→3072、≥7.5 GB→2560、≥5.5 GB→2048、≥4 GB→1536，更高才用 1024；只在用户没手动改过堆时自动抬升。
- `-XX:CICompilerCount=2`：JIT 编译线程按 CPU 数起，会和 EDT 抢大核，压到 2 个。
- `-Xlog:gc:file=/root/gc.log`：1 MB 滚动 GC 日志，`诊断` 里直接 `tail` 出来，下次卡顿能判断是 GC 停顿还是编辑期重绘。
- x11vnc 以 `nice -n 5` 启动：编码是纯吞吐活，给 PyCharm EDX 和 Xvfb 让出 CPU。
- 体积 308,159 B；覆盖安装，签名不变。

## v1.15.3 更新：触点涟漪恢复扩散动画、弹窗第一下点击失效

- 涟漪：上一版为省性能换成了静态圆环，手感丢了。现在恢复“由小到大扩散 + 淡出”的 260 ms 动画，但每帧只把圆环外接方框（约 32 dp 见方）标脏，用 `postInvalidateOnAnimation(l,t,r,b)` 按帧调度，不再整屏重绘——动画回来了，开销仍是局部。
- 弹窗点击：openbox 原来是 `clicktofocus`，弹出模态框（许可协议、确认框）时**第一下点击只用来聚焦窗口，会被吞掉**，看起来像卡死。改为 `followMouse=yes`、`focusDelay=0`、`raiseOnFocus=yes`：指针移入即聚焦，而点击流程本来就是先移动指针再按下，所以第一下就落在按钮上。
- 控制坞新增「Enter」「空格」两个键：协议框勾选用空格、默认按钮用 Enter，不用再精确点小方框。
- 新增 `-Djb.consents.confirmation.enabled=false`（JetBrains docker/CI 同款开关），跳过同意类确认弹窗，减少启动时被模态框拦住。
- 体积 308,099 B 不变；覆盖安装，签名不变。

## v1.15.2 更新：拖动/点击不再整屏重绘，日志可复制

- 卡顿主因（客户端侧）：触摸时**每次 MOVE 都整屏 `postInvalidate()`**，拖动一下等于每秒把 1280×800 的整幅位图合成 50~60 次；点击后的触点涟漪还带 260 ms 逐帧动画。改为光标**局部脏矩形**重绘（只重绘旧/新光标点附近，面积超半屏才退回整屏），涟漪改成一次性静态圆环，点击后只刷两次小区域。
- 合帧间隔 16 ms → 20 ms（约 50 fps），VNC 读取/解码线程提到 `THREAD_PRIORITY_DISPLAY`，主线程抢 CPU 时画面不再一顿一顿。
- 日志复制：日志面板标题行新增「复制」「分享」两个按钮——`复制` 把当前全文写进系统剪贴板并提示字数，`分享` 拉起系统分享面板可直接发出去；长按正文仍然整段复制（保留原手势）。之前只有隐藏的长按入口，且该路径与滚动冲突，实际很难触发。
- 体积 308,099 B → 308,103 B，几乎不变；覆盖安装，容器与 IDE 保留。

## v1.15.1 更新：修复系统输入法变成密码键盘、双指手势忽滚忽缩放

- 输入法：`VncKeyboardView` 原来用 `TYPE_TEXT_VARIATION_VISIBLE_PASSWORD` 隐藏联想，副作用是系统输入法会切到**密码键盘**模式——没有候选词、打不了中文。改为 `TYPE_CLASS_TEXT | TYPE_TEXT_FLAG_NO_SUGGESTIONS | TYPE_TEXT_FLAG_MULTI_LINE`，Gboard/搜狗/讯飞正常出九宫格或全键盘，中文候选正常。
- 双指手势：判定从「位移谁大听谁」改成**一次判定后锁定**。缩放必须满足“两指间距相对变化 ≥18% 且明显大于平移量”，否则一律按滚动/横向平移处理；滚动过程中手抖让两指开合不会再突然变成缩放。新增 `TWO_PAN` 模式，双指纯横向移动只平移画面。
- 两者都是手感问题，不涉及协议：输入仍走 keysym（ASCII 用 Latin-1；中文用 Unicode keysym，x11vnc 动态分配 keycode），滚轮仍是 Button4/Button5。

## v1.15.0 更新：改用系统输入法，删掉内置软键盘

- 「键盘」按钮改为直接拉起**系统输入法**（Gboard / 搜狗 / 讯飞 / 百度输入法都行），不再弹应用内自绘的 QWERTY。手机自带的中文、英文、手写、语音输入全部可用。
- 新增「输入法」按钮调用系统输入法选择器（`showInputMethodPicker`），多语言/五笔/双拼切换走系统设置，App 不再自己实现键盘布局。
- 输入转发：隐藏的 `EditText` 接收 IME 的 `commitText`，逐字符转成 keysym 发给 X。ASCII 直接用 Latin-1 keysym，非 ASCII 用 Unicode keysym（`0x01000000|码点`）——本机实测 x11vnc 会为未映射的 keysym 动态分配 keycode（`xmodmap -pke` 可见 `keycode 93 = U4E2D`），所以中文能直接打进 PyCharm。
- 窗口改为 `SOFT_INPUT_ADJUST_RESIZE`：系统键盘弹出时画布上移、不被键盘挡住，收起后恢复全屏。
- 保留一行「修饰键/导航键」：Ctrl / Alt / Shift（可锁定）、Esc、Tab、方向键、PgUp/PgDn、右键、缩放，这些普通输入法打不出来，仍放在底部控制坞里，可横向滑动。
- 删除 `SoftKeysView`（六行自绘键盘，约 4 KB 代码）：功能已被系统输入法 + 修饰键条完全覆盖。
- 体积：312,195 B → 308,099 B。

## v1.14.9 更新：剪贴板双向同步、双指只滚轮、IDE 退出即停容器

- 剪贴板：改为**容器内 xclip 直连 X CLIPBOARD**。此前的 RFB CutText 在 Ubuntu 的 x11vnc 0.9.16 上实测只写进 `CUTBUFFER0`，而 PyCharm 读的是 `CLIPBOARD`，所以“手机复制了粘贴不出来”。现在 `run-ide.sh` 起一个 `clip_watch` 循环：App 写 `/opt/host/clip_in.txt` → 写入 CLIPBOARD；CLIPBOARD 变化 → 写 `/opt/host/clip_out.txt` → App 读到后写系统剪贴板。两端都是文件读写，不额外拉起 proot 进程；xclip 缺失时自动退回 RFB CutText。
- 剪贴板（App 侧）：补上 `addPrimaryClipChangedListener`。1.14.8 只在“连上 VNC”和“窗口重新获得焦点”时推剪贴板，在本 App 内复制根本不会触发推送，这是复制不同步的直接原因。
- 双指手势：明确只做滚轮/缩放。原来两指先后落下容易先触发 500 ms 长按，松手就变成右键；现在只要本次按下过程中出现过第二根手指，整段手势都不再发送左键/右键。右键改用「长按后松手」或工具栏「右键」。
- IDE 生命周期：`run-ide.sh` 区分「IDE 内重启」和「用户退出」。`File → Restart IDE` 时 Restarter 会拉起新进程，脚本检测到新 PID 就保持 Xvfb/x11vnc 常驻并继续托管；**用户退出 PyCharm 则结束容器**，App 前台服务随之停止，不再无限重启。崩溃（非 0/130/143）最多自愈 2 次，仍失败就停容器保留 `crashed` 状态。
- 状态提示：新增 `/opt/host/ide_state`（`starting`/`running`/`restarting`/`exited`/`crashed`），App 每秒读一次——重启时提示「PyCharm 正在重启…」，退出时提示「PyCharm 已退出，容器已停止」，异常退出提示自动重启。
- Python 环境：`setup.sh` 增加 `python3-pip python3-venv`，`run-ide.sh` 对老安装做后台补齐并软链 `pip`，修掉终端里 `pip: command not found`，PyCharm 新建 venv 也能直接装包。
- 终端噪音：按 `/proc/self/status` 的 Groups 补齐 `/etc/group` 占位项，消除每开一个终端就出现的 `groups: cannot find name for group ID 3003`。
- 顺带修正 VNC 请求计数：`ServerCutText`/`Bell` 不再额外补发一次 `FramebufferUpdateRequest`，避免请求越积越多导致画面滞后。

## v1.14.8 更新：点击响应优化（目标点击 3 秒内出画面）

- 先定位再改：本机用真实 Xvfb 1280×800×24 + x11vnc 0.9.16（参数与线上一致）跑一个 Swing 基准窗体，用纯 socket 的 RFB 探针测「点击 → 收到首帧」为 **21 / 36 / 26 ms**，窗体自身「TAP → PAINT」为 7~15 ms。结论：**VNC 传输、x11vnc 参数、触摸发包路径都不是 15 秒延迟的来源**，瓶颈在 PyCharm 进程内（EDT 被索引/GC/整窗重绘占住）。
- JVM 侧：`-XX:ActiveProcessorCount=<2|4>`。Android 上报 8 核，但大核只有 2~4 个，JVM 按 8 核起 GC/JIT 线程会互相抢小核；按实际大核数限制后 GC 停顿更短。另加 `-XX:+PerfDisableSharedMem`（proot 下 `/tmp/hsperfdata` 落在 /data 真文件上，safepoint 期间反复写会拖慢 EDT）。
- IDE 侧：启动前向 `early-access-registry.txt` 写入 `ide.animation.disable=true`（软件渲染下新 UI 的淡入/滑动动画每帧都整窗重绘，经 proot 写进 Xvfb 是点击后长时间无反馈的主因之一）、`editor.zero.latency.typing=true`（不等后台分析先画字），并保留 1.14.6 的 `use.eel.file.watcher=false`。
- 堆内存：默认值改为自适应——总内存 ≥7 GB 的设备 1024 → **1536 MB**（一次性迁移，日志里会写「堆内存 1024 → 1536 MB」），小内存设备仍为 1024 MB，避免挤压系统。
- 渲染：`VncView` 改为**脏矩形重绘**，光标移动、单个菜单项这类小更新只失效对应区域（外扩 2 px），变化面积超过视图 55% 才整屏刷新。
- x11vnc 增加 `-wait_ui 4`：有输入时把 `-wait 8` 再压到 2 ms，点击后更快出帧。
- 触摸反馈：按下即在触点画一圈 260 ms 的扩散圆环（本地绘制，不依赖远端），任何卡顿下点击都有即时视觉响应。
- 卡顿取证：客户端记录「点击 → 首帧」毫秒数，≥250 ms 写一条 `[vnc] 点击→首帧 N ms`；≥5 s 时自动给 JVM 发 SIGQUIT，把线程栈追加到 `/root/ide.log`（60 秒限一次），日志面板「服务日志」可直接看到卡在哪个线程。「诊断」按钮同时输出 `top -bn1` CPU 快照。

## v1.14.7 更新：修复旧 Xvfb 占用 :1 导致容器退出

- 现象：启动约 20 秒后 `Xvfb 已退出，exit=1`，`/root/xvfb.log` 报 `_XSERVTransMakeAllCOTSServerListeners: server already running`、`Cannot establish any listening sockets`，随后 `[ide] 容器退出，exit=2`；部分设备在退出前还会弹“需要 VNC 密码认证”。
- 原因：上一次停止服务或强杀应用时，旧 `run-ide.sh` 的 Xvfb/x11vnc 子进程没有被可靠回收。新实例仍固定抢 `:1`/5901，Xvfb 因锁与 socket 冲突启动失败；VNC 客户端也可能连到旧 x11vnc 的认证端口。
- 修复：启动前按进程名精确清理 `Xvfb`/`x11vnc`/`openbox` 并轮询确认；收到 TERM 时清理后立即退出，不再让 IDE 守护循环把旧进程留在后台；依次探测 `:1`–`:5`，端口被占用就换下一个 display；实际端口写入 `/opt/host/vnc_port`，App 读取后连接；x11vnc 增加 `-norc`，忽略任何可能带密码的 `~/.x11vncrc`。
- 同时修正 IDE 退出检测：原来 `pgrep -f "pycharm"` 会匹配到 proot 父进程命令行里的包名 `com.pycharm4android`，PyCharm 退出后被误判为“仍在自行重启”而卡住；改用 `/opt/pycharm/` 安装目录精确匹配，IDE 退出后能正常重启。
- 结果：旧实例残留或 5901 被别的服务占用时自动落到 5902–5905，不再弹密码框，也不会因 `server already running` 直接退出容器。

## v1.14.6 更新：关掉误报的 Eel 文件监听

- proot 下 inotify 路径无法映射回容器路径，原生 `fsnotifier` 已禁用；但 JetBrains 的 `EelFileWatcher` 会把所有本地 root 上报为 manual watch root，原生 watcher 关闭后无人接管，于是弹“External file changes sync might be slow”。
- `run-ide.sh` 启动前在 PyCharm 配置目录写入 `early-access-registry.txt`：`use.eel.file.watcher=false`，关闭 Eel watcher。`FileWatcher` 不再有 operational watcher，既不误报，也不会对 manual root 做周期性刷新。
- 代价：终端/git 等外部工具改动的文件不会自动出现在 IDE，需要 `File → Reload All from Disk` 手动同步；IDE 内编辑、保存、运行不受影响。

## v1.14.5 更新：修复点击失效，双指上下滑动改为滚轮

- 修复 1.14.4 引入的点击回归：指针线程原先只保留最新状态，同一 UI 帧内的 `press(mask=1)` 会被随后的 `release(mask=0)` 覆盖，表现为“点屏幕任何位置都没反应”。改为有序事件队列：按下/抬起/右键/滚轮严格按序成包，仅合并 mask 相同的连续移动；
- 指针线程改用 `closed` 标志退出：连接建立前 `running=false` 不再让线程提前结束，消除“完全没有指针”的另一条路径；
- 双指手势重新分工：捏合 = 缩放，双指上下滑 = 滚轮（每约 24 dp 一格；上滑滚轮向下、下滑滚轮向上），横向位移仍用于平移；400 ms 内双指轻点仍触发右键；
- 键盘发送队列 16 → 256，降低快速输入丢键概率；
- 新增模拟 RFB 服务端的指针顺序测试：同一帧两次轻点、滚轮上下、右键的报文序列 `1,0,1,0,8,0,16,0,4,0` 全部按序到达。

## v1.14.4 更新：VNC 改走 Hextile，滚动和首帧更快

- RFB 客户端优先协商 Hextile（16×16 瓦片，背景色 + 单色/彩色子矩形），Raw 降为兜底；新增纯 Java `HextileDecoder`，按 RFC 6143 处理 subencoding 位、bg/fg 跨瓦片继承和非整瓦片边界；
- 1280×800 静态全屏首帧：Raw 4,096,115 B → Hextile 4,164 B（约 1/983）；滚动 3 s：63.1 MB → 0.81 MB（约 1/78），单帧解码 1.4~1.8 ms → 0.41~0.44 ms（本机 Xvfb + x11vnc 实测，帧缓冲 SHA-256 与 Raw 完全一致）；
- x11vnc 启用 XDamage（移除 `-noxdamage`），只抓真正变化的区域；`-wait 10 -defer 10` 调为 `-wait 8 -defer 5`。滚动 5 s 实测：XDamage 出帧 75，无 Damage 仅 22（全屏 XGetImage + memcmp 跟不上）；
- `VncView` 以 16 ms 窗口合并 RFB 矩形、跳过空更新、去掉 `DITHER_FLAG`（指针事件的合并策略在 1.14.5 改为有序队列）；
- 连接后日志打印 `[vnc] 服务端采用 Hextile 编码`，便于确认优化生效。

## v1.14.3 更新：堆内存改为输入框

- 堆内存设置改为数值输入框（256–6144 MB）+ 快捷档位，不再只有固定 6 档；输入框自动聚焦并弹出数字键盘；
- 应用后回读 `runtime/vmoptions.txt` 并在 Toast 中显示实际写入的 `-Xmx`，主界面按钮同步显示当前值；
- 堆参数改由 `PYCHARM_VM_OPTIONS` 文件承载，只托管 `-Xmx` 与容器相关 `-D`；`ReservedCodeCacheSize` / `MaxMetaspaceSize` 沿用官方默认，避免重复 `-XX` 让较小值覆盖官方值；
- PyCharm 运行中修改后可直接确认“立即重启”，启动脚本重新拉起 IDE 即读取新堆值；
- `run-ide.sh` 启动时把实际 `-Xmx` 写进日志，便于确认生效。

## v1.14.2 更新：日志滚动、VNC 光标与 apt 中断修复

- 日志区单独消费纵向手势，抬手后恢复外层页面拦截；滚动条常显，安装日志和显示页日志都不会被自动回底抢走；
- RFB `RichCursor` 补读 1 位透明掩码，修掉旧实现漏读导致的指针矩形异常与后续消息错位；光标上限降到 16dp，无服务端光标时备用箭头同步缩小；
- `setup.sh` 在 apt 前清理 dpkg/apt 锁并执行 `dpkg --configure -a`、`apt-get -f install`；首次安装失败时收敛 dpkg 后自动重试一次，修复“dpkg was interrupted”导致的 exit 100。

## v1.14.1 更新：日志滚动与 VNC 指针

- 日志区禁用文本选择，长按改为复制全文，避免 `TextView` 抢走纵向拖拽手势；
- 显示页日志上滑后停止自动回底，按 1.5 s 轮询刷新时保持阅读位置；主界面缓冲区整体替换时保留原滚动位置；
- RFB 增加 `RichCursor(-239)` 协商，直接绘制 x11vnc 的真实 X11 光标；服务端空光标时隐藏指针，异常大光标限制在 24dp，不再默认使用大号自绘箭头。

## v1.14.0 更新：修复堆内存修改不生效

- 堆参数写入 `runtime/vmoptions.txt`（保留官方默认 JVM 选项，只替换托管 `-Xmx` 块）；`run-ide.sh` 导出 `PYCHARM_VM_OPTIONS`，覆盖安装目录默认文件与用户配置副本；
- `applyToRootfs` 兼容 `pycharm64.vmoptions` / `pycharm.vmoptions`，写前先 `chmod 0644`；找不到默认文件不再直接报失败，并同步 runtime 参数；
- 写入后回读校验 `-Xmx`；每次启动 PyCharm 前自动刷新运行参数，运行中的实例需重启后读取新参数。

## v1.13.0 更新：第二轮性能优化

- RFB 输入改为 64 KB `BufferedInputStream`，协议头/矩形头不再逐字节触发 socket read；输出同样改为 16 KB 缓冲；
- Raw 像素解码改走 little-endian `IntBuffer` 批量读入，帧缓冲只做整像素 alpha 合成；大矩形缓冲区跨帧复用；
- `ide.log` 的 200 KB tail、关键事件拼接和 `LogBus` 快照全部移到 `ide-log-tail` 单线程，UI 只做增量 `TextView.append`；
- `TarGz` 普通条目直接用 `File` 拼接，只有 `..`、绝对路径或符号链接前缀才走 canonical 校验；目录 `mkdirs` 结果缓存，无执行位的普通文件跳过冗余 `chmod`；
- `Rootfs.verify` 先用 `Os.access(X_OK)` 判断，已可执行就不再在每次 proot 启动时重复 `chmod`。

## v1.12.0 更新：启动、解包与渲染性能

- proot 每次启动不再递归 `chmod` 整个 `usr/bin`、`usr/sbin`；rootfs 首次校验后写 `.p4a-rootfs-verified`，后续只检查关键 5 个文件；
- `TarGz` 整个解包过程复用一块 64 KB I/O 缓冲，不再为每个文件分配 64 KB；`skipFully`/pax 元数据也复用缓冲；
- 主界面空闲轮询从 800 ms 降到 2 s，设备内存/存储等详情 5 s 更新一次；状态、进度条、按钮只在值变化时刷新；
- 显示页连接成功且日志面板隐藏后停止日志轮询，不再每 800 ms 读取 200 KB `ide.log`；日志文件未变化时直接复用缓存；
- VNC 更新先入队、按 UI 帧合并，避免高频 RFB 消息刷爆主线程；`CopyRect` 改为原地按行拷贝，去掉每个矩形的 `w*h` 临时数组；
- `LogBus` 改为 `ArrayDeque` 环形日志，去掉 600 行上限下的 `ArrayList.remove(0)` 搬移。

## v1.11.0 更新：解包/删除进度与控制坞

- rootfs 与 PyCharm 解包新增实时进度：压缩包已读/总量、百分比、当前文件；容器内 tar 用 `--checkpoint` 上报，Java 解包回退同样有进度；
- 旧 IDE、临时目录、下载缓存和卸载流程显示“扫描文件 → 按字节删除”进度，不再只有结果 Toast；
- 底部控制坞新增「收起 ▾」，收起后保留「控制栏 ▲」，VNC 画布与日志面板自动扩展；
- 修复 proot 环境下的 file watcher / 脚本启动器提示：禁用原生 `fsnotifier`，优先 `bin/pycharm` 原生 launcher；
- 保留 v1.9.9 的强制横屏、v1.9.8 的六档堆内存与科技感安装界面。

## v1.9.9 更新：强制横屏

- 主界面与 IDE 显示页统一锁定 `sensorLandscape`，支持左右翻转，不再回到竖屏；
- 进入 PyCharm 后不会因手机姿态变化重排画面，VNC 帧缓冲保持稳定；
- 保留 v1.9.8 的堆内存六档调节与 v1.9.7 科技感安装界面。

## v1.9.8 更新：堆内存可调

- 主界面新增「堆内存」圆角胶囊，512 / 768 / 1024 / 1536 / 2048 / 3072 MB 六档可选；
- 已安装时直接改写 rootfs 内 `pycharm64.vmoptions`，托管块自动去重，不会叠加多个 `-Xmx`；
- 修改后无需重装，重启 PyCharm 即生效；安装中自动写入当前档位；
- 保留 v1.9.7 的科技感安装界面：深空渐变 + 青色网格背景、圆角状态卡/进度条/日志面板/对话框。

## 特性

| | |
|---|---|
| **官方 IDE** | 直接运行 JetBrains 官方 Linux arm64 构建，不是兼容层或重编译 |
| **免 root** | proot + 自编译 loader，零售机、未解锁 Bootloader 可用 |
| **原生 RFB** | Hextile + CopyRect，Raw 兜底；不走 noVNC / WebView，无 JS 解码 |
| **自动端口** | 优先 5901，被占用时服务端自动改用 5902–5905 并写入 `/opt/host/vnc_port`，客户端读取后连接 |
| **窗口外观** | Breeze-PyCharm 深色 openbox 主题，30 px 按钮、红色关闭、Alt+F9/F10 |
| **强制横屏** | 主界面与显示页锁定 `sensorLandscape`，可左右翻转，桌面画布始终横向铺满 |
| **堆内存可调** | 主界面六档 `-Xmx`（512–3072 MB），已安装容器原地改写 `pycharm64.vmoptions`，重启生效 |
| **版本管理** | 社区版/专业版双目录、断点续传、SHA-256 + 体积双校验、卸载与缓存清理 |
| **脚本自刷新** | 每次启动用 APK assets 覆盖容器内 `run-ide.sh`/`extract-ide.sh`/`setup.sh` |
| **崩溃可诊断** | `files/crash.txt` 下次启动自动回显；日志面板增量刷新、贴底才跟随 |
| **低开销运行** | rootfs 校验缓存、解包 I/O 复用、空闲 2 s 轮询、日志隐藏即停、VNC 帧合并 |

## 架构

```text
APK
├─ assets/proot/            proot + libtalloc + libandroid-shmem + loader
├─ assets/scripts/          setup.sh / run-ide.sh / extract-ide.sh
├─ assets/scripts/openbox-theme.tar + openbox-rc.xml
└─ Java
   ├─ SetupService           rootfs / PyCharm 下载、校验、解包、apt 安装
   ├─ IdeService             前台服务：常驻容器，IDE 退出后自动重启
   ├─ Proot / Rootfs         proot 命令组装、loader 覆盖、挂载点
   ├─ Downloader / Versions  多镜像、Range 续传、社区版/专业版版本目录
   ├─ TarGz                  纯 Java tar.gz 解包（保留权限/符号链接/硬链接）
   ├─ VncClient              原生 RFB：握手、Hextile/CopyRect/Raw、单线程发送队列
   └─ VncView                Bitmap 绘制、触摸状态机、内置箭头光标
```

运行链路：`proot Ubuntu → Xvfb（:1 起自动探测）→ x11vnc（5901 起自动分配）→ RFB → Canvas`。

## 全部版本

| 版本 | 日期 | 体积 | SHA-256 | APK |
|---|---|---|---|---|
| v1.15.4 | 2026-12-12 | 301 KB | [`bb1224a1d185…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.15.4-arm64.apk) |
| v1.15.3 | 2026-12-12 | 301 KB | [`5b6ace3dfd84…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.15.3-arm64.apk) |
| v1.15.2 | 2026-12-11 | 301 KB | [`6d6c8f675bb3…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.15.2-arm64.apk) |
| v1.15.1 | 2026-12-11 | 301 KB | [`b2fa06be6eae…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.15.1-arm64.apk) |
| v1.15.0 | 2026-12-11 | 301 KB | [`b5bd7cc72ed7…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.15.4-arm64.apk) |
| v1.14.9 | 2026-12-10 | 305 KB | [`3bb9efdd7e38…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.15.4-arm64.apk) |
| v1.14.8 | 2026-12-10 | 299 KB | [`965e372ec077…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.15.4-arm64.apk) |
| v1.14.7 | 2026-12-09 | 299 KB | [`2dc800d720a4…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.14.7-arm64.apk) |
| v1.14.6 | 2026-11-28 | 298 KB | [`32c0bd186555…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.14.6-arm64.apk) |
| v1.14.5 | 2026-11-28 | 298 KB | [`c0de9fdc4b14…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.14.5-arm64.apk) |
| v1.14.4 | 2026-11-28 | 293 KB | [`8b608fd30304…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.14.4-arm64.apk) |
| v1.14.3 | 2026-11-27 | 293 KB | [`2cd55c6a4110…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.14.3-arm64.apk) |
| v1.14.2 | 2026-11-24 | 289 KB | [`9633d0814382…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.14.2-arm64.apk) |
| v1.14.1 | 2026-11-24 | 289 KB | [`d460b4dbe92c…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.14.1-arm64.apk) |
| v1.14.0 | 2026-11-22 | 289 KB | [`55db48815070…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.14.0-arm64.apk) |
| v1.13.0 | 2026-11-22 | 289 KB | [`d3c998c6e2a2…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.13.0-arm64.apk) |
| v1.12.0 | 2026-11-22 | 289 KB | [`3b44d5fa47c2…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.12.0-arm64.apk) |
| v1.11.0 | 2026-11-22 | 285 KB | [`1724137332ee…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.11.0-arm64.apk) |
| v1.9.9 | 2026-11-21 | 280 KB | [`7cfb6f42baa6…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.9.9-arm64.apk) |
| v1.9.8 | 2026-11-21 | 280 KB | [`dbeef96e919c…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.9.8-arm64.apk) |
| v1.9.7 | 2026-11-21 | 276 KB | [`3462e049f328…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.9.7-arm64.apk) |
| v1.9.6 | 2026-11-21 | 270 KB | [`6d0f28581a09…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.9.6-arm64.apk) |
| v1.9.5 | 2026-11-21 | 262 KB | [`582d5806ca72…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.9.5-arm64.apk) |
| v1.9.4 | 2026-11-21 | 262 KB | [`6e3240e04f8d…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.9.4-arm64.apk) |
| v1.9.3 | 2026-11-21 | 261 KB | [`c4b3636208c7…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.9.3-arm64.apk) |
| v1.9.2 | 2026-11-21 | 261 KB | [`ad7f85cd7cca…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.9.2-arm64.apk) |
| v1.9.1 | 2026-11-21 | 257 KB | [`a1ae26ffad6b…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.9.1-arm64.apk) |
| v1.9.0 | 2026-11-21 | 257 KB | [`7264747e5834…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.9.0-arm64.apk) |
| v1.8.3 | 2026-11-21 | 257 KB | [`4b4859ace03d…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.8.3-arm64.apk) |
| v1.8.2 | 2026-11-21 | 257 KB | [`fa1f55fcac1b…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.8.2-arm64.apk) |
| v1.8.1 | 2026-11-21 | 257 KB | [`512b0564993d…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.8.1-arm64.apk) |
| v1.8.0 | 2026-11-21 | 257 KB | [`037324d95bd4…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.8.0-arm64.apk) |
| v1.7.2 | 2026-11-21 | 257 KB | [`f1e51d848634…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.7.2-arm64.apk) |
| v1.7.1 | 2026-11-21 | 257 KB | [`0b84b8b6d912…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.7.1-arm64.apk) |
| v1.7.0 | 2026-11-21 | 257 KB | [`abd6185b6650…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.7.0-arm64.apk) |
| v1.6.1 | 2026-11-21 | 244 KB | [`c2785aa82085…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.6.1-arm64.apk) |
| v1.6.0 | 2026-11-21 | 244 KB | [`0ecd197f0747…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.6.0-arm64.apk) |
| v1.5.0 | 2026-11-21 | 244 KB | [`de6a541cfa22…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.5.0-arm64.apk) |
| v1.4.0 | 2026-11-21 | 199 KB | [`cd2903d678d6…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.4.0-arm64.apk) |
| v1.3.0 | 2026-11-21 | 199 KB | [`503fe375a871…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.3.0-arm64.apk) |
| v1.2.0 | 2026-11-20 | 199 KB | [`75c8ec792c16…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.2.0-arm64.apk) |
| v1.1.1 | 2026-11-20 | 191 KB | [`6654047c1424…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.1.1-arm64.apk) |
| v1.1.0 | 2026-11-20 | 191 KB | [`15bf4da9f3df…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.1.0-arm64.apk) |
| v1.0.0 | 2026-11-20 | 187 KB | [`931c3830bb20…`] | [下载](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.0.0-arm64.apk) |

所有 APK 也放在 [`docs/apk/`](docs/apk/)，GitHub Pages 直接提供下载。覆盖安装保留容器与已下载的 IDE。

> 国内下载建议使用 [GitProxy 镜像](https://api.gitproxy.dev/raw.githubusercontent.com/zhaohairuiour/PyCharm4Android/main/docs/apk/PyCharm4Android-1.15.4-arm64.apk)；介绍页下载按钮默认走 GitProxy，也可切换 GitHub 直链。全版本文件与 SHA-256 均一致。

## 安装

1. 下载 `PyCharm4Android-1.15.1-arm64.apk`，允许“安装未知应用”；
2. 打开应用点「开始安装」：自动下载 Ubuntu base（约 30 MB）、校验 SHA-256、解包、apt 安装 X11/VNC，再下载 PyCharm（750 MB–1.3 GB）；
3. 点「启动 PyCharm」进入桌面。首次 JVM 冷启动 1–3 分钟，之后连接 App 从 `/opt/host/vnc_port` 读取的实际端口（5901–5905）。

要求：arm64 设备、Android 8.0+、建议 7 GB 内存、8 GB 以上空闲存储。

## 构建

需要 JDK 17、Android SDK 34、Gradle 8.7：

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
gradle assembleRelease --no-daemon
# 产物 app/build/outputs/apk/release/app-release.apk
```

`local.properties` 写入 `sdk.dir=/path/to/android-sdk`。当前使用 debug key 签名，覆盖安装可保留数据。

## 项目结构

- `app/src/main/java/com/pycharm4android/` — Android 端全部 Java 代码
- `app/src/main/assets/scripts/` — 容器内启动/解包/apt 脚本与 openbox 主题
- `docs/` — GitHub Pages 介绍页与全部历史 APK
- `PROJECT_LOG.md` — 逐版本开发日志与踩坑记录

## 已知限制

- 仅 arm64；x86 设备不适用。
- proot 的 ptrace 开销在启动/大量文件 IO 时明显，稳定后影响有限。
- 专业版需要 JetBrains 账号激活（含 30 天试用）。
- 首次安装依赖网络，国内建议使用阿里云/华为云镜像（应用内可切换）。

## 声明

本项目为非官方封装，与 JetBrains s.r.o. 无隶属关系。PyCharm 是 JetBrains s.r.o. 的商标；APK 不包含 IDE 本体，安装时从 JetBrains 官方 CDN 下载。

## License

[MIT](LICENSE)
