# 模块内虚拟 UMS 与原生 Seedling 链路

## 2.100.x 当前实现

### 多业务改造进度（工作区源码，尚未打包）

已完成 [施工文档](MULTI_BUSINESS_REFACTOR.md) 的阶段 1～3。两端共用 `SeedlingBusinesses` 的静态只读登记表。当前分支已同步上游原生铁路、航班和百度交通支持；高德导航仍保留原有实例号和两套内置模板，多业务并发已用合成业务验证。

模块进程按服务号和卡位保存 `ServiceState`。每张卡独立续期、撤销、切换模板和恢复状态。到期消息用状态对象作为标记，批量检查到期时只通知一次。旧版状态及覆盖版本在首次读取时迁移，规则见 [订阅协议](UMS_SUBSCRIPTIONS.md)。

健康 `:transport` 按 `NativeSeedlingClient → NavigationDelegate → AmapFluidBridge.installNative` 的顺序安装。每个 `ServiceSlot` 有独立的执行端、去重指纹、本地镜像、实时回调表和重连状态。工作线程、手表连接和令牌回报队列共用。单个卡位写入失败不会重置其他卡的确认。清扫历史高德卡仅由导航触发。

内置 17.24.8 插件的 `D0()` 定义在父类 `x5.r`，访问级别为 protected。现在沿继承链定位该方法后读取 `SeedlingIntent` 的服务号和时间戳。健康端有完整实例号时优先采用实例号。引擎根据命中卡片的模板选择，未命中时沿用 Standard。声明其他来源包名的 Standard 数据不会附加高德节点树。

### 后续业务接入

1. 实现 `UmsBusiness`，定义服务号、实例前缀、卡型、业务校验和版本明确的模板。在 `SeedlingBusinesses` 登记。卡型回退仅在宿主没有提供服务号时使用。
2. 需要并行展示多张卡时，覆盖 `instanceCount()` 并给每个活动对象分配稳定的零基卡位。长时业务还要覆盖 `maxTtlMs()`，每帧的实际时限由 `accept()` 给出。模板的 `Upk.lite` 决定引擎。
3. 业务委托用 `NativeSeedlingClient.forSlot(serviceId, index)` 取得执行端，调用 `publish(uiData, fingerprint, description)` 或 `clear()`。更新原对象沿用原卡位，更换对象先清原卡。指纹要包含会影响展示或模板选择的字段。
4. 用真实模板检查插件缓存、首卡、更新、同业务多实例、撤卡及断连恢复。业务数据提取、原版资源和实际手表渲染需要逐项验收。

### 已有功能及实机记录

设置页兼容通过独立的 `FluidSettingsHooks` 在健康主进程安装，旧模式和原生 Seedling 模式均可使用应用列表、开关及应用内详情页。只有 `FluidViewModel` 及其内部协程类的 SDK 支持查询返回 false 以跳过 Pantanal Content SDK；原生初始化及数据通道继续沿用原有支持判定。原生模式不会因此安装旧版 `FluidGates` 发送闸门。2.100.27（181）已通过编译、D8 和 JVM 检查并覆盖安装，实机确认流体云应用列表及高德详情页正常打开；本轮未重新实测导航发卡。

模块总开关和「原生 Seedling 引擎」开启后，请在 LSPosed 给主模块勾选高德地图和 OPPO 健康，停用独立 message 探针，保存生效并重启两个应用。原生模式优先于旧流体云路径。高德直连消息依赖 Android 14 及以上的发送者身份校验。仅启用原有多应用开关时沿用旧路径。

