# LearnHarness Pad

在安卓平板上用手写笔做题，电脑上的 LearnHarness 同步显示笔迹。你可以在平板上选答案、提交、阅读 AI 反馈，也可以圈选题干、公式和草稿继续追问。

[下载 V0.18.0](../../releases/tag/v0.18.0) · [连接与排障](pad/relay/README.md) · [许可证](LICENSE)

**V0.24 开发分支**　[讲解偏好与考试练习](pad/desktop/EXAM.md)。在电脑选择并核对试卷与教师习题，平板可按原卷顺序练习并回看每一道变式的依据。圈选追问延续本题的完整问答。此版需要同步更新 APK 和电脑插件。

**V0.23**　[在平板发起学习](pad/desktop/STUDY.md)。单独授权后，电脑保持唤醒并打开 LearnHarness CN 首页，即可从平板选课、开新课、续学或查看历史原稿。需要同时更新 APK 和电脑插件。上方链接提供较早的公开版本。

V0.19 起，跨网扫码需要两端都使用新版。电脑打开「手写 → 管理配对 → 跨网扫码」，新设备可从「扫码配对」进入。平板扫码并在电脑确认后优先同网连接，离开局域网时自动协商 IPv6 或 IPv4 UDP 直连。部分网络访问默认服务会超时，详见[信令服务与可达性检查](pad/relay/README.md)。

## 同一 Wi-Fi 或热点，扫码开始

准备 Android 10 或更高版本的平板和 Windows x64 电脑。电脑需安装支持社区插件的 LearnHarness，插件声明的最低宿主版本为 0.9.2。局域网联动无需公网、自建服务器、USB 调试或 VPN。

1. 平板安装 `LearnHarness-Pad-v0.18.0.apk` 并打开。只用本机手写和笔记时，无需连接电脑。
2. 电脑打开 LearnHarness 设置里的插件目录，解压 `usb-handwriting-0.18.0-windows-x64.zip`，确认文件位于 `usb-handwriting/dist/manifest.json`。升级只替换 `dist`，保留 `data`。
3. 在设置中允许社区插件，刷新插件列表并启用「平板手写」。社区插件能访问本机文件和网络，请只启用你信任的插件。
4. 电脑在会话中点「手写 → 扫码配对」。如果已有配对，点「管理配对」或「显示配对码」。二维码两分钟内有效，刷新后旧码失效。
5. 平板点「连接电脑 → 扫码配对」并允许相机权限，也可选「从图片识别」。确认两端的六位数字相同，再在电脑点「确认配对」。重新配对会替换原局域网设备。
6. 保持平板应用在前台。以后打开电脑「手写」或「项目笔记」即可自动重连。试写几笔，电脑可预览笔迹和提交原图。

网络需允许局域网 IPv4 设备互访。电脑地址变化后，平板通过 mDNS 重新发现。若 Windows 提示防火墙授权，只允许信任的专用网络。访客 Wi-Fi、热点隔离或禁用组播可能影响连接，可换网络或重新扫码。局域网断线只重试本地连接。

## 其他连接方式

- **USB** 安装 [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools) 并确保能执行 `adb`。平板开启 USB 调试，用数据线连接，只授权你信任的电脑。首次只连接一台安卓设备。已配对的电脑可点「切换到 USB」。
- **跨网** 保留 V0.17 WebRTC 直连，两端需手动切换。首次连接和重新协商需要[自建信令服务和成对配置](pad/relay/README.md)。公共 STUN 服务能看到请求来源地址。没有 TURN 或学习内容中继回退。

## 数据与隐私

局域网配对、笔迹传输和笔记同步可离线使用。AI 生成和批改仍取决于电脑端的模型配置，提交或追问会将相关内容发送给所选模型。两端都可能保存笔记副本。请勿分享配对二维码、`lan.json`、`wireless.json`、私钥或学习数据。

## 测试版说明

APK 采用独立的项目签名，保留 USB 联动所需的调试能力。请勿在未备份本地笔记的情况下卸载已有应用。自行编译的同包名 APK 若签名不同，无法直接覆盖安装。

下载后可用 PowerShell 的 `Get-FileHash -Algorithm SHA256` 对照发布页的 `SHA256SUMS.txt`。当前桌面预编译插件包含 Windows x64 原生模块。

## 从源码构建

使用 Node.js 22、npm、JDK 17 和 Android SDK 36。设置 `ANDROID_HOME`，在仓库根目录运行以下 PowerShell 命令。

```powershell
npm ci --ignore-scripts
npm ci --prefix pad/desktop --ignore-scripts
npm run build:plugin
npm test
.\pad\gradlew.bat -p pad :app:testDebugUnitTest :app:assembleDebug
```

- 桌面插件产物位于 `dist/pad/usb-handwriting`。将其中全部文件复制到插件目录的 `usb-handwriting/dist`。
- 平板安装包位于 `pad/app/build/outputs/apk/debug/app-debug.apk`。加上 `-PpadQa` 可生成包名带 `.qa` 的独立测试包。
- 默认测试会跳过 USB 和无线真机用例。运行条件见[实机测试说明](pad/relay/README.md)。

## 来源与许可

本仓库提供 [LearnHarness](https://github.com/amosblomqvist/learnharness) 的非官方平板配套应用、社区插件和可选信令服务。为独立构建和测试，附带宿主中所需的部分源码及适配代码。完整桌面应用需另行安装。

仓库代码按 [GNU AGPL v3](LICENSE) 发布。AndroidX Ink、ZXing、JourneyApps、multicast-dns、node-forge、qrcode、WebRTC、node-datachannel、ws、KaTeX、Marked、DOMPurify 等第三方依赖遵循各自的许可证。
