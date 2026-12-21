# OHealthBridge · MiUMS

**MiUMS —— 为跨厂商设备互联量身定制的 UMS 实现。**

MiUMS 是 OHealthBridge 自研的跨厂商 UMS 实现，面向非 ColorOS 手机与 OPPO / 一加手表之间的互联场景。它不是对完整 OPPO 智慧建议服务的移植，也不是单纯的通知转换工具，而是针对跨厂商环境重新设计的业务决策、实例管理、模板供给和数据订阅体系。

MiUMS 内置于 OHealthBridge，负责承担原生流体云所需的 UMS 业务职责，并复用 OPPO 健康现有的 Seedling SDK 和手表通信链路，无需额外安装 OPPO 智慧建议服务。`miums` 分支同时保留 OHealthBridge 原有的手机联动功能。

> 版本以 [AndroidManifest.xml](AndroidManifest.xml) 为准。原生 Seedling 尚处实验阶段。`2.100.26`（versionCode 180）已完成构建、正式签名校验及 456 项 JVM 检查（见 [CHANGELOG](CHANGELOG.md)），尚未完成该版本的实机回归。

OPPO 健康把手表联动能力绑在 ColorOS 私有接口上。换到小米 HyperOS、荣耀 MagicOS、三星 One UI 或原生 Android 后（目前仅在小米手机上，搭配 OPPO Watch X3 实测通过），手表收不到手机的勿扰变化，手机闹钟也不会在手表上响。本模块通过 LSPosed 在运行时补齐这些能力——不修改 OPPO 健康。