| 环节 | 职责与边界 |
| --- | --- |
| 高德主进程 | AmapMessageSource 与 AmapSceneSource 接收 JS、WearableService、设备适配器、OPPO 格式化结果和本地驾车引导。只向健康发送白名单字段。没有引入 message 的探针、包名或日志采集。 |
| 健康 transport | AmapNavigationSession 选择当前导航。首个超级岛候选等待 1.2 秒，主消息停更 15 秒才允许新鲜候选接管，主消息恢复即优先。驾车灯态、车道等增量不能独立开卡。主通道的连续帧先在 100 毫秒窗口内合成为一次投递，结束立即下发。实机日志确认 Provider 写回会遇到 `BR_FROZEN_REPLY` 和 `FAILED BINDER TRANSACTION`。快照采用健康进程本地优先：首次和后续帧先持久化，已有订阅可继续用本地镜像更新，Provider 解冻后由后台任务写回最新快照，不因短暂不可用切回兼容卡。首次建卡没有可投递通道时仍交还高德侧的 3 秒有限重试，持续不可用再进入兼容卡兜底，避免长期没有首卡。Provider 调用异常按方法和异常类限频记录。结束态保留 1.5 秒，过滤 3 秒内同模式的末帧回放，快速重开可能等到下一次更新。 |
| 模块进程 | VirtualUmsProvider 管理导航决策、实例、快照、过期、UPK 文件与校验，并通过通用 `UmsSubscriptionLedger` 保管权威订阅。相同内容续期不改变代次。未续期的导航最多保留 120 秒，结束快照最多保留 3 秒。仅模块、健康及本机 shell/root 可读取，模板覆盖仅限模块和调试身份。 |
| 引擎选择 | VirtualUmsBootstrap 提供插件和缺失的 ColorOS 兼容类。步行、骑行和驾驶使用 Standard 页与版本 `1000004`；`mode=103` 的公交地铁按卡片选择 Lite 与版本 `1000010`。D12 模式图标按业务选择，汽车轮廓由模块绘制后放入原始图片资源。 |
| 订阅与投递 | UMS 账本以 `serviceId + serviceInstanceId + subscriptionId` 登记宿主通道，决定代次、领取尝试、精确确认、退避重试和重连。当前只注册高德导航，但账本不解析导航字段。`NativeSeedlingClient` 只保存实时回调 owner、执行原生投递并回报确认、销毁和重连。Provider 暂时不可达时，健康只对已经登记过的通道使用本地快照做有限降级投递；恢复后重新以 UMS 账本为准。详细协议见 [UMS_SUBSCRIPTIONS.md](UMS_SUBSCRIPTIONS.md)。 |
| 手表 | NavigationTransport 在公共交通实例期间让服务号 `536879184` 进入健康原生 `NTF_FluidTrafficTravel` 处理器，并在异步转换线程保留 `center:public-transit1` 与站点 `ProcessInfo`，不再降成 `center:compat`。Standard 卡继续按原通用处理器发送。native 模式同时拦截已被 MiUMS 接管的 Amap 原始通知，避免健康旧流程先发一张普通卡。 |
| 提醒档位 | 健康转换会为 Standard 每次发送写入 `KEY_NOTIFY_LEVEL=1/2`，兼容卡注入器强制写 `1`。NavigationTransport 在最终发送前按业务状态覆写：新导航或新行程首卡为 `1`（弹卡并提醒），后续更新为 `0` 且 `KEY_NOTIFY_FORCE_SHOW=true`（原地静默刷新）。结束或清除会重置状态。 |
| 失联清理 | 原生导航快照的持续更新有效期上限为 120 秒，正常结束快照最多保留 3 秒。Provider 属于模块进程，可能被杀或暂时无法响应到期通知；健康 transport 在工作线程中发现状态失效或 Provider 不可达、需要关闭本地通道时，先把仍打开的当前卡片记入进程内待撤队列，在手表在线且原生通知转换器就绪后直接用健康自带的移除接口按 cardId 撤卡。失败保留重试；同一卡号重新建立通道或活跃端点受理成功会取消旧待办。该路径仅通过桌面检查，仍待实机验证。 |

Standard 导航页负责高德步行、骑行和驾驶。公交、地铁共用 Lite 的 `public-transit1` 原生组件，展示线路、站点、当前站和步行换乘阶段，不再发送普通 `center:compat` 卡。打车沿用独立兼容卡。独立灯态和车道的专用图形展示尚未验证。未验证其他健康版本的混淆签名。临时覆盖 UPK 使用独立版本号，连续更换请递增 `--version`，恢复时运行 `python tests/miums/push_upk.py --clear`。手表图片资源仍来自内置包或高德转向 PNG。

交接包的主路径已经明确：`createUIDataChannel` 返回的 callbackId 属于一个业务实例，后续指令和进度通过同一 callbackId 持续更新，直到宿主对实例执行 hide、unsubscribed、destroy。交接实现只用全局 `LAST_CALLBACK`，多通道交错时会互相覆盖。本模块由 UMS 账本保存长期订阅记录，健康进程只额外保存本进程有效的 `callbackId → owner` 执行表；这样 owner 不跨进程，也不会被持久化。公交兼容卡的切换只清理一次旧 Standard 会话，不能随每分钟数据刷新重复清理。

