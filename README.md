# 声影 · PulsePlayer

Kotlin + Jetpack Compose + Media3(ExoPlayer) 写的安卓**视频播放器**：本机视频 + SMB + WebDAV 网络存储直连播放，纯黑画廊界面，竖屏优先。

> **v4.0（versionCode 27）**：界面层全量迁移 Jetpack Compose（首页 / 设置 / 主播放页 / 软解页），删除全部 XML 布局与 ViewBinding；业务逻辑（SMB / WebDAV / DLNA / FLV 转封装 / 缩略图）不变。此前 3.14–3.18 加入 libmpv 软解兜底、竖屏全屏浮层控制、应用内检查更新与多轮崩溃/滑动修复。

## 功能

### 浏览
- 本机视频按文件夹分类（MediaStore 扫描），「全部视频」置顶，面包屑返回
- 网络存储：SMB2/3（jcifs-ng，共享名留空自动枚举、域名登录、强制 SMB1 可选）与 WebDAV（PROPFIND 列目录、Basic 认证、HTTPS、忽略证书校验可选、404 自动探测常见路径）
- 首页继续播放 + 最近播放（本地与网络根目录都显示），搜索过滤，名称 / 时间 / 大小排序并持久化
- 视频缩略图：本地走系统媒体库；网络视频离屏抽帧 + 内存/磁盘两级缓存。远程抽帧只对安全容器（mp4/mkv 等）且只用软件解码器，FLV 等高危格式显示占位，避免原生解码崩溃

### 播放
- 硬解优先（Media3 + 系统 MediaCodec），网络文件按字节 Range 定位拖动，不用先下载
- **libmpv 软解兜底**：硬解不支持的编码/容器（如 VP6F、Sorenson、RMVB、HEVC 的 FLV）自动切软解页，功能与主播放页一致（列表 / 上下首 / 循环 / 字幕 / 音轨 / 比例 / 锁定 / 小窗 / AB / 睡眠 / 投屏入口）；本地与 SMB/WebDAV 均可
- **FLV 转封装 seek**：无关键帧索引的 FLV 在 DataSource 层实时转封装成从关键帧开始的新流，自建时间轴拖动定位（详见下方说明）
- 竖屏全屏：视频占满全屏居中不拉伸，控制浮层自动隐藏；全屏键点按切换沉浸式、长按旋转横竖屏
- 手势：单击控制栏、双击左右快进/快退、横拖定位、左/右竖拖亮度/音量、长按临时 2 倍速；手势锁定
- 播放列表、上下首、顺序 / 列表循环 / 单曲循环 / 随机、A-B 片段循环、0.25x–3.0x 倍速
- 内嵌音轨/字幕轨选择、外挂字幕（.srt/.ass）、画面比例（适应 / 裁剪 / 拉伸）、睡眠定时
- 断点续播、音频焦点与耳机拔出暂停、通知栏/锁屏控制、画中画、播放信息面板、音频输出指示
- **DLNA 投屏**：SSDP 发现 + SOAP 推送，SMB/WebDAV/本机文件经手机本地 HTTP 代理中转。⚠️ 投屏尚未在真机上验证（作者暂无可用设备联调），搜不到设备时可用投屏浮层里的「投屏自检」排查
- **应用内检查更新**：设置 → 关于手动检查；启动时每天最多静默检查一次（可关），有新版弹窗下载（浏览器打开 GitHub Release 的 APK）

### 设置与数据
- 服务器密码用 `EncryptedSharedPreferences` 加密存储，`allowBackup=false`
- 调试日志可查看/复制（含上次崩溃记录与原生崩溃面包屑），排查问题时附上日志最有效
- 允许明文 HTTP（局域网 WebDAV 多为 http）；忽略证书校验为可选项，默认关

## FLV 转封装 seek（原理简述）

多数直播录制 FLV 没有 `onMetaData.keyframes` 索引，Media3 拿不到时长、seek 一律回 0。本项目不重新编码，而是在 DataSource 层实时转封装：先用少量 Range 请求建「时间 ↔ 字节」索引，定位时在目标附近找关键帧，输出 `FLV 头 → 解码配置 tag → 从关键帧起的原始 tag（时间戳归零）`，播放器拿到一条完整可解码的新流；页面用自建时间轴绕开播放器 SeekMap。落点停在目标附近的关键帧（通常差几秒），不是逐帧精确；定位失败保持原位不跳回开头。设置里可切回原生模式。

## 技术栈

| 组件 | 版本 / 说明 |
| --- | --- |
| Kotlin | 2.2.10（AGP 9.1.1 内置） |
| Jetpack Compose | BOM 2025.10.00，Material 3 |
| Media3 (ExoPlayer) | 1.4.1 |
| libmpv | io.github.midasvo:libmpv 1.5.1（GPL-3.0-or-later，仅 arm64-v8a） |
| jcifs-ng | 2.1.10（SMB2/3） |
| OkHttp | 4.12.0（WebDAV） |
| compileSdk / minSdk / targetSdk | 37 / 26 / 34 |

minSdk 26 与仅 arm64-v8a 是 libmpv 软解兜底的代价。

## 构建与发布

- 本地构建：`./gradlew assembleRelease`（无签名密钥时回退 debug 签名，不可覆盖正式版）
- CI：`.github/workflows/build.yml`，**手动触发**（workflow_dispatch）或推 `v*` tag；构建后用 apksigner 校验固定签名指纹，不符拒绝发布；APK 发布到 GitHub Release（`v<版本>-build<run>`）
- 固定签名：`ci-keystore.p12.b64` 为密码加密的 PKCS12，密码只放 GitHub Secrets（`CI_KEYSTORE_PASSWORD` / `CI_KEY_PASSWORD`，alias `pulseplayer`）；证书 SHA-256 指纹 `3E:E5:EE:51:EB:AD:8D:44:C8:2A:AD:D3:FF:3E:46:65:71:2D:DC:E7:92:FF:38:72:01:20:D3:11:00:1A:85:3B`
- v3.13 起固定签名（首次安装需卸载旧 debug 签名版），之后可覆盖升级

## 已知限制

- DLNA 投屏未真机验证（见上）；Google Cast 未接
- 后台 Service 播放未做：播放器在 Activity 内，锁屏/后台靠通知与画中画
- 网络缩略图需临时拉流抽帧，弱网/大目录较慢，设置里可关
- 服务器不支持 Range 时 FLV 定位精度下降，日志会提示

## 连不上时怎么排查

先长按服务器 → **测试连接**，会直接给出原因：

| 现象 | 处理 |
| --- | --- |
| 404 / 路径不存在 | 对齐端口+路径：群晖 WebDAV 是 5005/5006 根路径（无 `/dav`）；Nextcloud 是 `/remote.php/dav/files/用户名/`；Alist 是 `/dav`。404 会自动探测常见路径并提示切换 |
| HTTPS 证书校验失败 | NAS 自签名证书，编辑服务器打开「忽略证书校验」 |
| 401 认证失败 | 密码不对或开了两步验证，用应用专用密码 |
| 连不上 :445 | jcifs 只支持 445；SMB 服务没开或端口不对请改用 WebDAV |
| 找不到主机 | `.local` 主机名手机可能解析不了，地址填 IP |
| SMB 列共享失败 | 有些 NAS 禁止匿名枚举，手动填共享名（如 `homes`、`video`） |
| 老设备只开 SMB1 | 编辑服务器打开「强制 SMB1」 |