| | |
|---|---|
| 运行方式 | [LSPosed](https://github.com/LSPosed/LSPosed) 或兼容的现代 libxposed 框架，按功能勾选所需作用域 |
| 目标应用 | OPPO 健康 `com.heytap.health` 6.7.x – 6.9.x、6.10.15、6.11.10 |
| 系统要求 | Android 8.0+，已 Root |
| 原生 Seedling 实验环境 | 小米 HyperOS、OPPO 健康 6.11.10；高德直连消息要求 Android 14+ |
| 下载 | [GitHub Releases](https://github.com/18wake/OHealthBridge/releases)（请确认是否为 MiUMS 测试版本，普通 Release 不代表包含本分支功能） |

## MiUMS：跨厂商 UMS 与原生流体云

MiUMS 自主管理业务与数据生命周期，将适配后的业务数据交给 OPPO 健康的 Seedling 引擎。与旧版直接生成兼容卡片的方式不同，MiUMS 为每次高德导航建立持续的业务实例，并通过订阅机制完成模板供给、同卡更新与撤销。高德导航是 MiUMS 当前接入的首个原生业务，不代表其架构仅限于导航。

| 场景 | 实现方式 | 展示内容 |
| --- | --- | --- |
| 高德驾车 | Standard | 转向提示、距离、导航进度与汽车图标 |
| 高德步行 / 骑行 | Standard | 转向提示、距离、进度与对应出行图标 |
| 高德公交 / 地铁 | Lite 原生公共交通组件 | 线路、站点、当前站及步行换乘阶段 |
| 高德打车 | 兼容卡 | 沿用已有打车行程路径 |

原生引擎使用模块自建的 Standard 导航页面及适配的 Lite 公共交通模板，不保证与 ColorOS 原版页面的视觉完全一致。具体内容取决于高德提供的数据和手表固件。

### 核心特性

- **原生引擎**：高德步行、骑行和驾车使用 Standard，公交与地铁使用 Lite，并复用健康现有的渲染与发送能力。
- **业务实例订阅**：同一导航会话持续更新同一卡片；订阅账本管理投递、确认、重试、租约及重连。
- **实时消息优先**：优先使用高德行程消息及本地驾车引导，缺少有效导航信息时使用超级岛候选。
- **静默更新**：新行程首帧请求提醒，后续普通更新原地刷新，避免频繁震动；结束或切换场景时撤销旧卡。
- **异常恢复**：模块进程暂时不可达时，健康进程保留本地快照，对已登记通道进行有限降级投递；恢复后重新同步订阅状态。公共交通无有效更新 90 秒后自动撤卡。
- **旧卡清理**：抑制已由原生路径接管的重复通知，并在手表通信链路就绪后清理历史残留卡片。

### 开启原生模式

1. 安装本分支构建的 OHealthBridge APK，确保使用兼容的 Root / LSPosed 环境，并已配对 OPPO / 一加手表。
2. 在 LSPosed 中启用 OHealthBridge，作用域勾选「OPPO 健康」和「高德地图」。若安装过早期独立 message 测试探针，请先停用。
3. 打开 OHealthBridge，开启模块总开关和「原生 Seedling 引擎（实验）」，保存设置。
4. 重新启动 OPPO 健康与高德地图，发起一次导航，观察手表卡片是否正常出现、更新和退出。

原生模式默认关闭，与「多应用流体云」开关相互独立。开启原生模式时优先走 MiUMS；若需要恢复原有多应用兼容卡路径，可关闭原生模式、开启多应用流体云，保存后重启两个应用。不要将原生模式理解为全部应用均已接入原生引擎。

### 架构概览

```text
高德行程消息 / 本地引导 / 超级岛备用数据
                    │
         导航数据解析 + 会话管理
                    │
      MiUMS（跨厂商 UMS）
   业务决策 · 实例管理 · 模板供给
       订阅账本 · 投递状态
                    │
     OPPO 健康 Seedling SDK
    (Standard / Lite + UPK)
                    │
       健康原有手表通信链路
                    │
              OPPO / 一加手表
```

MiUMS 是业务及订阅状态的管理方，通过模块内的 Provider 向 OPPO 健康提供业务决策、实例快照和模板资源；健康进程则负责原生通道执行、数据确认和实际手表投递。订阅账本采用通用结构，为后续扩展其他业务预留基础，目前仅高德导航已注册为原生业务。

### 兼容性与验证状态

早期 2.100.x 在小米 17 Pro Max、HyperOS、Android 17、OPPO 健康 6.11.10、高德地图 17.03.0.2008 与 OPPO Watch X3 环境中进行了分阶段验证。历史测试确认高德导航同卡更新，公交 Lite 首帧和更新、原生交通卡发送、Standard/Lite 切换及历史卡清理链路；部分结果来自合成场景或发送日志，并不等同于真实路线下所有手表界面均已验证。

最新集成版 2.100.26 的实机回归、真实公交地铁路线的完整视觉与持续更新、长时间稳定性、独立红绿灯及车道图形显示、其他健康版本和其他 ROM / 手表组合均待进一步确认。实际效果以设备测试为准。

## 基础功能

- **勿扰同步（双向）**
  - 手机开启勿扰 → 手表数秒内跟随
  - 手表开启勿扰 → 手机跟随（需授权勿扰访问或开启 Root 兜底）
- **闹钟同步**
  - 手机闹钟响铃 → 手表同步响铃
  - 手表上关闭 / 贪睡 → 手机闹钟同步停止 / 贪睡
  - 默认按 `notification.category == alarm` 识别，兼容所有闹钟应用；也可切换为包名白名单
- **手表相机（远程取景与控制）**
  - 在手表上查看小米相机取景、拍照，并可重新打开或退出
  - 需在 LSPosed 作用域同时勾选「OPPO 健康」与「相机」
- **手机充满电提醒**
  - 手机充满且保持充电时，向手表发送「手机电量已充满」
  - 每轮充电提醒一次，发送失败最多重试 2 分钟
- **融合设备中心手表卡（小米设备）**
  - 在小米「融合设备中心」的健康类目显示 OPPO 手表卡片，实时同步真实电量与连接状态（断连超时自动隐藏），并支持卡片内「查找手表」双向控制
  - 需在 LSPosed 作用域同时勾选「OPPO 健康」与「小米互联服务（`com.milink.service`）」
- **流体云适配**
  - 小米超级岛转发为 OPPO 的流体云，取餐码/奶茶支持胶囊/球态/大卡三态与商品大图分片展示
  - 对高德地图非超级岛部分适配
- **手表媒体控制黑名单解除**
  - 使得 B 站等应用可以在手表控制播放、切换、暂停
- **入睡自动鼾声监测（实验）**
  - 默认关闭；手表开启睡眠模式或上报入睡状态时自动启动 OPPO 健康手机鼾声监测，退出睡眠模式时自动停止，独立于手机勿扰同步
  - 在 LSPosed 作用域额外勾选「系统框架（`system` / `android`）」并重启后可实现后台静默直启，无需拉起页面；未勾选时自动回退为前台桥接启动
## 安装

1. 安装 APK，在 LSPosed 中启用模块并勾选「OPPO 健康」
2. 重启手机，或强停后重新打开 OPPO 健康
3. 打开 OHealthBridge → **勿扰权限 → 授权勿扰访问**（需 Root，仅需一次）
4. 系统设置 → 特殊应用权限 → **通知使用权** → 授予 **OPPO 健康**
5. 断开重连一次手表蓝牙，使联动能力重新上报
6. 建议将 OPPO 健康设为自启动、电池无限制，避免后台被杀

在小米 HyperOS 上使用 OPPO 健康 6.11.10 和已启用的 OHealthBridge v2.45 时，可以在 **OPPO 健康 → 设备 → 更多功能 → 手机闹钟提醒** 直接开关闹钟同步。健康页的开关立即生效，与 OHealthBridge 的「闹钟同步」共用设置。其他受支持的组合可在 OHealthBridge 中管理同步。

## 测试

- **MiUMS 导航**：分别启动驾车、步行、骑行和公交地铁导航，检查首卡、同卡更新、退出撤卡；再检查断连重连及切换出行方式后的旧卡清理。实际视觉以手表屏幕为准。
- **勿扰**：手机下拉开勿扰 → 看手表是否跟随；手表上开勿扰 → 看手机是否跟随
- **闹钟**：手机定一个 1 分钟后的闹钟 → 响铃时看手表是否同步；在手表上点关闭或贪睡验证回控

## 排查

打开 OHealthBridge → **状态 → 运行状态**，可查看模块加载、各功能挂载与最近事件。

- 无任何记录 → 检查 LSPosed 作用域是否包含 OPPO 健康，重启 OPPO 健康后再试
- 勿扰授权失败 → 保持 **Root 兜底** 开关开启即可
- 手表不响铃 → 检查 OPPO 健康通知使用权、手表连接状态

日志：

```
adb logcat -s OHealthBridge
```

## 构建

免 Gradle，Windows + JDK 17 + Android SDK（platform-34 / build-tools 36.0.0，请设置 `ANDROID_HOME`）：

```bash
git clone -b miums https://github.com/18wake/OHealthBridge.git
cd OHealthBridge
bash build.sh
```

构建必须使用与正式 Release APK 一致的现有签名证书。脚本会从官方 Release 获取公开证书指纹并查找本地签名文件；也可通过 `OHEALTH_RELEASE_APK` 或维护者确认的 `OHEALTH_RELEASE_CERT_SHA256` 指定可信基准。若自动查找失败，通过本地环境配置 `OHEALTH_KEYSTORE`、`OHEALTH_KEY_ALIAS`、`OHEALTH_KS_PASS` 和（如需要）`OHEALTH_KEY_PASS`。缺少匹配密钥或签名验证失败时停止构建，不会自动创建新证书。签名文件与密码不得提交或上传到仓库。

### GitHub Actions 手动签名

在 Settings → Secrets and variables → Actions → Repository secrets 中保存以下配置。

| Secret | 用途 |
| --- | --- |
| `OHEALTH_KEYSTORE_BASE64` | 必填，完整签名库文件的 Base64 文本 |
| `OHEALTH_KS_PASS` | 必填，签名库密码 |
| `OHEALTH_KEY_ALIAS` | 仅有一个私钥条目时可省略，多个时须指定别名 |
| `OHEALTH_KEY_PASS` | 私钥密码与签名库密码不同时填写 |

进入 Actions → Build signed APK → Run workflow，选择 `main`。工作流先编译，再在签名步骤还原临时签名库并在退出时清理。它会核对最新正式 Release 的签名证书、产物包名和版本。校验通过后，可从该次运行的 Artifacts 下载 APK，保留 7 天。该流程不会自动发布 Release。

仅在确认源码和工作流可信后运行。不要提交签名库、Base64 文本或密码。


1. 打开 [Actions → Build signed APK](https://github.com/18wake/OHealthBridge/actions/workflows/signed-apk.yml)，点击 **Run workflow**。
2. 在 **Use workflow from** 选择 `miums`，再点击绿色 **Run workflow**。选择 `main` 会构建主分支版本。
3. 构建成功后，在该次运行的 **Artifacts** 下载 `OHealthBridge-miums-…`，解压后即可取得 APK。产物保留 7 天，不自动发布 Release。

两个分支共用仓库的 Actions Secrets。必填项为 `OHEALTH_KEYSTORE_BASE64` 和 `OHEALTH_KS_PASS`。多个私钥条目时指定 `OHEALTH_KEY_ALIAS`，私钥密码不同时再填 `OHEALTH_KEY_PASS`。

工作流先检查 APK 中的 MiUMS 模板和导航图标，再在签名步骤还原临时签名库，核对正式 Release 证书及产物包名和版本。校验失败时停止上传。

## 多应用流体云（兼容模式）

关闭「原生 Seedling 引擎（实验）」后，在 OPPO 健康 6.11.10 上，进入 OHealthBridge 打开「多应用流体云」并保存，再重新打开 OPPO 健康及相关应用。可将受支持应用的实时通知转为手表流体云卡片，覆盖高德地图、百度地图、公交地铁、打车、外卖快递、取餐取件及铁路航班行程。卡片内容取决于手机通知提供的信息，显示样式取决于手表固件。公交地铁与打车卡片在导航结束或页面销毁时会自动从手表撤下。

多应用流体云的焦点通知解析和卡片模板集成自 **酷安@无尽世界的尽头** 的 [OHealth Fluid Unlock](https://github.com/edgeofendlessworld/ohealth-fluid-unlock/tree/f6381b5b3de891f909288c31cefa3282e9b9a9d5)，原项目的 [MIT 许可证](META-INF/OHealthFluidUnlock-LICENSE.txt) 随源码和 APK 保留。

## 手表相机（远程取景与控制）

小米相机的手表远程取景和控制功能集成自 **酷安@无尽世界的尽头** 的 [MiCamOppoWatchBridge](https://github.com/edgeofendlessworld/MiCamOppoWatchBridge)，基于提交 `4c065796056533bc1a51aadac067ca1cc8ce34fc` 适配。使用时需在 LSPosed 作用域中同时勾选「OPPO 健康」与「相机」，并重启对应应用。已在小米 17 Pro Max 上验证取景、拍照、重新打开与退出。

该上游仓库未附开源许可证，其代码保留作者来源；已获作者同意随本项目再分发，本项目的 MIT 许可证不覆盖这部分上游代码。

## 手机充满电提醒

模块检测到手机从未满电充到 100% 后，等待 3 秒复查。手机仍接电、电量仍为 100%，且系统显示正在充电或已充满时，才通过 OPPO 健康向手表发送「手机电量已充满」。同一轮充电只提醒一次，拔电持续 10 秒后复位。健康进程启动或重新接电时已经满电，会跳过这次提醒。

发送失败后依次间隔 2 秒、5 秒、10 秒重试，之后每 10 秒重试。蓝牙重新连接时会提前复查。拔电立即停止重试，距首次检测到满电超过 2 分钟也会停止，避免手表很久以后才收到旧提醒。

## 融合设备中心手表卡与取餐码三态

- **融合设备中心手表卡**：整合自 **酷安@无心者眠** 的 `WatchBridge` 方案，使用 DexKit 按方法签名、字符串与调用图动态定位 `com.heytap.health` 与 `com.milink.service` 内部逻辑，在小米「融合设备中心」的健康类目实时展示已连接 OPPO 手表的真实电量与型号（断连超时自动撤卡），并支持卡片内「查找手表」响铃/停止控制。使用时需在 LSPosed 作用域勾选「OPPO 健康」与「小米互联服务（`com.milink.service`）」。
- **取餐码流体云三态**：同样整合自 **酷安@无心者眠** 的 `WatchBridge` 方案，支持小爱记忆（`com.miui.voiceassist`）及主流茶饮/餐饮取餐码在手表端呈胶囊、球态、大卡三态展示，支持品牌 Logo（`A0`/`D1`）、`D19` 大尺寸 WebP 商品实拍图分片下发及像素级防去重。

## 贡献者

本项目在以下上游作品的基础上合入功能，感谢作者：

- [@edgeofendlessworld](https://github.com/edgeofendlessworld)（酷安@无尽世界的尽头）—— [OHealth Fluid Unlock](https://github.com/edgeofendlessworld/ohealth-fluid-unlock)（多应用流体云的补全）、[MiCamOppoWatchBridge](https://github.com/edgeofendlessworld/MiCamOppoWatchBridge)（手表相机）、[OppoHealthNoMusicBlacklist](https://github.com/edgeofendlessworld/OppoHealthNoMusicBlacklist)（音乐控制兼容）
- **酷安@无心者眠**（`WatchBridge`）—— 取餐码三态流体云（含 `D19` WebP 商品大图分片与防去重）及小米融合设备中心手表卡（电量同步与查找手表）
- **酷安@uncon**（[@YumeSemi](https://github.com/YumeSemi)）—— 步数与消耗 24 小时分时柱状图恢复（[PR #13](https://github.com/18wake/OHealthBridge/pull/13)）
- [@V0idream](https://github.com/V0idream) —— [AutoSnoreOnSleep](https://github.com/V0idream/AutoSnoreOnSleep)（入睡自动启动手机鼾声监测思路与实现参考）

第三方依赖：[DexKit](https://github.com/LuckyPray/DexKit)（LGPL-3.0）、[FlatBuffers](https://github.com/google/flatbuffers)（Apache-2.0）。

## 音乐控制兼容

音乐控制兼容功能参考 [OppoHealthNoMusicBlacklist](https://github.com/edgeofendlessworld/OppoHealthNoMusicBlacklist)，解除音乐应用黑名单，并为缺少标题的媒体补充应用名称。模块使用 [DexKit 2.0.2](https://github.com/LuckyPray/DexKit) 动态定位 OPPO 健康中的处理方法，在目标 APK 更新后重新扫描。DexKit 采用 [LGPL-3.0](META-INF/DexKit-LICENSE.txt)，其依赖 FlatBuffers 采用 [Apache-2.0](META-INF/FlatBuffers-LICENSE.txt)。

## 开发文档

- [CHANGELOG.md](CHANGELOG.md)：版本变更、验证记录及当前集成状态。
- [MiUMS 与原生 Seedling 实现](tests/miums/VIRTUAL_UMS.md)：架构、数据源、引擎选择及验证边界。
- [UMS 订阅协议](tests/miums/UMS_SUBSCRIPTIONS.md)：实例订阅、代次、确认、重试与恢复。
- [历史实验记录](tests/miums/README.md)：原生引擎从初始化到手表投递的分轮实验。
- [AGENTS.md](AGENTS.md)：贡献、版本迭代、构建和签名规范。

## 已知限制

- “手表 → 手机”方向的勿扰写入依赖勿扰访问授权（Root 授予）或 Root 兜底；“手机 → 手表”方向无需任何权限
- 个别 ROM 可能拒绝 `cmd notification allow_dnd`，此时使用 Root 兜底
- 锁屏步数小部件不在实现范围内

## 免责声明

本模块仅供个人学习与研究，通过运行时 Hook 增强自有设备的互联互通能力，不修改、不分发 OPPO 健康应用本身。使用产生的一切后果由使用者自行承担。

## 许可

本项目自有代码采用 [MIT](LICENSE) 许可。第三方代码、Seedling SDK 插件与 UPK 资源的权利归各自权利人所有，不应将本项目的 MIT 许可视为对第三方资产的额外授权。