自 2.100.10 起，模块携带从 UMS 17.24.8（17024008）提取的 Seedling 插件配置 `170240000`。其 Lite/Standard APK 哈希均为 `5981c671724888db44f8c8b7839186d99bc145512c9f50e6f51ba73d768d8ddc`，实机日志插件标识为 `v17.24.0-1bbb9f1a`。UMS 安装包本体只附带 15 个自有仓库 UPK，没有高德 `536879184` 或公共交通业务 UPK；高德模板仍来自运行期云端缓存。公交与地铁在数据层共用 `TRANSIT` 场景，应作为同一业务处理。

2.100.11 起，步行、骑行和驾驶使用版本 `1000004` 的 `536879184_standard_custom.upk` 与 Standard 引擎。公交地铁共用版本 `1000010` 的 `536879184_transit_lite.upk`，由新插件选择 Lite 引擎与 `public-transit1` 原生组件。后者由 `tests/miums/build_transit_lite_upk.py` 生成，运行数据为 `ui_data.metroValue = {isWarning,curIndex,stationList,branchStationList}`，站点包含 `name,color,isTerminal,lines`；当前按高德的行程阶段构造单线站点列表。

2.100.14 的实机合成验收中，Lite 模板加载需要 `OplusTypeCastingHelper.typeCasting()` 将 Android `Configuration` 包装为 `OplusBaseConfiguration`，并读取默认的 OPPO 字体扩展字段。该兼容只在插件加载缺失 OPPO 类时生效。活动 Provider 快照决定 `u0()` 返回 `LITE` 或 `STANDARD`，因此同一导航服务可按卡片选择不同引擎；版本 `1000010` 对应原生公共交通，版本 `1000004` 对应现有 Standard 导航页。

2.100.19 修复了 Lite 原生视图已经成功解析、手表却继续显示普通卡的两个断点。健康 6.11.10 的 `j.h()` 只把服务号 `536879317` 交给交通卡处理器，而实际手机侧导航实例使用 `536879184`；模块仅在当前 Seedling 节点树或活动快照属于公共交通时补上该归类，使 `l0.j()` 从 `CP1` 解析 `metroValue` 并生成 `center:public-transit1` 与 `key_process_transit_node_*`。随后 `jg0.f.f()` 在独立转换线程里再次读取 `o3()`，创建线程的 ThreadLocal 已不可见；转换 Hook 只在 Bundle 为高德且类型以 `center:public-transit` 开头时临时禁用兼容闸门，从而保留原生类型和 `ProcessInfo`。

2.100.21～2.100.25 排查了“先旧卡后新卡”和多张历史卡残留。旧卡来源是 native 模式仍把普通 Amap 导航通知交回健康旧监听流程，现已仅在 MiUMS 能处理该通知时拦截原流程；新增卡会清扫历史 `cardId`，但 `d0.i` 只有在 `Targets.isCurrentConnected()`、`ig0.n.d` 监听服务和 `jg0.p.a` 转换器全部就绪后才会产生真正的 `cid=215` 移除消息。实测 64～100 共 37 个旧 ID 全部进入 `Health_onSendResult: remove sbn` 并以 `success=1` 发出，清扫水位独立存于 `miums_card_cleanup`，不会随快照 `.clear()` 丢失。Standard/Lite 引擎变化也会关闭旧订阅并生成新实例，先撤旧卡再建新卡。

实机合成验收记录：首帧 `types=center:public-transit1 transitNodes=3`，更新复用同一 callbackId 与 cardId，节点变为 4 且提醒档位 `0→0`；转换日志为 `converter native transit`，无 `center:compat`，`cid=214 success=1`。清空后同一实例走 `channel destroyed → Health_sendDismissAllCards → ULELite destroy`，`cid=219 success=1`。同一版本的驾驶回归仍进入 Standard，输出 `common=true progress=true labels=true modeIcon=true transitNodes=0`。

以下为历史设计与分轮实验，当前行为以上述实现为准。

## 目标

不安装真实的 `com.oplus.pantanal.ums`，由 OHealthBridge 在健康进程内提供 UMS 所负责的环境、业务选择和业务数据，让健康继续执行自己的原生 Seedling 流程，最后由原生渲染和手表通道完成展示。

