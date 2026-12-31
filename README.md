# OHealthBridge

[![GitHub Stars](https://img.shields.io/github/stars/18wake/OHealthBridge?style=flat-square&logo=github&label=Stars&color=F59E0B)](https://github.com/18wake/OHealthBridge/stargazers)
[![GitHub Total Downloads](https://img.shields.io/github/downloads/18wake/OHealthBridge/total?style=flat-square&logo=github&label=Downloads&color=5B7CFA)](https://github.com/18wake/OHealthBridge/releases)
[![GitHub Latest Release](https://img.shields.io/github/v/release/18wake/OHealthBridge?style=flat-square&logo=github&label=Release&color=10B981)](https://github.com/18wake/OHealthBridge/releases/latest)

**`MiUMS` —— 自研跨厂商 UMS 实现，让非 ColorOS 手机完整驱动 OPPO / 一加手表流体云与跨端生态联动。**

OPPO 健康将手表联动与流体云能力深度绑定在 ColorOS 私有系统服务（智慧建议 / Pantanal UMS）上。切换到小米 HyperOS后，手表不仅会丢失勿扰同步、闹钟同步、媒体控制，也无法接收原生流体云实时卡片。

**OHealthBridge** 通过 LSPosed 在运行时无侵入地补齐这些跨端能力（不修改 OPPO 健康 APK），并在模块内部内置了**完全自研的跨厂商 UMS 实现 —— `MiUMS`**。

> **`MiUMS` 是什么？**
>
> `MiUMS` 不是对 OPPO 智慧建议 APK 的移植或搬运，也不是单纯的「通知转文本」壳工具。它是 OHealthBridge 面向XIAOMI跨厂商互联场景**自主设计并实现的轻量级 UMS（Unified Management Service）核心**：自主实现 UMS 协议端点、业务决策中心、多实例槽位路由、UPK 模板托管、权威订阅账本与全生命周期状态机，并直接复用 OPPO 健康原厂 Seedling SDK 与手表蓝牙通信链路——**无需安装任何 OPPO 智慧建议系统组件**。

| 项目 | 说明 |
| --- | --- |
| **运行方式** | [LSPosed](https://github.com/LSPosed/LSPosed) 或兼容的现代 `libxposed` API 102 框架，按需勾选作用域 |
| **目标应用** | OPPO 健康 `com.heytap.health` 6.7.x – 6.13.x（核心验证版本 6.11.10 / 6.13.2） |
| **系统要求** | Android 8.0+，已 Root；高德直连行程消息要求 Android 14+ |
| **当前版本** | 以 [AndroidManifest.xml](AndroidManifest.xml) 为准（`main` 为稳定主线，纯 MiUMS 架构演进见 [`experiment/only_miums`](https://github.com/18wake/OHealthBridge/tree/experiment/only_miums)） |
| **下载** | [GitHub Releases](https://github.com/18wake/OHealthBridge/releases) |

---

## 核心架构：`MiUMS` 跨厂商 UMS 与流体云全栈体系

OHealthBridge 的流体云架构采用清晰的分层解耦设计，将「数据源感知」「模板语义对齐」「跨厂商 UMS 状态机」「OPPO 健康宿主渲染与蓝牙投递」彻底分离：

```mermaid
flowchart TD
    subgraph L1["第一层 · 多源数据感知"]
        A1["HyperOS 超级岛 / 焦点通知<br/>(HyperOsFocusParser)"]
        A2["高德地图直连消息<br/>(AmapMessageSource / AmapSceneSource)"]
        A3["百度地图多形态 Hook<br/>(BaiduTransitHook / BaiduTransitBridge)"]
        A4["小爱记忆 / 负一屏代发通知<br/>(voiceassist / personalassistant)"]
    end

    subgraph L2["第二层 · 业务路由与双引擎模板层"]
        B1["官方已签名 WATCH Lite UPK<br/>(原厂签名原样保留)"]
        B2["自建 Standard UPK / NodeTree<br/>(ExpressPickup / Taobao / Compat)"]
        B3["MiumsCompatBridge & FluidTemplateRouter<br/>(语义映射 / access-code / 进度条 / 防去重)"]
    end

    subgraph L3["第三层 · 自研跨厂商 MiUMS 核心层"]
        C1["VirtualUmsProvider<br/>(decision / scenedecision / statictis / IntentProvider)"]
        C2["SeedlingBusinesses 注册表<br/>(按 ServiceId 管理多业务与多槽位并发)"]
        C3["UmsSubscriptionLedger 权威账本<br/>(代次 / 租约 / 送达确认 / 重连 / 孤儿卡清理)"]
        C4["Root + 独立 :ums 常驻保活<br/>(experiment/only_miums 演进)"]
    end

    subgraph L4["第四层 · OPPO 健康宿主适配与投递层"]
        D1["VirtualUmsBootstrap<br/>(跨 ROM 依赖补全 + Standard/Lite 桥接)"]
        D2["NativeSeedlingClient<br/>(本地热快照执行端 + 死信/重连队列)"]
        D3["NavigationTransport & SeedlingOutputModifier<br/>(字段放行 / 胶囊裁剪 / 震动控制 / 应用闸门)"]
    end

    W["OPPO / 一加手表<br/>(胶囊指示窗 · 球态 · 展开大卡)"]

    A1 --> B1
    A1 --> B2
    A1 --> B3
    A2 --> B2
    A3 --> B1
    A4 --> B2
    A4 --> B3

    B1 --> C1
    B2 --> C1
    B3 --> C1

    C1 --> C2
    C2 --> C3
    C4 -.-> C1

    C3 --> D2
    C1 --> D1
    D1 --> D3
    D2 --> D3
    D3 --> W
```

### 第一层：多源数据感知

- **HyperOS 超级岛 / 焦点通知（`HyperOsFocusParser`）**：解析 `miui.focus.param` / `miui.focus.param.custom` JSON、`miui.focus.pics` 图标 Bundle 与 `miui.focus.rv*` 超级岛 RemoteViews，提取标题、副标题、进度、主题色、品牌图标与大尺寸商品实拍图。
- **高德地图直连消息（`AmapMessageSource` / `AmapSceneSource`）**：在 Android 14+ 直接订阅高德主进程实时导航与行程事件，覆盖驾车、步行、骑行、公共交通与打车场景；无直连数据时平滑回退通知候选。
- **百度地图深度适配（`BaiduTransitHook` / `BaiduTransitBridge`）**：接管百度地图驾车、步行、骑行、公交地铁多站进度与打车状态。
- **代发焦点通知分拣**：精准识别小爱记忆（`com.miui.voiceassist`）与小米负一屏（`com.miui.personalassistant`）代发的取餐码、取件码与行程卡，过滤瞬态思考提示帧（`xiaoai_thinking`）。

### 第二层：业务路由与双引擎模板层

- **官方已签名 WATCH Lite UPK（原样保留签名）**：直接托管从手表/健康提取的官方已签名 Lite UPK，按 `pages/*.json` 严格对齐全部可见字段与资源路径，保留原厂 `META-INF/*.RSA` 签名。
- **自建 Standard 模板与节点树**：针对官方 Lite 无法满足或需要高度定制的场景（如快递取件码 4 槽位大码卡、高德自定义导航、通用 4 槽位兼容卡），在 `MiUMS` 内构建完整的 `EngineTreeNodeData` + `EngineRawData` 节点树。
- **语义对齐与视觉防护（`FluidTemplateRouter` / `MiumsCompatBridge` / `PickupCardHelper`）**：
  - 过滤手机端跳转噪点文案（如「点击查看详情」）；
  - 为 `access-code`（取件码 / 取餐码）强制执行胶囊单侧图标白名单（仅放行 `A0` / `D1` / `D19`），防止手表端左右双图；
  - 支持 `D19` 大尺寸 WebP 商品实拍图分片下发与 `aod-static-image` 兜底，配合不可见像素 nonce 绕过宿主同图 MD5 去重；
  - 同码资产缓存防止精简刷新帧冲掉品牌名、图标与商品图。

### 第三层：自研跨厂商 `MiUMS` 核心层

- **`VirtualUmsProvider`（跨厂商虚拟 UMS 服务）**：在模块自身进程内实现 OPPO 健康依赖的 4 大 UMS Authority：
  - `com.oplus.pantanal.ums.decision`
  - `com.oplus.pantanal.ums.scenedecision`
  - `com.oplus.pantanal.ums.statictis`
  - `com.oplus.pantanal.ums.IntentProvider`
  完整复现决策 Cursor 列定义、实例快照下发、TTL 过期管理与 UPK 文件流供应。
- **`SeedlingBusinesses`（多业务多实例注册表）**：以 `ServiceId` 为索引统一登记全部业务及并发槽位（例如快递取件码 4 槽位并发、取餐码 / 通用兼容卡 4 槽位并发、12306 与航班双槽位隔离），杜绝不同订单或场景互相覆盖。
- **`UmsSubscriptionLedger`（权威订阅账本）**：统一管理订阅令牌、代次递增、租约续期、送达确认（ACK）、失败退避重试与断连重连；配合通用孤儿卡账本与通知栏活跃 key 对账机制，确保手机端通知消失、App 强杀或进程重启后手表不留僵尸卡。
- **独立精简 `:ums` 保活进程（`experiment/only_miums` 分支演进）**：将 `VirtualUmsProvider` 与轻量保活服务隔离至独立 `:ums` 进程（`BridgeApp` 短路跳过 UI 初始化，空闲接近 0% CPU），由 OPPO 健康 `:transport` 进程通过 `acquireContentProviderClient` + `BIND_IMPORTANT` 长连接锚定，并配合 Root 白名单豁免，防止跨进程通信时被系统冻结。

### 第四层：OPPO 健康宿主适配与手表投递层

- **`VirtualUmsBootstrap`**：补齐非 ColorOS ROM 缺失的 Oplus/ColorOS 类与系统配置编码，将 Standard Flutter/MAML 视图与 `SeedlingUIData` 回调无缝桥接至宿主原生链路。
- **`NativeSeedlingClient`**：驻留于健康 `:transport` 进程的执行端，维护本地热快照、异步投递队列、重连恢复与旧卡清理。
- **`NavigationTransport` & `SeedlingOutputModifier`**：在 `onNotificationFluid` / `convertFluidNew` 关键路径统一放行 `center:text-highlight` / `multi-texts` / `progress` / `custom:travel` 等字段，严格按 `KEY_SERVICE_ID` 隔离不同业务修饰器，并统一执行单应用开关闸门与震动档位控制（首帧提醒、后续静默原地刷新）。

### 已适配流体云业务全景

| 业务 / 场景 | Service ID | 通道与模板 | 分支状态 |
| --- | --- | --- | --- |
| 高德导航（驾车 / 步行 / 骑行） | `536879184` | MiUMS Standard（转向箭头、距离、进度） | `main` & `experiment/only_miums` |
| 百度地图（驾车 / 步骑 / 公交 / 打车） | `536879239` | MiUMS Lite / 进度与多站组件 | `main` & `experiment/only_miums` |
| 铁路 12306 / 航班出行 | `536877079` / `536872751` | MiUMS `custom:travel`（双槽位隔离） | `main`（pure MiUMS 在实验分支） |
| 淘宝闪购 | `536878642` | 官方 WATCH Lite UPK（过滤「点击查看详情」） | `main` & `experiment/only_miums` |
| 快递取件码（超级岛） | `536878933` | 自建 Standard 4 槽位大码卡 + 3D 包裹图 | `main` & `experiment/only_miums` |
| 餐饮取餐码三态 / 通用焦点通知 | `536878999` / 兼容通道 | `center:access-code`（4 槽位 + `D19` WebP） | `main`（纯 MiUMS 统一在实验分支） |
| 美团 / 美团外卖 | `536878029` | 官方 WATCH Lite UPK（`pages/index2`）+ 兼容卡切换 | `experiment/only_miums` |
| 饿了么 | `536878973` | 官方 WATCH Lite UPK + 兼容卡切换 | `experiment/only_miums` |
| 京东外卖 | `536878631` | 官方 WATCH Lite UPK + 兼容卡切换 | `experiment/only_miums` |
| 朴朴生鲜 | `536878835` | 官方 WATCH Lite UPK（5 节点 4 步）+ 兼容卡切换 | `experiment/only_miums` |
| 滴滴出行 | `536879187` | 官方 WATCH Lite UPK + 兼容卡切换 | `experiment/only_miums` |
| 高德打车 | `536879321` | 官方 WATCH Lite UPK（13 色车型图）+ 兼容卡切换 | `experiment/only_miums` |
| 哈啰单车 / 助力车 | `536878855` | 官方 WATCH Lite UPK + 兼容卡切换 | `experiment/only_miums` |
| 淘票票 | `536878360` | 官方 WATCH Lite UPK + 兼容卡切换 | `experiment/only_miums` |
| 大麦演出 | `536878300` | 官方 WATCH Lite UPK + 兼容卡切换 | `experiment/only_miums` |

> **说明**：`experiment/only_miums` 分支正在推进「彻底移除旧 `doInject` 通道、全量 100% 统一走 `MiUMS`、官方卡 / 兼容卡二级对比切换页、独立 `:ums` 保活进程及权限引导开始页」。待实机回归稳定后合并入 `main`。

---

## 跨端联动功能

- **勿扰双向同步**：手机与手表勿扰状态互相跟随（手表 → 手机支持 Root 授权或 Root 兜底）。
- **闹钟同步**：手机闹钟响铃同步至手表，支持在手表端关闭与贪睡回控；默认按 `notification.category == alarm` 识别，也支持自定义包名白名单。
- **电量提醒**：手机充满电提醒（每轮充电仅提醒一次）与手表低电量定时提醒（可自定义阈值）。
- **手表相机**：在手表端远程取景、拍照与控制小米相机。
- **通话音频切换**：在手表端切换手机通话音频输出设备（支持接听优先手机/耳机设备）。
- **音乐控制兼容**：解除手表媒体控制黑名单，支持 B 站等更多应用切歌与暂停控制。
- **小米融合设备中心手表卡**：在小米融合设备中心展示已连接 OPPO 手表的真实电量、型号与「查找手表」控制。
- **健康分时柱状图恢复**：恢复步数与消耗 24 小时分时柱状图显示。
- **入睡自动鼾声监测（实验）**：手表进入睡眠模式后自动拉起 OPPO 健康手机鼾声监测，退出时自动停止。
- **Miuix + AndroidLiquidGlass 界面**：原生程序化 UI，支持深浅色自适应、液态玻璃悬浮底栏、开关变更自动保存、首页一键 Root 重启作用域应用（跳过系统框架）。

---

## 安装与作用域

1. 安装 APK，在 LSPosed 中启用 **OHealthBridge** 并按需勾选作用域：

   | 功能 | 需勾选的作用域包名 |
   | --- | --- |
   | 核心同步 / 流体云 / 充满电 / 音乐 | `com.heytap.health` |
   | 高德导航直连与打车 | `com.autonavi.minimap` |
   | 百度地图导航与公交 | `com.baidu.BaiduMap` |
   | 手表相机远程控制 | `com.android.camera` |
   | 通话音频切换 | `com.android.incallui` |
   | 小米融合设备中心手表卡 | `com.milink.service` |
   | 入睡自动鼾声监测后台直启（可选） | `system` |

2. 重启手机，或强停后重新打开 OPPO 健康与相关作用域应用。
3. 打开 **OHealthBridge**：
   - 授予 **Root 权限**（用于配置持久化、勿扰授权、保活与一键重启作用域）；
   - 开启 **勿扰访问授权**（或保持 Root 兜底开关开启）。
4. 系统设置 → 特殊应用权限 → **通知使用权** → 授予 **OPPO 健康**。
5. 将 **OHealthBridge** 与 **OPPO 健康** 均设为 **自启动 + 省电策略无限制**，防止后台冻结。
6. 断开重连一次手表蓝牙，使联动能力与流体云开关重新上报。

### 排查日志

```bash
adb logcat -s OHealthBridge OHealthBridge.Fluid OHealthBridge.MiUms OHealthBridge.NativeSeedling
```

---

## 构建与签名

免 Gradle 构建，环境要求：JDK 17 + Android SDK（`platform-34` / `build-tools 36.0.0`，设置 `JAVA_HOME` 与 `ANDROID_HOME`）。

```bash
# 稳定主分支
git clone -b main https://github.com/18wake/OHealthBridge.git
cd OHealthBridge
bash build.sh

# 或拉取纯 MiUMS 实验分支
git clone -b experiment/only_miums https://github.com/18wake/OHealthBridge.git
```

构建脚本会校对正式 Release 签名证书指纹（可通过 `OHEALTH_RELEASE_APK` 或 `OHEALTH_RELEASE_CERT_SHA256` 指定可信基准），并通过环境变量读取签名信息：

| 变量 | 说明 |
| --- | --- |
| `OHEALTH_KEYSTORE` | 本地 keystore 文件路径 |
| `OHEALTH_KS_PASS` | 签名库密码 |
| `OHEALTH_KEY_ALIAS` | 私钥别名 |
| `OHEALTH_KEY_PASS` | 私钥密码（与签名库相同时可同值） |

GitHub Actions 手动签名入口：[Actions → Build signed APK](https://github.com/18wake/OHealthBridge/actions/workflows/signed-apk.yml)（选择对应分支运行，需在仓库 Secrets 配置 `OHEALTH_KEYSTORE_BASE64`、`OHEALTH_KS_PASS` 及可选 `OHEALTH_KEY_ALIAS` / `OHEALTH_KEY_PASS`）。请勿向仓库提交任何 keystore 或密码。

---

## 开发文档

- [CHANGELOG.md](CHANGELOG.md)：版本变更记录与验证状态。
- [MiUMS 与原生 Seedling 实现](tests/miums/VIRTUAL_UMS.md)：架构设计、数据源、引擎选择与验证边界。
- [UMS 订阅协议](tests/miums/UMS_SUBSCRIPTIONS.md)：实例订阅、代次、确认、重试与恢复机制。
- [历史实验记录](tests/miums/README.md)：原生引擎从初始化到手表投递的分轮实验。
- [AGENTS.md](AGENTS.md)：贡献、版本迭代、构建与签名规范。

---

## 开发者与致谢

### 开发者

- [@18wake](https://github.com/18wake) —— 主开发者
- [@edgeofendlessworld](https://github.com/edgeofendlessworld)（酷安@无尽世界的尽头）—— 主开发者（[OHealth Fluid Unlock](https://github.com/edgeofendlessworld/ohealth-fluid-unlock)、[MiCamOppoWatchBridge](https://github.com/edgeofendlessworld/MiCamOppoWatchBridge)、[OppoHealthNoMusicBlacklist](https://github.com/edgeofendlessworld/OppoHealthNoMusicBlacklist)）
- [@YumeSemi](https://github.com/YumeSemi)（酷安@uncon）—— 项目贡献者（步数与消耗 24 小时分时柱状图恢复，[PR #13](https://github.com/18wake/OHealthBridge/pull/13)）

### 特别致谢

- **酷安@无心者眠**（`WatchBridge`）—— 取餐码三态流体云（`D19` WebP 大图分片与防去重）及小米融合设备中心手表卡方案
- **酷安@阿玥玥玥** —— 原生转发思路参考
- [@V0idream](https://github.com/V0idream) —— [AutoSnoreOnSleep](https://github.com/V0idream/AutoSnoreOnSleep)（入睡自动启动手机鼾声监测思路参考）

### 赞助❤️❤️🥰

- **酷安@迷失在不见灯塔的爱尔兰** ——30软妹币

#### 特别赞助

<a href="https://menghuan.si"><img src="https://menghuan.si/site-logo" alt="梦幻AI" height="48"></a>

本项目的 AI 能力由 [梦幻AI](https://menghuan.si) 种子计划赞助。梦幻AI 提供稳定的主流大模型 API 接入。

This project is sponsored by the [梦幻AI](https://menghuan.si) Seed Program.

### 开源组件

- [Miuix](https://github.com/compose-miuix-ui/miuix)（Apache-2.0）
- [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)（Apache-2.0）
- [DexKit](https://github.com/LuckyPray/DexKit)（LGPL-3.0）
- [FlatBuffers](https://github.com/google/flatbuffers)（Apache-2.0）
- [libxposed-service](https://github.com/libxposed/service)（Apache-2.0）

---

## 已知限制

- 「手表 → 手机」方向的勿扰写入依赖勿扰访问授权（Root 授予）或 Root 兜底；「手机 → 手表」方向无需额外权限。
- 在 HyperOS 等深度定制 ROM 上，若未手动开启 OHealthBridge 的 **自启动 + 省电无限制**，息屏后系统 PowerKeeper 可能限制跨进程唤醒。
- 锁屏步数小部件不在实现范围内。

## 免责声明

本模块仅供个人学习与研究，通过运行时 Hook 增强自有设备的互联互通能力，不修改、不分发 OPPO 健康应用本身。使用产生的一切后果由使用者自行承担。

## 许可

本项目自有代码采用 [MIT](LICENSE) 许可。

- `MiCamOppoWatchBridge` 上游未附开源许可证，已获作者同意随本项目再分发，本项目的 MIT 许可证不覆盖该部分上游代码。
- 第三方开源组件、Seedling SDK 插件与官方 UPK 资源的权利归各自权利人所有。
