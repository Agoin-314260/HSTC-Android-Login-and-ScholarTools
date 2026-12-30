# Scholar Tools for Android

韩山师范学院（HSTC）校园网自动登录 + Panabit VPN 认证 + Scholar DNS 分流的免 root Android 客户端，纯 Java 无第三方依赖实现，单 APK 直接安装。

> 仅用于学习与个人正常上网使用，请遵守学校网络管理规定，合理使用网络资源。

> 电脑版（Windows）已发布：[Agoin-314260/HSTC-Campus-Login-and-ScholarTools](https://github.com/Agoin-314260/HSTC-Campus-Login-and-ScholarTools)（校园网登录 + VPN 认证 + 明暗外观 + 自启动方式可选 + 每 10 分钟完全静默检测、掉线自动重连）。

## 功能

- **校园网自动登录（Dr.COM）**：移植自 [HexBlank/HSTC-campus-login-android](https://github.com/HexBlank/HSTC-campus-login-android)，走 `hscas.hstc.edu.cn` CAS 统一认证 + Dr.COM eportal，请求显式绑定 WiFi 网络发出；打开 App 自动登录（已保存账号密码时）。
- **VPN 认证（Panabit 上网验证）**：按 `rz1.hstc.edu.cn` 页面 JS 还原的登录协议（`load_portal_conf` + `user_login`，密码 AES-ECB 加密），通过后 `doh.scholar.work` 等域名才不会被网关劫持。账号为学号、密码与校园网不同，界面输入框下方已标注获取方式：密码见智慧韩师通知「学术资源访问权限申请」，审批通过后在 scholar.edu.cn 点「忘记密码」设置。
- **VPN 分流**：基于 Android `VpnService` 的免 root DNS 分流，只接管发往虚拟 DNS `10.111.222.2` 的查询：
  - 清单内域名（Google 学术、GitHub、Wikipedia、HuggingFace 等）用 `https://doh.scholar.work/dns-query` 解析到 Scholar 中转节点 IP；
  - 非清单域名直连真实 IP，不代理、不转发流量；
  - 推送 / 即时通讯域名直走上游 DNS，避免首查 DoH 延迟；
  - DoH 只请求 1 次、超时 2.5s，失败 30s 内快速回退上游；DoH 与上游 DNS 请求强制绑定 WiFi 网络。
- **根证书**：内置 Scholar Root CA v1/v2（从原桌面工具提取），应用内一键导出到「下载」并给出安装教程；打开 App 自动检测是否已安装。
- **安全**：账号密码使用 Android Keystore AES-256-GCM 加密保存在本机，禁止备份；不收集、不上传任何数据。

## 界面

- 打开 App 自动登录校园网 + VPN 认证（不会自动开启 VPN）；
- 「开启 VPN / 关闭 VPN」手动控制；
- 根证书状态自动检测与安装教程弹窗；
- 底部与电脑版一致：赞赏码 +「赞赏支持 · GitHub 问题反馈」「开源地址」「免责声明 | 电脑版（Windows）」链接；
- 单屏卡片式布局，无需滑动。

## 目录结构

```
ScholarToolsMobile/
├── AndroidManifest.xml
├── build.ps1                     # 无 Gradle 构建脚本（aapt2 / javac / d8 / zipalign / apksigner）
├── assets/
│   ├── scholar_ca_v1.pem         # 根证书 v1
│   ├── scholar_ca_v2.pem         # 根证书 v2
│   └── reward_qr.png             # 底部赞赏码（与电脑版一致）
└── src/com/scholartools/mobile/
    ├── MainActivity.java         # 界面、证书检测与教程、自动登录调度
    ├── CampusLogin.java          # 校园网 Dr.COM CAS 登录
    ├── PanabitLogin.java         # VPN 认证（Panabit）登录
    ├── CampusCredentialStore.java# Keystore AES-GCM 账号密码存储
    ├── ScholarVpnService.java    # VpnService DNS 分流 + DoH
    └── DnsMessage.java           # DNS 报文解析/构造
```

## 构建

需要 JDK 17 与 Android SDK（platforms;android-34、build-tools;35.0.0）：

```powershell
$env:ANDROID_SDK_ROOT = "<Android SDK 路径>"
$env:JAVA_HOME = "<JDK 17 路径>"
powershell -ExecutionPolicy Bypass -File .\ScholarToolsMobile\build.ps1
```

输出 `ScholarToolsMobile.apk`。首次构建会自动生成本地签名密钥 `ScholarToolsMobile/scholar.keystore`（不入库）。

## 使用

1. 安装 APK，连接校园网 WiFi；
2. 填写学号、校园网密码、VPN 认证密码（两个密码不同；VPN 认证密码获取方式见输入框下方提示，或智慧韩师通知「学术资源访问权限申请」）；
3. 点「登录校园网」「登录 VPN 认证」，或直接保存后下次打开自动登录；
4. 首次使用点「安装证书 V1」，按弹窗教程到系统设置安装 CA 证书（返回 App 会自动检测为已安装）；
5. 点「开启 VPN」后即可访问 Google 学术等站点，不用时点「关闭 VPN」。

## 原理与说明

- 校园网认证与 Panabit 认证均为对网页登录协议的自动化：接口、参数、加密算法（CAS RSA / Panabit AES-ECB）与浏览器一致，账号密码仍由校方服务器校验。
- 登录请求显式绑定 WiFi 网络（`requestNetwork(WIFI)` + `bindProcessToNetwork` + `network.openConnection`），避免未认证 WiFi 默认走移动数据或同时开流量时走错网络。
- VPN 只做 DNS 层分流：非清单流量直连原网络，不是全局代理，也不转发数据流量。
- 由于 Android 7+ 普通 App 默认不信任用户 CA，根证书主要供浏览器（Chrome 等）访问中转节点；非 root 设备无法做到全系统生效。

## 相关链接

- 手机版仓库（Android）：https://github.com/Agoin-314260/HSTC-Android-Login-and-ScholarTools
- 电脑版仓库（Windows）：https://github.com/Agoin-314260/HSTC-Campus-Login-and-ScholarTools
- 韩山师范学院官网：https://www.hstc.edu.cn/
- 学术资源导航门户：https://scholar.edu.cn/
- ScholarTool 官方使用说明：https://scholartool.scholar.edu.cn/
- 校园网 Dr.COM 认证门户：http://rz.hstc.edu.cn/
- VPN 认证（Panabit）门户：http://rz1.hstc.edu.cn/
- CAS 统一认证：https://hscas.hstc.edu.cn/cas/login
- Scholar DoH 接口：https://doh.scholar.work/dns-query
- Android VpnService 文档：https://developer.android.com/reference/android/net/VpnService
- Android 网络绑定（bindProcessToNetwork / Network.bindSocket）：https://developer.android.com/reference/android/net/ConnectivityManager
- DNS-over-HTTPS JSON API（doh.scholar.work 使用的格式）：https://developers.google.com/speed/public-dns/docs/doh/json

## 致谢

- **[HexBlank/HSTC-campus-login-android](https://github.com/HexBlank/HSTC-campus-login-android)**：韩师校园网 CAS 统一认证 + Dr.COM eportal 登录流程与「请求绑定 WiFi 网络」的做法参考了该项目，电脑版与手机版均在此基础上扩展与重写。
- **原桌面端 Scholar Tools（scholartools.exe）**：本项目的起点，手机版的域名分流思路、清单域名、DoH 接口与内嵌根证书（Scholar Root CA v1/v2）均来自该工具，手机端为免 root 移植实现。
- **[ScholarTool 官方使用说明](https://scholartool.scholar.edu.cn/)**：根证书安装与基础使用流程参考。
- **开源组件**：电脑版使用 [CustomTkinter](https://github.com/TomSchimansky/CustomTkinter)、[PyInstaller](https://pyinstaller.org/)、[requests](https://requests.readthedocs.io/)、[pycryptodome](https://www.pycryptodome.org/)、[Pillow](https://python-pillow.org/)；手机版基于 Android 平台 `VpnService`、`ConnectivityManager` 网络绑定、`AndroidCAStore` 系统 CA 信任库实现，纯 Java 无第三方依赖。
- 感谢所有在真机上测试、反馈问题与建议的朋友。

## 免责声明

1. **仅限学习与个人正常使用**：本项目为个人学习网络编程与协议自动化（CAS / Dr.COM、Panabit、VpnService、DoH 等）而编写，仅供在遵守国家法律法规、学校校园网管理规定的前提下用于个人正常上网，**不得用于任何商业用途、非法用途或干扰校园网正常秩序的行为**。
2. **非学校官方项目**：本项目与韩山师范学院、校园网运营商及 Scholar 服务方均无任何关联，不代表任何官方立场；涉及的接口、域名、证书等均来自公开登录页面与官方客户端，若相关方要求，可随时停止分发或删除。
3. **账号与密码安全**：电脑版账号密码仅经 Windows DPAPI 加密（绑定本机当前 Windows 用户 + 附加熵）保存于本机注册表，手机版仅使用 Android Keystore AES-256-GCM 加密保存在本机并禁止备份；两端均不收集、不上传任何数据，不落盘凭证文件。请自行妥善保管账号密码，遵守学校关于校园网账号使用的规定，因账号外借、泄露、封禁等造成的后果由使用者自行承担。
4. **根证书提示（手机版）**：为访问中转节点，手机版需手动信任内置的 Scholar Root CA v1/v2。安装该证书后，访问相关中转站点时流量会经过中转节点，其证书持有者具备对相应流量进行解密的条件；请自行确认是否接受这一风险，重要站点只用 HTTPS 访问，不使用时建议在系统设置中移除该证书。
5. **服务可用性**：登录与分流依赖校园网认证网关（hscas CAS / 门户 rz.hstc.edu.cn）、VPN 认证网关（Panabit / rz1.hstc.edu.cn）、第三方 DoH 接口（doh.scholar.work）及中转节点，本项目不对其可用性、稳定性、时效性、准确性做任何承诺，认证协议、接口或校园网策略变更后可能随时失效。
6. **责任限制**：本软件按「现状」提供，不附带任何明示或暗示的担保。因使用或无法使用本软件造成的任何直接或间接损失（包括但不限于网络中断、账号异常、数据丢失、设备问题等），作者不承担任何责任。
7. **版权与致谢**：本项目包含参考开源项目、原桌面端工具与官方使用说明的内容，相关权利归各原作者所有；如涉及侵权，请联系删除。

**使用本项目即表示您已阅读并同意以上声明；否则请勿下载、安装或使用。**

## License

[MIT](LICENSE)