这里“当做 UMS”指接管 UMS 对健康提供的接口和数据。决策规则、业务字段和状态归 OHealthBridge 所有，插件加载、模板解析、视图、卡片生命周期和手表协议继续使用健康中已有的原生实现。

## 已有证据

交接包里的 `流体云注入模块-v1.6` 已用普通重打包 UMS 验证过整条导航路径。它提供的关键经验如下。

| 环节 | 已验证的实现方向 |
|---|---|
| OPPO 平台类 | 模块内提供 `OplusFeatureConfigManager`、`OplusBuild`、`OplusBaseConfiguration` 等自包含兼容类，健康加载插件类失败时回落到模块类加载器 |
| 插件系统配置 | 替换 `f8.t5.b(Context)` 为稳定字符串，避开 ColorOS 字体扩展字段 |
| 插件自适应 | 让 `SeedlingSdk.isSupportFluidCloud` 等入口返回真，并放行版本、入口和应用白名单闸门 |
| 业务决策 | UMS 的 `DecisionProvider` 返回候选服务，健康按 `serviceId` 拉取 UPK、创建卡片 |
| UPK | 三列 `uri/version/hash`，文件哈希为 SHA-256，健康自行复制、解压并渲染 |
| 业务数据 | 健康建立 `pantanal.internal.datachannel.d.b` 数据通道后，通过原生 `callback` 入口送入 `UIDataProto`，其中 `data` 为 `ui_data/options` JSON |
| 状态更新 | 保留首次建卡的 callbackId，后续更新同一通道；业务结束清除活跃状态并走健康原生撤卡 |

直接加载 Lite 插件的临时实验补充了两点。缺少真实 UMS 时，`v6.q4.w` 会降级为 `umsDebuggable=false` 并继续。原始插件首先死在缺失的 OPPO 特性查询上。普通资源入口 `v6.tb.Q4/R4` 还会死在 `android.content.res.OplusBaseConfiguration`，该处需要进程内兼容实现。交接模块的类回退和 `f8.t5.b` 补丁正是解决这类问题。

## 推荐结构：健康进程内的虚拟 UMS

```text
高德通知 / 其他数据源
        ↓
OHealthBridge 识别与字段映射
        ↓
VirtualUmsState（模块内的唯一业务真相源）
  serviceId / 版本 / 业务代次 / UIData快照 / 是否活跃
       ↓                         ↓
决策与模板供给                原生数据通道
       ↓                         ↓
健康中的 Seedling SDK ── 加载 UPK、创建原生 View、编码、蓝牙发送
       ↓
OPPO 手表显示
```

优先在健康进程内实现虚拟接口，不先恢复 v17～v19 的独立假 UMS 应用。原因如下。

1. 模块已经注入健康和 transport，能直接访问通知数据、目标类加载器和原生数据通道。
2. 少一个常驻应用进程、Provider 权限、包可见性和跨进程状态同步问题。
3. 交接模块已验证的 `f8.t5.b`、类回退和 `datachannel.b` 注入都可以放在同一进程。
4. 真实 UMS 原先“原生决策与卡片管理”的职责由虚拟状态机和原生健康共同承担，不重造 RemoteViews。

以后若需要让健康通过标准 `ContentResolver` 走真实 Provider IPC，可以在同一状态源外加一层模块 Provider。首选 PoC 不先承担该复杂度。

## 各接口的归属

### 1. 插件资产供给

健康 `SeedlingSdkPluginFileUtils.initPluginFiles` 当前固定查询 `com.oplus.pantanal.ums` 的包上下文，再从该上下文资源读取 `assets/seedlingsdk_plugin/config.json`、`lite/SeedlingSdk.apk` 和标准引擎所需资源。

虚拟 UMS 用内存中的资源上下文代替该包。资源上下文由模块 APK 自带资产创建，只把原始配置和插件交给健康原有 `initSeedlingSdkPluginFiles/startUpdatePluginFiles`，保留其哈希、版本、解压和更新逻辑。

原始 UMS 配置同时声明 Lite 与标准版的 APK，标准版还列出 `libuleflutter.so`。健康更新器会先读取并校验这两组文件，即使最终选择 Lite 也会访问标准资产。因此虚拟资源至少要原样携带全部启动资产。当前配置已证明健康实际选择 `engineType=Lite`，标准 SO 只用于通过更新器，不参与这条 Lite 初始化。

### 2. 平台兼容

最小集合由实测调用链确定。

