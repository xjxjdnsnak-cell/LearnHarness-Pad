# Learn Harness Pad 0.17 无线直连

## 使用

电脑插件和平板都需升级到 0.17，沿用原配对和现有服务。保持平板 App 在前台，在电脑题目上点「手写」或进入项目笔记。两端通过原有 TCP 443 服务交换加密的 WebRTC 会话描述和 ICE 候选地址。使用 Cloudflare 公共 STUN（stun.cloudflare.com，UDP 3478）发现公网映射，STUN 服务可见请求来源地址。应用不占用安卓 VPN 接口。

两端仅通过可靠有序的 WebRTC 数据通道传输题目、笔迹、笔记及其他学习内容。通道验证成功后关闭信令连接。电脑显示本地、IPv6 或 UDP 直连，毫秒数是应用层探测往返时间，不能等同于每笔的显示延迟。无线帧分片后发送，在接收端重组并验证。信令和数据使用不同的认证上下文。

未配置 TURN，也没有旧版无线数据中继回退。初次连接和重新协商都需要信令服务可达。阻断 UDP、热点隔离或部分 NAT 组合可能导致无法直连。保持侧栏打开可自动重试，也可手动「切换到 USB」。平板偏好设置可暂停直连或解除配对。无需在云端安装 STUN、开放新端口或修改原有服务。

无线书写时，平板立即发送落笔位置，随后约每 16 毫秒发送一批坐标。电脑临时显示正在写的线条，抬笔后替换为完整笔画。撤销、恢复和擦除会主动发送变更。几何工具在确定图形后同步。每次切题、重连或切换传输方式都会重新订阅。电脑定期检查题目和笔迹版本，遇到消息丢失会重新请求完整预览。旧版客户端和 USB 保留原有同步方式。

预览仅近似显示笔形。提交前会按题号向平板重新读取原生 PNG，保留压感效果。未抬笔、未保存、断线或题号不一致时会阻止读取。掉线可继续在平板书写，重新连接后会校验题号，必要时补发整页。明确退出联动后，提交仅包含电脑端输入。

## 构建

在仓库根目录安装锁文件对应的 npm 依赖。Windows x64 再执行 `npm ci --prefix pad/desktop --ignore-scripts` 和 `node pad/desktop/build-plugin.mjs`。部署时复制整个插件目录，包含原生 node_datachannel.node 和许可文件。安卓包用 `pad/gradlew.bat -p pad :app:assembleDebug :app:testDebugUnitTest` 构建。USB 联动及首次配对依赖可使用 run-as 的调试包。

在本目录运行 `go test ./...` 和 `go vet ./...`。针对 Linux x86-64，使用 `GOOS=linux GOARCH=amd64 CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /tmp/relay .`。服务仅面向一台电脑与一台平板，不同设备使用相同角色凭证会互相顶替。

## 首次部署与换证

1. 使用装有 cryptography 的本地 Python，执行 `python provision.py <公网IPv4> <全新私有目录>`。证书有效期 730 天。到期前、公网地址变化或设备丢失后重新生成并替换两端配置。切勿把任何配对文件提交到 Git、放进分发包或写入日志。
2. 服务器的 /opt/lhpad 放置 relay、lhpad.service、server.crt、server.key、pair.env。私钥与环境文件仅允许 root 读取，服务通过 systemd 加载凭据。仅在 TCP 443 空闲时部署，用 `systemctl enable --now /opt/lhpad/lhpad.service` 启用。安全组只需为中继新增 IPv4 TCP 443 入站。无需修改已有 VPN、SSH 或其他服务。更新前单独备份本服务的配置和二进制。
3. 把 desktop.json 保存为插件私有 data 目录内的 wireless.json。把 pad.json 经已授权 USB 的 adb shell run-as local.learnharness.pad 写入应用私有 files/wireless.json，文件权限 0600。重新启动两端应用。两份 JSON 都包含端到端加密密钥，分别留在设备本地，不上传服务器。备份须加密保存。
4. 客户端验证中继证书和 IP 地址。服务只保存角色令牌的摘要、TLS 证书及私钥。两端使用 AES-256-GCM 保护业务消息，使用不同方向标识、随机 IV、会话标识、递增序号及请求 ID。服务可见在线状态和流量大小，不持久化题目与手写内容。平板「解除无线配对」会移除本机凭据。要使已复制的旧凭据失效，需轮换服务凭据并重新配对。
5. 在仓库根目录执行 `node --import tsx --test --test-concurrency=1 pad/desktop/*.test.mjs`。实机测试须单独设置 PAD_USB_TEST=1 和 PAD_RELAY_TEST 为已安装插件的根目录。后者保留旧变量名，当前检查的是直连路径、往返时间和重连前后原图一致性。无线测试要求 USB 测试专用题已有笔迹，会将 Pad 切到后台再回前台。测试不提交真实答案。

## 回滚

临时停用无线可在平板偏好设置关闭无线并在电脑点「切换到 USB」。完整回滚先执行 `sudo systemctl disable --now lhpad.service`，仅撤销本次添加的 TCP 443 安全组规则，保留其他规则。退出桌面程序后恢复旧版插件 dist 备份。平板端可继续使用新版的 USB 模式，无需卸载或清除数据。
