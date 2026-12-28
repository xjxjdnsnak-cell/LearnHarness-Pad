# V0.19 iroh 实验版

本分支适用于 ARM64 Android 平板和 Windows x64。实验版 APK 使用独立的 .iroh 包名，原版的草稿、笔记与配对不会自动导入。电脑沿用 usb-handwriting 插件。安装前退出桌面应用并备份插件的 dist，保留 data。

## 构建

按原项目步骤构建 APK 和电脑插件。默认通过 Maven 解析 computer.iroh:iroh-android:2.0.0。离线构建可将 IROHLAB 指向含 binding.jar（iroh 2.0.0 的 JVM 类）、iroh-android-2.0.0.aar 和 jna-5.17.0.aar 的本地目录。

电脑端需要额外准备独立运行时。将 CPython 3.12 x64 Windows 嵌入包解压到构建输出中与 backend.cjs 同级的 runtime 目录，保留默认的 python312._pth。使用本机 Python 3.12 x64 从插件构建输出目录执行以下命令。

```powershell
py -3.12 -m pip install --only-binary=:all: --target ./runtime iroh==2.0.0
./runtime/python.exe -c "import asyncio, iroh, zlib"
```

将包含 runtime 和 iroh_host.py 的构建输出放进插件 dist。请保留依赖许可证，勿将已配对的 data 目录打包。

## 连接

电脑打开「手写 → 管理配对（或扫码配对）→ iroh 实验扫码」。平板打开「连接电脑」，扫码后核对两端数字，在电脑确认。此模式可能使用公共中继转发加密内容，服务提供方可观察连接地址、流量与时间。二维码包含临时凭证，请勿分享。公共中继可达性及速度随网络变化。

后续保持平板在前台并打开电脑手写侧栏即可自动重连。电脑显示的毫秒数为往返时间。需要完全离线时可返回原连接方式并选择局域网配对。两端均可解除绑定。