- `com.oplus.content.OplusFeatureConfigManager`，特性查询走降级值。
- `com.oplus.os.OplusBuild$VERSION` 与 `OplusPlatformLevelUtils`，版本和动画能力使用稳定兼容值。
- `com.oplus.wrapper.os.SystemProperties` 与 `Trace`，分别转发到 Android 能力和无操作追踪。
- `oplus.content.res.OplusExtraConfiguration` 与 `android.content.res.OplusBaseConfiguration` 兼容类。
- 插件 `SeedlingClassLoader.loadClass` 失败时，仅对缺失的 `com.oplus.*`、`oplus.*` 和 `android.*Oplus/Oppo*` 回落到模块类。
- `f8.t5.b(Context)` 的已知版本补丁，输入来自真实系统配置而非固定测试文案。

兼容类只负责环境缺失。若后续插件调用真实的 OPPO 算法或系统服务，要逐项记录并补行为，不能把所有返回值默认成真。

### 3. 能力与模板

虚拟 UMS 需要告诉健康三件事：支持卡片、有资格的高德服务以及可用模板。

第一版只发布高德导航 `536879184`，版本 `1000004`，动作 `pantanal.intent.prompt.NAVIGATION_PROMPT_V6`，域 `navigation`，入口包含手表。模板使用交接包原样解包的导航 UPK，不修改 `pages/index.json` 的描述符布局。

模板可从模块资产解到健康可读的私有文件。健康复制模板后仍由它计算 SHA-256、解压、解析和渲染。若走进程内方法拦截，文件打开入口也必须返回真实只读文件句柄，不能伪造成功 Cursor。

### 4. 业务状态与更新

`VirtualUmsState` 至少保存以下信息。

- 当前 `serviceId`、模板版本和业务代次。
- 正在显示的业务实例。相同高德通知 ID 只更新字段，不重建卡片。
- 最近一次有效导航快照，包括主指令、副标题、剩余量、进度、转向图标和结束态。
- 当前原生 callbackId 与对应业务代次，避免业务结束后向旧通道继续投递。

高德通知先经过现有 `AmapFluidBridge` 的识别和清洗。虚拟 UMS 只接收已经是有效导航或结束态的标准化快照。旧的 `FluidCardPayload` 模板构造继续服务现有路径。新路径只做字段映射，不把旧 HyperOS 卡片 Bundle 改名为原生 UIData。

UIData 的导航字段来自交接包中的真机样本和导航 UPK，至少包含 `navigation_icon`、`expand_navigation_icon`、`primaryInfo`、`secondaryInfo`、`rightInfo`、进度和结束态字段。`options.pageId` 指向 `pages/index`，数据来源为已识别的业务。

### 5. 原生回调与手表通道

健康中的 `pantanal.internal.datachannel.d.b` 建立数据通道时，虚拟 UMS 捕获真实参数生成的 callbackId，随后通过健康自己的通道提供 `UIDataProto`。首次投递的数据对应创建卡，后续只复用原 callbackId 更新。

不能让虚拟 UMS 自行生成 `RemoteViews`，也不能轮询猜测 cardId。两者属于旧假 UMS 失败路径。是否已成功上表必须单独看原生通道回调、传输日志与实机手表，健康函数返回不代表手表已显示。

## 开关与回退

“原生 Seedling 引擎”应成为多应用流体云下的独立模式开关，默认关闭，首次仅接管高德导航。

- 关闭时行为与当前 `AmapFluidBridge` 一模一样。
- 开启时同一业务只由原生 Seedling 发布，旧模板构建必须被抑制，不能两条路径同时发同一张卡。
- 原生路径初始化失败时恢复到旧路径，并记录失败阶段，避免出现有开关但永远不出卡的状态。
- 百度、公交和其他系统卡在导航闭环验收前不迁移。

## 分阶段验收

### P0：原生插件在健康中完成预加载

资产来自模块，原健康进程日志应出现 UMS 包降级但继续预加载，`119/121` 后实际进入完成回调。用 `OplusFeatureConfigManager` 等兼容层后不应再出现未捕获的 `NoClassDefFoundError`。

### P1：只发布模板，不接业务更新

虚拟状态设置活跃高德服务后，健康决策只返回一条候选，能够复制并校验导航 UPK，创建 Lite 引擎对象并在真实健康主题下解析 `notification/modular` 模板。验收点是模板解析及真实 View 构造，探针的 `childCount=1` 不能代替此验收。

