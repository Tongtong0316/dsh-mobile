# dsh-mobile（安卓深度改造版）

上游 [thness/dsh-mobile](https://github.com/thness/dsh-mobile) 的分叉：把
DeepSeek Harness（dsh）完整装进安卓平板/手机的工程化版本——**dsh 0.2.1-alpha.2
（与官方 deepseek-ai/deepseek-harness master 对齐）+ 七项安卓兼容补丁 + 无缝启动链
+ 内存优化 + 无损升级管线**。

> 本分叉的改造基于上游 v0.10.1 APK 的 apktool 解码树（`android-port/dsh-mobile-src/`，
> smali 层），上游的 Kotlin 源码保留在原位供对照回移。发行包从 smali 树构建。

## 适配设备

| 形态 | 状态 | 说明 |
|---|---|---|
| **平板横屏**（小米 Pad 5 实测） | ✅ 主力形态 | 原生体验：官方桌面图标、零闪屏启动链 |
| **手机竖屏**（Redmi K30 实测） | ✅ 已适配 | WebView 注入式竖屏方案：设置页全屏移动布局（顶部 tab）、侧栏抽屉化+遮罩、触控目标 ≥44px、输入 16px 字号、禁双指缩放；详见 `weblaunch-java/WebLaunch.java` 内嵌 CSS 与 `docs/2026-10-24-android-handoff.md` |
| 通用 | arm64 + Android 8.0+ | x86 模拟器 / 32 位不支持 |

## 本分叉新增了什么

### 一、dsh 引擎侧：7 项安卓兼容补丁（`android-port/patches/`）

| # | 问题 | 修复 |
|---|---|---|
| 1 | node-pty 无安卓预编译 | NDK r27 编译 pty.node + spawn-helper（产物入库 `prebuilt/`） |
| 2 | sharp 无安卓版 | `@img/sharp-wasm32`（版本随 sharp）+ `@emnapi/runtime` |
| 3 | node-addon-system 拒绝 android 平台 | NDK 编译 system.node + flock.js 加 android 分支 |
| 4 | FBE 禁硬链接，`fs.link()` EACCES | link→rename（persistence-jsonl 4 处 + attachment-local 2 处；**defaultFileSystem 必须同时补 rename 方法映射，否则静默失败**） |
| 5 | 0.2.0 新增 node-addon-require-builtin 无安卓原生件 | 纯 JS 垫片（引擎带 `--expose-internals`，internal 模块可直取） |
| 6 | token 认证流程 | WebView 直载 token URL（303 换 30 天 cookie），一次性 token 不被旁路消耗 |
| 7 | 就绪探测 | EngineProbe 放宽为任意 HTTP 响应 |

`patches/apply-dsh-patches.sh` 一键重打（升级 dsh 版本时执行；锚点 assert 失败即报错，
不会静默跳过）。0.2.0-rc.2 → 0.3.0-rc.4 各版均全锚点命中。

### 二、应用侧：启动视觉链与可靠性（smali 改造）

- **启动链（零闪屏）**：黑窗 → 鲸鱼+转圈（onCreate 即亮，顶到页面画完）→
  `onPageFinished → revealWeb()` 唯一交接点；`showWeb` 不提前收引导层
- **WebLaunch.java**（`weblaunch-java/`，javac+d8+apktool 反汇编成 smali）：
  后台等 127.0.0.1:3080 真监听 + 识别**本次启动的新 token 行**才加载——
  根治"旧 token 提前加载 → ERR_CONNECTION_REFUSED 错误页闪屏"
- WebView `setMediaPlaybackRequiresUserGesture(false)`：插件视频可默认有声
- 重试自愈：onReceivedError → 鲸鱼引导 + 封顶退避（2.5s×10 → 15s）
- KeepAliveService 前台服务 + moveTaskToBack 后台驻留

### 三、引擎内存优化（`memopt.js`）

`NODE_OPTIONS=--max-old-space-size=512 --expose-gc --require=…/memopt.js`：
每分钟 RSS 巡检（软限 360MB 触发 full GC）+ 30 分钟兜底 GC。实测引擎冷启 43MB，
负载后稳定 ~220MB 总占用。

### 四、构建与分发管线

- `build-apk.sh`：apktool → zipalign → apksigner 一键出包
- `android-upgrade.sh`：**无损升级**（install -r + 仅清 files/usr 触发重解压，
  会话/设置/cookie 全保留；含 MIUI 安装弹窗自动确认）
- 快照重打包必须 `COPYFILE_DISABLE=1 tar cJf`（macOS 会把 npm 文件 xattr 塞成
  `._*` AppleDouble 条目，安卓解压后污染数万垃圾文件导致插件页报错）

## 从零构建

```sh
# 1. dsh npm 树（交叉安装，版本 = npm dist-tags.alpha 或 latest）
mkdir stage && cd stage && echo '{"name":"s","private":true}' > package.json
npm install @deepseek-ai/dsh@0.3.0-rc.4 --ignore-scripts --omit=dev --os=android --cpu=arm64

# 2. 打全部引擎侧补丁（传绝对路径）
sh android-port/patches/apply-dsh-patches.sh "$PWD/stage"

# 3. 组快照（保留 memopt.js）
mkdir -p snap/usr/lib && cp -R stage/node_modules snap/usr/lib/
cp android-port/memopt.js snap/usr/lib/
cd snap && COPYFILE_DISABLE=1 tar cJf ../snapshot.tar.xz usr
cp ../snapshot.tar.xz ../android-port/dsh-mobile-src/assets/

# 4. 出包
sh android-port/build-apk.sh
```

## 升级 dsh 版本

改步骤 1 的版本号重跑 1-4，然后 `android-upgrade.sh` 无损上机。

## 升级与分发机制（v34）

- **快照版本戳**（`weblaunch-java/SnapshotStamp.java`）：上游 `getEngineReady()` 只看 `usr/bin/node`
  是否存在，覆盖安装后旧快照仍在 → 新引擎永不解压 → **升级静默不生效**。现以 APK 内
  `assets/snapshot.tar.xz` 的 (CRC, size) 为指纹写入 `usr/.snapshot-stamp`，就绪要求指纹一致；
  不一致时自动清旧目录重解压。实测：`adb install -r` 后应用自行重解压 0.3.0 并写戳，二次启动秒进不重复解压。
- **版本号**：文本 `AndroidManifest.xml` 里必须直接写 `android:versionCode`/`versionName`
  （apktool 不会把 apktool.yml 的 versionInfo 注进包——此前所有版本都带着上游的 `5 / 0.10.1` 出厂）。
  **每个发行版递增 versionCode**，否则高版本用户装低版本会被系统拒绝。
- **签名**：v1 + v2 + v3 三方案（`apksigner verify` 在 minSdk≥24 时把 v1 显示为 false 属正常，
  加 `--min-sdk-version 21` 校验即可看到 true）。
- **分发文件名**用纯 ASCII 无空格：`DSH-Android-vNN.apk`。

## 安装排障（"安装包异常"/"解析包出错"）

按出现频率排序，前两项占绝大多数：

| 现象/原因 | 判断方法 | 处理 |
|---|---|---|
| **下载截断/被转码**（网盘、IM、浏览器"节省流量"会重压缩 APK 破坏签名块） | 文件大小与公布值不符 | 重新下载**完整单文件**；核对大小与 SHA-256 |
| **签名冲突**：设备上已有同包名 `com.dshmobile.shell` 但不同签名的版本（如上游 thness/dsh-mobile 的 debug 签名包、他人的构建） | 设置 → 应用管理里已有同名应用，且覆盖安装失败 | **先卸载旧版**再装（旧版数据会丢）；之后同签名可正常覆盖升级 |
| 版本降级 | `adb install` 报 `INSTALL_FAILED_VERSION_DOWNGRADE` | 卸载后重装，或装 versionCode 更高的版本 |
| MIUI/HyperOS 拦截 | 提示"未知来源"/"纯净模式" | 设置 → 应用设置 → 特殊权限 → 安装未知应用，给打开 APK 的那个应用授权；纯净模式关闭 |
| 存储不足 | `INSTALL_FAILED_INSUFFICIENT_STORAGE` | 需 ≥1.5GB 空闲（144MB 安装包 + 解压 700MB 运行时） |
| 32 位设备 | `getprop ro.product.cpu.abilist` 只有 `armeabi-v7a` | 不支持（运行时与原生件均为 arm64） |
| WebView 过旧（Android 8/9） | 能进应用但页面空白 | 从应用商店更新「Android System WebView」 |

**精确定位**：让用户连电脑执行 `adb install -r DSH-Android-vNN.apk`，输出的 `INSTALL_FAILED_*` /
`INSTALL_PARSE_FAILED_*` 代码即真实原因；或让用户截图完整报错弹窗。

## 已知边界

- 仅 arm64（`prebuilt/` 原生件）；x86 模拟器不可用
- 换签名密钥 = 已装用户必须卸载重装（数据丢失）
- MIUI 等系统建议：最近任务锁卡片 + 允许后台联网

## 致谢

- 上游 [thness/dsh-mobile](https://github.com/thness/dsh-mobile)（MIT, kelai141）
- [deepseek-ai/deepseek-harness](https://github.com/deepseek-ai/deepseek-harness)
