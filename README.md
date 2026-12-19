# 手机蓝牙桥（Phone BT Bridge）

把安卓手机变成电脑的「外置蓝牙射频」：手机装 APK → USB 连电脑 → 打开 USB 调试 → 在 App 里点一下 **开启电脑蓝牙** → 电脑浏览器里就能用手机的蓝牙扫描、连接、读写信道、订阅通知。

> 📦 当前版本：**v1.0**（APK 约 50 KB，minSdk 26 / Android 8.0+，targetSdk 34）

---

## 它是怎么工作的

```
┌──────────── 电脑 ────────────┐          USB 数据线          ┌──────────── 手机 ────────────┐
│ 浏览器 http://127.0.0.1:8765 │  ⇄  adb reverse 端口转发  ⇄  │ 手机蓝牙桥 App（前台服务）      │
│ 电脑端控制台（扫描/连接/读写） │                              │ HTTP 服务 127.0.0.1:8765     │
└──────────────────────────────┘                              │        ↓ Android BLE API     │
                                                              │   手机蓝牙芯片 ⇄ 附近蓝牙设备  │
                                                              └──────────────────────────────┘
```

- 手机 App 在 **127.0.0.1:8765** 启动一个只监听本机的 HTTP 服务 + 内置控制台页面；
- 电脑执行 `adb reverse tcp:8765 tcp:8765`，把电脑的 `127.0.0.1:8765` 经 USB 隧道转发到手机；
- 电脑浏览器打开 `http://127.0.0.1:8765`，所有扫描、连接、收发数据都由**手机的蓝牙芯片**完成；
- 不经过 Wi-Fi / 局域网，数据只走 USB 线。

## 能做什么 / 不能做什么

| ✅ 可以 | ❌ 不可以（系统级限制，非 App 能绕过） |
| --- | --- |
| 用手机射频做 **BLE 扫描**（名称、MAC、RSSI） | 让 Windows「设备管理器」多出一个蓝牙适配器 |
| **BLE GATT 连接**、发现服务与特征、读 / 写 / 订阅通知（含 HEX 与 UTF-8） | 把蓝牙耳机 / 蓝牙音箱的音频接到电脑（A2DP 需要系统级虚拟声卡与蓝牙协议栈） |
| **经典蓝牙扫描**、查看已配对设备、发起配对 | 让电脑用手机当蓝牙键鼠 / HID、传文件（需要 Windows 虚拟蓝牙驱动） |
| 电脑端网页控制台 + 本机 HTTP API（可接入自己的脚本） | Root / 刷机 / Xposed 之类改动 |

> 一句话：**这是「应用层」的电脑蓝牙借用方案**——电脑上的程序通过控制台或 HTTP API 使用手机蓝牙；不是驱动层虚拟蓝牙网卡。想要真正在系统里凭空多出蓝牙控制器，需要给电脑装虚拟蓝牙驱动并改手机蓝牙 HAL，普通 App 做不到。

## 快速开始

### 1. 手机端

1. 安装成品 APK `手机蓝牙桥-v1.0.apk`（随交付提供；也可在 GitHub 仓库 **Actions → Build APK → Artifacts** 下载，或按文末「自行构建」生成），安装时允许「安装未知来源应用」；
2. 打开 App，点 **开启电脑蓝牙**，按弹窗允许「附近的设备 / 通知」权限，并打开手机蓝牙；
3. App 显示 **运行中 · 等待电脑连接** 即可。

### 2. 手机连接电脑

1. 用可传数据的 USB 线连接电脑；
2. 手机「设置 → 关于手机 → 连点版本号 7 次」打开开发者选项 → 开启 **USB 调试**；
3. 手机弹窗「允许 USB 调试吗？」点 **允许**；
4. USB 用途选「文件传输」或「仅充电」都可以，只要 `adb devices` 能看到设备就行。

### 3. 电脑端

1. 电脑需要装好 **adb**（Android Platform-Tools，或任意手机助手自带的 adb；`adb devices` 能列出手机即可）；
2. 双击 `电脑端一键连接.bat`（仓库根目录或 `dist/` 下都有），脚本会自动执行：
   ```
   adb reverse tcp:8765 tcp:8765
   ```
   并打开浏览器 `http://127.0.0.1:8765`；
3. 没有 bat 也可以手动开 CMD 执行上面那行命令，再自己打开网址。

> App 主页上的「复制命令」按钮可以一键复制这行 adb 命令。
> 也可以直接在**手机浏览器**打开 `http://127.0.0.1:8765` 在手机上操作控制台。

### 4. 在控制台里使用

1. 点 **扫描 BLE 设备**（约 6 秒，出现手环、传感器、标签等）或 **扫描经典蓝牙**；
2. 在设备列表点 **连接**：App 会通过手机连接 GATT 并发现服务；
3. 展开服务，对每个特征可以：
   - **读取**：显示 HEX、UTF-8 文本与字节数；
   - **写入**：输入文本（UTF-8）或十六进制（HEX），可选「无响应写入」；
   - **订阅**：开启通知/指示，页面每 0.7 秒取回新数据并滚动记录 HEX 与文本；
4. 顶部胶囊显示手机蓝牙状态、手机型号、Android 版本与端口。