### P2：高德单次导航使用原生数据通道

启动步行或骑行导航后，在同一原生卡上验证首次直行或转向、至少两次不同指令更新、结束态六字段、结束后撤卡。每轮记录健康数据通道、手表发送和实机显示。

### P3：稳定后扩展

依次支持第二轮导航、高德驾车、应用被杀和重启、蓝牙断开重连、长时间与低内存，再考虑百度、公交及其他卡种。

## 当前边界

P0 已在 2.97.0 本地诊断构建中完成实机验证。没有安装真实 UMS 时，模块自带原始插件资产，健康原始 `SeedlingSdkPluginFileUtils` 返回 `code=1011`，随后发生 Lite 的 `119/121` 预加载，宿主最终记录 `Health_onSuccess engineType=SEEDLING`。当前已验证 `engineType=Lite`、`fluid support=true` 及四个健康进程稳定运行。

平台兼容日志还列出若干未被预加载阻断的缺失类，包括 `OplusTypeCastingHelper`、`com.oplus.graphics.OplusOutline/OplusCanvas/OplusPathAdapter`、`LinearmotorVibrator/WaveformEffect` 和若干用户、窗口包装类。P0 不需要它们完成初始化，P1 进入实际模板和 View 路径后必须逐项判断是否需要行为兼容。

P1 已在 2.97.1 本地诊断构建中完成实机验证。模块 APK 内的虚拟 Provider 提供 44 列高德决策和 78 KB 左右的导航 UPK，健康通过标准 ContentResolver 查询并自行落盘、校验、解压，随后创建真实 `v6.tb`，进入 Lite 的 `Watch3notification_lg` 渲染路径，触发 `onReadyToDrawFirstFrame` 并报告 `startSeedling result:success`。这部分补上了前一段“未实现虚拟决策和 UPK”的状态。

当前仍未实现业务 UIData 注入、同卡更新、结束态和撤卡验收。P1 日志明确显示 `loadPage uiData is null`，所以不把建卡回调成功说成完整导航显示。最终默认关闭包已经通过首页 UI 完成动态启用 Provider、重启健康复验 P1、关闭开关并确认 Provider 不可解析。2.97.1 是本地诊断构建，未发布，设备已恢复原模块和原流体云开关。

P1 还暴露了一个明确的 P2 问题：没有业务 UIData 时，健康会反复查询同一个合成决策，连续产生 Watch1、Watch2 等新序号和新的 `v6.tb` 对象。P2 必须把真实导航快照、card callbackId、同卡更新和结束撤卡纳入同一个状态机，不能把 P1 的固定活跃决策作为日常使用模式。

P2 已在 2.97.6 中通过真机和样本双重复验。Provider 状态持久化，活跃期间决策时间稳定，仅首次 active 转换触发决策通知。真实高德首卡、退出导航的结束快照、1.5 秒后撤订及销毁均已记录。样本快照进一步验证不同导航指令复用同一 callbackId 且不创建新视图。Provider 进程被强制停止后能够恢复 generation 并重新注入同一回调。当前剩余验证集中在手表视觉、真实移动过程中的多次不同指令、断线重连和长时间稳定性。2.97.6 测试包按用户要求保留在设备，暂不恢复原模块。

标准版方向另做了 2.98.10 诊断。标准 Flutter ULE 引擎、`libuleflutter.so`、`t6.g` 视图和首包数据装载均已启动，但当前交接包里的高德导航 UPK 被标准 17.22.8 判定 root template invalid，错误码 -201。标准立体云后续需要匹配的标准版高德 UPK，Lite 路径仍由 P2 代码与既有资产保留。

## 2.99.x 标准导航原型

标准导航页面由 `tests/miums/build_standard_nav_upk.py` 生成，产物为 `assets/miums/upk/536879184_standard_custom.upk`。它复用旧导航 UPK 的 `config.json`、转向图标及其他静态图片，只把 `pages/index.json` 改写为标准 Flutter ULE 接受的 `classList`/CSS 节点格式，并补齐 Standard 引擎会查找的 `assets/res/phone.json`、`xxhdpi.json` 和暗色资源别名。

