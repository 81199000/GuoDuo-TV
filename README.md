<div align="center">

<img src="docs/assets/guoduo-icon.png" width="120" height="120" alt="GuoDuo">

# GuoDuo TV

**用遥控器在大屏上刷短剧，用手机当遥控器和输入法。**

GuoDuo 的 Android 电视 / 投影仪版，和 [GuoDuo（iPhone / iPad）](https://github.com/81199000/GuoDuo) 是一对。

![Android](https://img.shields.io/badge/Android-6.0%2B-3ddc84?style=flat-square&logo=android&logoColor=white)
![Screen](https://img.shields.io/badge/1920×1080-TV%20%2F%20投影仪-ed3b45?style=flat-square)
![License](https://img.shields.io/badge/license-GPL--3.0-blue?style=flat-square)

<br>

<img src="docs/screenshots/guoduo/tv-home.jpg" width="880" alt="GuoDuo TV 首页">

</div>

---

## 目录

- [简介](#简介)
- [界面预览](#界面预览)
- [功能一览](#功能一览)
- [系统要求](#系统要求)
- [使用教程](#使用教程)
  - [1. 安装到电视](#1-安装到电视)
  - [2. 登录](#2-登录)
  - [3. 遥控器怎么按](#3-遥控器怎么按)
  - [4. 手机遥控](#4-手机遥控)
  - [5. 用手机输入搜索](#5-用手机输入搜索)
  - [6. 设置说明](#6-设置说明)
  - [7. 检查更新](#7-检查更新)
- [开发者指南](#开发者指南)
  - [环境准备](#环境准备)
  - [编译](#编译)
  - [安装到电视调试](#安装到电视调试)
  - [发布新版本](#发布新版本)
  - [项目结构](#项目结构)
  - [手机遥控接口](#手机遥控接口)
- [常见问题](#常见问题)
- [致谢与协议](#致谢与协议)

---

## 简介

GuoDuo TV 是面向 **智能电视、电视盒子、投影仪** 的短剧客户端：

- 纯 Java 原生 Android 应用，为 1920×1080 大屏和遥控器操作设计，一个安装包通用 32 / 64 位 ARM 与 x86。
- 首页照 GuoDuo 手机版的「奈飞式」排版：顶部大海报 + 一行行横向剧集，选中哪部，顶部就直接播它的预告。
- 内置局域网服务，**手机扫一下二维码就是遥控器**，还能在手机上打字搜索、选剧投到电视上播。
- 片源以红果短剧为主，另外融合了 **西饭**、**河马** 的免费剧集（首页单独成行，搜索结果自动合并）。
- 自带 **自动检测更新**：有新版本时弹出更新内容，一键下载安装。

> 本项目基于开源项目 [绿果TV](https://github.com/Amor5207/lvguo-tv)（GPL-3.0）修改，电视端界面、交互、品牌均已重做。

---

## 界面预览

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/guoduo/tv-home.jpg" alt="首页"></td>
    <td width="50%"><img src="docs/screenshots/guoduo/tv-player-menu.jpg" alt="播放菜单"></td>
  </tr>
  <tr>
    <td align="center"><sub>首页：顶部大海报，选中即播预告</sub></td>
    <td align="center"><sub>播放中按「菜单」键：右侧玻璃菜单</sub></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/guoduo/tv-ambient.jpg" alt="环境光"></td>
    <td><img src="docs/screenshots/guoduo/tv-phone-remote.jpg" alt="手机遥控"></td>
  </tr>
  <tr>
    <td align="center"><sub>竖屏剧两侧环境光</sub></td>
    <td align="center"><sub>手机扫码遥控</sub></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/guoduo/tv-search.jpg" alt="搜索"></td>
    <td><img src="docs/screenshots/guoduo/tv-update.jpg" alt="更新"></td>
  </tr>
  <tr>
    <td align="center"><sub>搜索：右上角扫码用手机打字</sub></td>
    <td align="center"><sub>自动检测更新</sub></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/guoduo/tv-xifan-row.jpg" alt="西饭片源"></td>
    <td><img src="docs/screenshots/guoduo/tv-more.jpg" alt="更多"></td>
  </tr>
  <tr>
    <td align="center"><sub>西饭 / 河马片源，卡片角标区分</sub></td>
    <td align="center"><sub>每行最后「更多」进入该分类全部</sub></td>
  </tr>
</table>

---

## 功能一览

**首页**
- 顶部一行导航：首页 / 推荐 / 发现 / 榜单 / 我的，右侧 搜索 / 设置 / 手机遥控。
- 大海报：同封面模糊铺底 + 剧名、热度、集数、题材、简介 + 完整竖海报（不裁切）。
- 焦点停在一部剧 1.2 秒后，海报位置**静音播放第 1 集预告**；横屏 / 竖屏剧自动切换画框比例。
- 继续观看（带进度）、我的追剧、今日热播 Top 10、为你推荐、新剧上线、口碑必看、漫剧、真人剧、AI 剧、西饭、河马……每行最后都有「更多」。

**播放**
- 左右：快退 / 快进（只出进度条）；上下：上一集 / 下一集（「推荐」里是换剧）。
- OK：暂停 / 继续；**按住 OK 2 秒 = 2 倍速**，再按住一次取消。
- 菜单键：呼出右侧玻璃菜单（选集 / 倍速 / 弹幕 / 收藏 / 返回），5 秒无操作自动收起。
- 返回键：先收起菜单，再按回首页。
- 竖屏剧两侧**环境光**（取画面颜色柔光铺满黑边），可调 亮 / 中 / 暗 / 关。
- 弹幕来自剧集真实评论：开关、速度、字号、透明度可调。
- Media3 硬件解码 H.265，最高 1080P。

**手机遥控**（无需安装 App，扫码即用）
- 遥控器面板：方向键（按住连发）、OK（按住 2 秒倍速）、返回、首页、菜单、播放 / 暂停。
- **音量**：静音 / 减 / 加，直接调电视音量。
- 电视上弹出的任何弹窗（退出确认、选集、设置项）都能用手机操作。
- 在手机上选剧、看详情、点播到电视；查看正在播放、进度、选集。
- 手机设置页可直接改电视的设置（画质、弹幕、环境光、首页预告、休息时段……）。

**其它**
- 搜索：红果 + 西饭 + 河马三源合并；右上角二维码扫码后**手机打字、电视同步**。
- 自动检测更新、一键下载安装（断点续传 + SHA-256 校验）。
- 收藏、观看进度与手机红果 App 同步。
- 久看提醒、整点报时、强制休息时段。
- 深色 / 浅色主题。

---

## 系统要求

| 项目 | 要求 |
| --- | --- |
| 系统版本 | Android 6.0（API 23）及以上 |
| 适用设备 | 智能电视、Android TV 盒子、投影仪 |
| 解码能力 | 需设备支持 H.265（HEVC）硬件解码 |
| 网络 | 手机遥控需要手机和电视在同一局域网 |

---

## 使用教程

### 1. 安装到电视

任选一种：

| 方式 | 步骤 |
| --- | --- |
| **U 盘** | 把 `guoduo-tv-<版本>.apk` 拷进 U 盘 → 插电视 → 用电视自带的「文件管理 / 媒体中心」打开安装。 |
| **手机 GuoDuo** | iPhone 上打开 GuoDuo →「我的 → 设置 → 安装到电视」，按提示在同一 Wi-Fi 下推送安装。 |
| **电脑 ADB** | 电视打开「开发者选项 → ADB 调试」，电脑执行 `adb connect <电视IP>:5555`，再 `adb install -r guoduo-tv.apk`。 |

> 第一次安装时电视可能提示「安装未知应用 / 未经安全审核」，选「允许 / 继续安装」即可。

### 2. 登录

打开 GuoDuo，用手机红果短剧 App 扫电视屏幕上的二维码登录（也支持手机号验证码登录）。登录后收藏、观看进度与手机同步。

### 3. 遥控器怎么按

| 场景 | 按键 | 作用 |
| --- | --- | --- |
| 首页 | 上 / 下 | 逐行移动；第一行再按上 → 顶部导航 |
| 首页 | 左 / 右 | 在一行里选剧；拉到最后是「更多」 |
| 首页 | OK | 打开详情 |
| 首页 | 菜单 | 焦点跳到顶部导航 |
| 首页 | 返回 | 光标在剧集行 → 回顶部；已在顶部 → 弹出「退出 GuoDuo？」 |
| 播放中 | 左 / 右 | 快退 / 快进 |
| 播放中 | 上 / 下 | 上一集 / 下一集 |
| 播放中 | OK | 暂停 / 继续；按住 2 秒 2 倍速 |
| 播放中 | 菜单 | 右侧菜单（选集 / 倍速 / 弹幕 / 收藏 / 返回） |
| 播放中 | 返回 | 先收菜单，再按回首页 |

### 4. 手机遥控

1. 手机和电视连**同一个 Wi-Fi**。
2. 电视上点顶部「手机遥控」，或「设置 → 遥控 → 连接手机」，屏幕出现二维码。
3. 用手机相机 / 微信扫码，浏览器打开 GuoDuo 遥控页，点「同意并继续」。
4. 底部「遥控」页就是遥控器；「首页 / 榜单 / 分类」可以在手机上选剧，点播放直接在电视上播。

> 公共网络下建议在电视「设置 → 遥控」设一个遥控密码，或者关掉手机遥控。

### 5. 用手机输入搜索

电视上进「搜索」页，右上角有一个二维码 → 手机扫码 → 手机上打字，电视搜索框**同步显示**并出联想；手机上点搜索或点联想词，电视同步出结果。

### 6. 设置说明

| 分组 | 项目 | 说明 |
| --- | --- | --- |
| 播放 | 默认画质 | 1080P / 720P / 540P / 480P / 360P |
| | 环境光 | 竖屏剧两侧柔光：关闭 / 亮 / 中 / 暗 |
| | 首页预告 | 焦点停留时大海报自动播放预告 |
| | 自动连播 / 保持倍速 | |
| 弹幕 | 显示 / 速度 / 字号 / 透明度 | |
| 提醒 | 久看提醒、整点报时 | |
| 休息 | 强制休息、休息时段、提前预告 | 休息时段内不能使用 App 与手机遥控 |
| 遥控 | 手机遥控开关、遥控密码、连接手机 | |
| 外观 | 主题 | 深色 / 浅色 / 跟随时间 |
| 关于 | 检查更新、关于软件 | |

手机遥控页「我的 → 设置」里也能改上面这些（遥控密码除外，只能在电视上改）。

### 7. 检查更新

- 每次打开 GuoDuo 自动检查，有新版会弹出「发现新版本」，显示当前版本 → 新版本、大小和**更新内容**。
- 点「一键更新」：下载（有进度条）→ 校验 → 进入系统安装页 → 选「继续更新」→ 装好后点「打开」。
- **第一次更新**时电视会跳到「安装未知应用」，把 GuoDuo 的开关打开、按返回，会自动继续安装。
- 点「以后再说」本次不再提示；也可以在「设置 → 关于 → 检查更新」手动检查。

---

## 开发者指南

### 环境准备

| 依赖 | 版本 | macOS（Homebrew）示例 |
| --- | --- | --- |
| JDK | 17 或 21 | `brew install openjdk@21` |
| Android SDK | build-tools **35.0.0**、platforms **android-35** | `brew install --cask android-commandlinetools`，再 `sdkmanager "build-tools;35.0.0" "platforms;android-35"` |
| Python | 3.9+ | 系统自带即可 |
| adb | 任意 | `brew install android-platform-tools` |

不需要 Gradle / Android Studio：`build_local.py` 直接调用 aapt2 / javac / d8 / apksigner 出包，一次编译约 1～2 分钟。

### 编译

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
export ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools

# 调试包：用 Android 自带的 debug 签名
export LVGUO_KEYSTORE=~/.android/debug.keystore
export LVGUO_STORE_PASSWORD=android LVGUO_KEY_PASSWORD=android

export LVGUO_APPLICATION_ID=me.rrmm.guoduo.tv   # 包名
export LVGUO_APP_LABEL=GuoDuo                    # 桌面显示名
export LVGUO_VERSION_NAME=0.6.6 LVGUO_VERSION_CODE=95
export LVGUO_OUTPUT_NAMES=guoduo-tv.apk

python3 build_local.py          # → out/guoduo-tv.apk
```

这些也可以写进 `build.local.json`（已在 `.gitignore`，不会入库），键名见 `build_local.py` 里的 `setting()`。

> **签名注意**：调试包和正式包签名不同，不能互相覆盖安装。已经装了正式包的电视，要先卸载才能装调试包（会清掉登录）。正式签名 keystore 与口令**绝不入库**。

### 安装到电视调试

```bash
adb connect 192.168.x.x:5555
adb install -r out/guoduo-tv.apk
adb shell monkey -p me.rrmm.guoduo.tv -c android.intent.category.LEANBACK_LAUNCHER 1
adb logcat -s TVPlayback HeroPreview TVCompanion   # 播放 / 预告 / 手机遥控日志
adb exec-out screencap -p > shot.png                # 截图（电视熄屏时是黑图）
```

小米电视重启后会自动关闭 ADB，需要在「设置 → 安全 / 关于 → ADB 调试」重新打开；`adb install` 会走系统安装器界面，要在电视上按确认。

### 发布新版本

```bash
# 只打包已提交的代码；正式签名；上传安装包和更新清单；公网回读校验
scripts/release_tv.sh 0.6.7 96 "· 更新内容一
· 更新内容二"
```

做了什么：
1. 工作区有未提交改动直接拒绝（防止半成品进正式包）。
2. `git archive HEAD` 到临时目录，用正式 keystore（从 `~/.config/oneduo/guoduo-tv-signing.env` 读，不入库）出包。
3. `scripts/sync_tv_r2.py`：校验包名、拒绝 debug 签名 → 上传 `guoduo/tv/v<版本>/guoduo-tv-<版本>.apk` → 写 `guoduo/tv/latest.json` → 从公网地址下载回来核对 SHA-256。

电视端读 `latest.json`，`versionCode` 比本机大就弹更新，所以 **`versionCode` 必须递增**。

`latest.json` 格式：

```json
{
  "version": "0.6.6",
  "versionCode": 95,
  "url": "https://…/guoduo-tv-0.6.6.apk",
  "sha256": "…64 位十六进制…",
  "size": 5477030,
  "notes": "· 更新内容一\n· 更新内容二"
}
```

### 项目结构

```text
AndroidManifest.xml                 应用清单（包名 / 名称由编译变量注入）
build_local.py                      无 Gradle 出包脚本
scripts/release_tv.sh               一键正式发布
scripts/sync_tv_r2.py               上传安装包与更新清单
res/
  drawable-nodpi/app_icon.png       GuoDuo 图标（全应用统一用它）
  drawable-xhdpi/tv_banner.png      电视桌面横幅
  raw/companion.html                手机遥控网页（电视内置，扫码打开）
src/ink/pengfei/lvguo/
  App.java                          全局：当前 Activity、弹窗登记、设备名
  PlaybackHostActivity.java         播放器（推荐页内嵌 + 全屏共用）
  ui/RootActivity.java              主界面：顶部导航、页面切换、返回键逻辑
  ui/page/HomePage.java             首页：大海报、各行、更多
  ui/page/SearchPage.java           搜索：三源合并、扫码输入
  ui/page/SettingsPage.java         设置
  ui/widget/HeroBanner.java         首页大海报 + 预告播放
  ui/widget/AmbientLight.java       竖屏剧环境光
  ui/widget/GlassMenu.java          右侧玻璃菜单
  ui/widget/MoreCard.java           行尾「更多」
  ui/TrackedDialog.java             所有弹窗的基类（手机遥控可操作）
  net/Repo.java                     详情 / 播放地址（红果）
  net/Browse.java                   榜单 / 分区（红果）
  net/OtherSources.java             西饭 / 河马片源
  media/                            Media3 播放器、清晰度选择与解码策略
  remote/LocalService.java          局域网服务（8765）+ 手机遥控接口
  remote/Pairing.java               扫码页 / 二维码
  remote/TvSettings.java            手机端读写电视设置
  care/                             休息时段、久看提醒、整点报时
  update/                           自动检测更新、下载、安装
tv-playback-module/                 播放签名模块（Kotlin）
web/                                桌面网页版（Go，沿用上游）
docs/phone-remote-api.md            手机遥控 / 免扫码绑定接口文档
```

### 手机遥控接口

电视开着 GuoDuo 时会在局域网提供 HTTP 服务（默认 `8765`），并通过 mDNS 广播 `_guoduo._tcp`。常用接口：

| 接口 | 作用 |
| --- | --- |
| `GET /api/pair/info` | 电视名称、型号、版本（公开） |
| `POST /api/pair/bind` | 绑定，返回长期令牌（手机版免扫码用） |
| `POST /api/remote/key` | 按键：`up/down/left/right/ok/back/menu/home/playpause/vol_up/vol_down/mute` |
| `POST /api/remote/input` | 把文字同步到电视搜索框（`submit:true` 执行搜索） |
| `GET /api/status` | 正在播放的剧、集数、进度 |

完整说明见 [docs/phone-remote-api.md](docs/phone-remote-api.md)。

---

## 常见问题

**扫码后手机打不开遥控页？**
手机和电视要连同一个 Wi-Fi（访客网络 / AP 隔离会挡住）；电视「设置 → 遥控」里手机遥控要开着。

**首页预告不播 / 播一下就没了？**
多数电视只有一路硬件解码。GuoDuo 离开「推荐」时会让出解码器给预告；如果你的电视仍然冲突，在设置里关掉「首页预告」。

**更新时提示「安装未知应用」？**
第一次更新需要允许 GuoDuo 安装应用，打开开关后按返回即可自动继续，只需一次。

**装完更新没有自动打开？**
Android 14 起系统禁止应用在后台自己启动，请在系统「安装成功」页点「打开」。

**西饭 / 河马的剧为什么集数比原站少？**
只列出可以免费观看的集；需要付费解锁的集不会出现。

---

## 致谢与协议

- 基于 [Amor5207/lvguo-tv（绿果TV）](https://github.com/Amor5207/lvguo-tv) 修改。
- 感谢 [aston314/hongguo-tv](https://github.com/aston314/hongguo-tv)（请求签名与手机号登录参考）、[N3urda/hongguoTV](https://github.com/N3urda/hongguoTV)（播放 V5 签名参考）。
- 第三方组件与许可证见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 与 [third_party/](third_party/)。

**使用声明**：本项目仅供个人学习与研究，与红果短剧、西饭、河马及其关联公司无关，未获任何授权或背书。项目不提供、不存储、不分发任何视频内容，所有内容版权归原权利人所有。登录凭证仅由使用者本地持有，可随时退出或清除。

**开源协议**：[GNU General Public License v3.0](LICENSE)。