## 电脑端 HTTP API（供脚本/其他程序调用）

先完成 `adb reverse tcp:8765 tcp:8765`，然后访问 `http://127.0.0.1:8765`：

| 接口 | 说明 |
| --- | --- |
| `GET /api/status` | 手机型号、Android 版本、蓝牙是否开启、已连接数量 |
| `POST /api/scan?mode=ble&seconds=6` | BLE 扫描，返回 `{name,mac,rssi,connectable}` 列表 |
| `POST /api/scan?mode=classic&seconds=6` | 经典蓝牙发现 |
| `GET /api/bonded` | 已配对设备列表 |
| `POST /api/bond?mac=...` | 发起经典蓝牙配对 |
| `POST /api/connect?mac=...` | BLE 连接 + 发现 GATT 服务，返回服务/特征树 |
| `POST /api/read?mac=...&char=...` | 读特征，返回 `{hex,text,length}` |
| `POST /api/write?mac=...&char=...&hex=...&noresp=0` | 写特征（HEX 字符串） |
| `POST /api/notify?mac=...&char=...&enable=1` | 开启 / 关闭通知订阅 |
| `GET /api/value?mac=...&char=...` | 取某特征最近一次通知的值与计数 |
| `POST /api/disconnect?mac=...` | 断开连接 |

所有接口返回 JSON，失败时为 `{"ok":false,"error":"原因"}`。服务只绑定 `127.0.0.1`，不要把它暴露到局域网。

## 目录结构

```
.
├── .github/workflows/build.yml    # 推送后自动构建 APK 的 Actions 工作流
├── dist/
│   └── 电脑端一键连接.bat          # Windows 一键 adb reverse + 打开控制台
├── 电脑端一键连接.bat              # 同上（根目录方便直接拿）
├── README.md
└── source/BTBridge/
    ├── app/src/main/
    │   ├── AndroidManifest.xml
    │   ├── assets/ui.html         # 电脑端控制台（内嵌在 APK 里）
    │   ├── java/com/btbridge/phone/
    │   │   ├── MainActivity.java  # 主界面：开启/关闭、状态、日志
    │   │   ├── BridgeService.java # 前台服务：保活 + 通知
    │   │   ├── BridgeServer.java  # 127.0.0.1:8765 HTTP 服务与路由
    │   │   └── BleManager.java    # BLE 扫描/GATT/读写/订阅 + 经典蓝牙
    │   └── res/                   # 布局、主题、图标
    ├── build.sh                   # 无 Gradle 构建脚本
    └── tools_pack.py              # 把 classes.dex 打进 APK
```

## 自行构建

无需 Android Studio / Gradle，只需 JDK 17 与 Android SDK（platform 34 + build-tools 34.0.0 + platform-tools）：

```bash
export ANDROID_SDK=/path/to/android-sdk
cd source/BTBridge
./build.sh
# 产物输出到 ../../dist/手机蓝牙桥-v1.0.apk
```

构建流程：`aapt2 compile` → `aapt2 link` → `javac (Java 8 语法, android-34)` → `d8` → 打包对齐 → `apksigner` 签名（首次构建会生成 `build/btbridge.keystore`，密码 `android`，仅供个人侧载；发布到应用商店请换自己的签名）。

## 常见问题

- **bat 提示找不到 adb**：安装 Android Platform-Tools，或把 `adb.exe`（连同 `AdbWinApi.dll`、`AdbWinUsbApi.dll`）放到 bat 同目录。
- **`adb reverse` 失败 / 设备列表为空**：换一条能传数据的 USB 线；确认手机已开 USB 调试并在弹窗里点了「允许」；Windows 可装手机品牌官方 USB 驱动；执行 `adb kill-server` 后重试。
- **浏览器打不开 127.0.0.1:8765**：先确认手机 App 上点过「开启电脑蓝牙」且显示运行中，再重新运行 bat；部分安全软件会拦截本机端口，可临时放行。
- **BLE 扫描不到设备**：确认手机蓝牙已开、目标设备在广播状态（没被别的手机连着）；Android 12+ 必须允许「附近的设备」权限。
- **连接失败（status=133 / 超时）**：GATT 连接失败很常见——让设备靠近手机、关掉占用它的其他手机 App、熄屏后重试；部分只支持经典蓝牙（如普通耳机）的设备没有 GATT 服务，属于正常现象。
- **写入长数据失败**：默认 MTU 下单个数据包通常只有 20 字节；v1.0 未做自动分包/MTU 协商，请在控制台自行分段写入。
- **App 切后台/锁屏**：已使用前台服务保持运行，但部分国产系统（MIUI / 澎湃、ColorOS 等）还需要在电池设置里给「手机蓝牙桥」设为「无限制」。

## 已知限制（v1.0）

- 只实现 BLE GATT 与经典蓝牙扫描/配对，不含经典蓝牙 RFCOMM 数据连接、A2DP 音频、HID、SPP、文件传输；
- 不做 MTU 协商与自动分包；
- 同一时间每个 MAC 只保留一条 GATT 连接；GATT 操作按设备串行执行。

## 声明

本项目为个人学习与折腾用途，仅供在你自己拥有的设备上使用；请遵守当地法律法规与设备厂商条款。