健康 6.11.10 的插件 17.22.8 中，`x5.b0` 是实际承载数据通道回调的包装类。即使 `VirtualUmsBootstrap` 把 `u0()` 改成标准枚举并创建 `t6.g` 标准视图，`parseDataByEngine` 仍会走到 `z5.d.D(String)`，而该方法只支持 Lite 视图。标准视图必须调用 `z5.d.X(String, UTraceContext)`，由内部调用 `t6.g.k0(String, String)`。2.99.2 通过 Hook `z5.d.D(String)` 检测标准字段 `b` 并重定向到 `X()`，解决了业务更新落到 Lite 空分支的问题。

`NativeSeedlingClient` 同时把最新导航快照持久化到健康自身 SharedPreferences。Provider 可访问时沿用 Provider 的 generation；Provider 被系统阻止启动或进程被回收导致 `Unknown authority` 时，改为读取健康进程内的本地快照并继续向同一 `seedling_client_health` 回调注入。该机制保证已建立卡片的后续更新不中断，首次建卡的决策 Cursor 和 UPK 文件仍由虚拟 Provider 提供；没有已登记通道的首次建卡不会把本地排队当作已送达，仍由高德侧有限重试，持续失败后走兼容卡兜底。

2.99.x 的设备验证范围仍为小米 2509FPN0BC、Android 17、OS 4.0、OPPO 健康 6.11.10_611314d_261125、插件 17.22.8-7c6ea7d5，未安装真实 `com.oplus.pantanal.ums`。已实测标准页首次加载、动态文字与转向图标解析、标准数据更新入口重定向以及 Provider 不可用时的本地快照注入。手机端创建的是 `0,0-0,0` 且无 Flutter Surface 的手表视图，因此 `render_node` 与 `SetRootRect` 的零缩放日志与其他内置标准 UPK 一致，真实手表屏幕的最终视觉仍需在实际手表端确认。

## 第十轮：标准版手表卡片发送链路

2.99.8 继续定位了“手机端引擎成功但手表没有卡片”的原因。Standard 模式下 `x5.b0.parseDataByEngine` 的 `z5.d.G` 只把回调交给 Lite 视图，`z5.d.D` 又被重定向到 Flutter 更新，导致 `SeedlingCardImpl$receiveUIData$2` 的回调永远不触发；`NTF_FluidMgr` 设置的 `UIDataInterceptor` 看不到 `SeedlingUIData`，因此不会向手表发卡。

修复分两部分。`z5.d.D` 在更新 Flutter 视图的同时，从标准导航数据的 `primaryInfo/secondaryInfo` 构造标题和副标题，生成含 B1/C1 文本节点的 `EngineTreeNodeData`，调用宿主原来的 `ParseDataByEngineCallback.onSuccess`，让 `SeedlingCardImpl → UIDataInterceptor → NTF_FluidMgr` 继续工作。另在 `pantanal.app.seedling.k.a` 上增加接收确认 Hook，并让 `NativeSeedlingClient` 在未确认时重投数据，解决 Standard 路径上 `createUIDataChannel` 返回后才注册 `observe` 的竞态。

真机日志已经确认首次导航卡和同卡更新均发送到已连接的 OPPO Watch X3：

```text
standard watch data delivered title=104米后直行 des=高德导航中
handleReceiveUIData: ... needIntercept: true
NTF_FluidBldr: Health_getColor: hex6 FFFFFF ...
NTF_FluidBldr: Health_getColor: hex8 CCFFFFFF ...
Health_NotificationA#... send cid=214 success=1 failed=0
NTF_EventManager: Health_onSendResult: cache sbn 0|com.autonavi.minimap|55|null|10457
```

更新到“81米后直行”后再次出现 `standard watch data delivered`、`onSendResult` 和 `NotificationAgent send cid=214 success=1`。当前 B1/C1 文本节点已经具备，转向图标图片节点尚未加入标准树，因此手表端先显示文本卡片。

## 原生模板接收准备（2.99.10）

虚拟 Provider 现支持运行时注入测试 UPK。收到另一任务抓取的原生模板后，可先执行 `python tests/miums/push_upk.py <模板.upk>`，必要时加 `--version <versionCode>`；健康下一次决策会按新版本重新落地并解压模板。验证结束后执行 `python tests/miums/push_upk.py --clear` 恢复内置自建导航 UPK。

对方捕获的 JSON 载荷可先交给 `inspect_native_payload.py` 查看字段结构。若载荷本身是完整 UIData 根对象，可直接生成 Provider state；若只是 `ui_data` 对象，使用 `--wrap-ui` 包装后通过 `miumsSetState` 注入验证。
