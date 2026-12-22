# MiUMS 多业务改造施工文档（按业务委托）

> **读者**：实现这次改造的 Agent 或开发者（下称“实现者”）。这是一份施工图：先讲清哪些东西不能动，再给目标设计和分步做法。
> **基线**：`miums` 分支本地工作区 `OHealthBridge-miums`，版本 2.100.27（versionCode 181），含未提交改动。行号以 2026-12-19 的工作区为准，改动后会漂移，定位时以符号名为准。
> **上位规则**：仓库根目录的 `AGENTS.md`。本文与它冲突时，以 `AGENTS.md` 和维护者的当次指示为准。

## 0. 怎么用这份文档

1. 动手前读完第 1～4 章。第 3 章列出所有要拆的耦合点，第 4 章是拆的时候不能碰的对外契约。
2. 按第 8 章的步骤顺序做。每一步都有自检，做完一步再进下一步。
3. 改造分三个阶段，可以分开授权：

| 阶段 | 内容 | 状态 |
|---|---|---|
| 阶段 1 | 模块进程 `VirtualUmsProvider` 的状态按服务号存，导航逻辑收进业务委托 | 本次目标 |
| 阶段 2 | 健康 `:transport` 进程去掉导航专用入口，给以后的业务留出接入缝 | 默认排在阶段 1 之后；维护者可以只授权阶段 1 |
| 阶段 3 | `:transport` 进程支持多个业务同时在线 | **暂缓**。等第二个业务进来、能在实机上验证时再做 |

4. 做到哪一步、是否构建、是否提交，由维护者决定。默认不升版本、不构建、不提交（见 2.1）。

## 1. 背景、目标与边界

### 1.1 为什么改

MiUMS 让模块在进程内冒充 OPPO 的 UMS，把业务数据交给 OPPO 健康自带的原生引擎上表。现在它只认一个业务：高德导航，服务号 `536879184`。两侧都是“单槽”：

- 模块进程的 `VirtualUmsProvider` 用一组全局静态变量存状态，只有一个过期定时器、一个 UPK 覆盖文件；`pollDelivery` 把服务号写死。
- 健康 `:transport` 进程的 `NativeSeedlingClient` 也是单例状态，通道归属靠写死的 `536879184` 和 `"nav-"` 前缀判断。

要接 12306 或任何新业务，必须先把状态按业务拆开。参考的是 OPPO 自己的分层：ColorOS 17 上，通用宿主 `SceneSeedlingCardHost_Travel` 管通道生命周期，每个领域一个委托产出数据（如 `TrainSeedDelegate_Travel`）。

### 1.2 目标

1. Provider 的状态、过期、UPK 覆盖、持久化都按服务号存；导航的一切专有信息（服务号、实例前缀、action、domain、逐帧校验、时限、模板）集中到一个业务类里。
2. 现有调用方不带服务号时，行为与现在逐字节一致。
3. `:transport` 进程的对外入口不再出现导航类型；导航逻辑收进导航委托；通道准入按登记信息判断。
4. 订阅账本的状态机不改。

### 1.3 非目标

- 不实现任何新业务，不碰 12306。
- 不改手表侧的渲染补丁（`NavigationTransport`、`VirtualUmsBootstrap` 里的导航节点树）。
- 不在 `:transport` 进程里做多业务并发（阶段 3）。
- 不顺手修已知的无关问题（见第 12 章）。

## 2. 硬约束

### 2.1 流程与交付

- 开工前读 `AGENTS.md`，并做一次非破坏性的远端同步检查（`git fetch` 或 GitHub API），核对 `main`、`miums`、开放 PR 和 Release。
- **保留工作区里未提交的 2.100.27 改动**，不要 `stash`、`reset`、`checkout` 任何文件。当前未提交内容：

| 类型 | 文件 |
|---|---|
| 已修改 | `AndroidManifest.xml`、`CHANGELOG.md`、`build.ps1`、`build.sh`、`src/dev/ohealth/bridge/HookEntry.java`、`src/dev/ohealth/bridge/fluid/FluidGates.java`、`src/dev/ohealth/bridge/miums/VirtualUmsBootstrap.java`、`tests/miums/VIRTUAL_UMS.md` |
| 未跟踪 | `src/dev/ohealth/bridge/fluid/FluidSettingsHooks.java`、`tests/dev/ohealth/bridge/fluid/FluidSettingsHooksTest.java`、本文件（另有已完成清理的本地 12306 研究资料） |
| 未跟踪、禁止入库 | `.local-verification/`（从设备导出的 dex 和数据库，363 MB，未被 `.gitignore` 覆盖） |

表中是改造开工时的文件快照；本地独立的 12306 研究资料已在后续清理中移除，本记录仅保留非铁路多业务改造和高德修复的回顾。

  永远不要 `git add -A` 或 `git add .`，提交时逐个指定文件。
- 本次默认**不升版本、不构建 APK、不提交**。要产出 APK 或提交，必须先得到维护者授权，并按 `AGENTS.md` 处理版本号、签名和交付报告。
- 不新增第三方依赖，不改 `build.sh`、`build.ps1`、`AndroidManifest.xml`。

### 2.2 高德行为必须逐字节不变

改造前后，下面这些必须完全一致（第 4 章给出完整清单）：

- Provider 的全部 `call` 方法、查询 URI、44 列决策的取值和类型。
- `NavigationData` 产出的 UIData JSON 和指纹算法。
- 实例号格式 `"nav-" + decisionTime`、callbackId 格式 `card:<type>&<cardId>&<hostId>`。
- 所有 SharedPreferences 文件名、键名和值的布局。
- 现有日志字符串。可以新增日志，不能改旧的。

### 2.3 代码约束

- 语言级别是 Java 8（`build.sh:141-145` 用 `-source 8 -target 8`）。`var`、record、文本块、switch 表达式都不可用。
- 沿用现有风格：匿名内部类，不用 lambda；类级中文 Javadoc；标识符、日志、异常消息用英文；4 空格缩进；行长不超过 120。
- JVM 测试与被测类同包，直接访问包私有成员。因此**不能**把 `NavigationData`、`FluidFeedbackPolicy`、`UmsSubscriptionLedger` 挪到别的包，也不能收紧它们的可见性。
- **不要给 `NativeSeedlingClient` 改名**：`tests/dev/ohealth/bridge/fluid/FluidSettingsHooksTest.java:24` 用字符串 `"dev.ohealth.bridge.miums.NativeSeedlingClient"` 当反例样本。
- `HookEntry.java:244-245` 的安装顺序不能反：`NativeSeedlingClient.install` 之后才是 `AmapFluidBridge.installNative`。

## 3. 现状：导航耦合点清单

以下路径都相对 `src/dev/ohealth/bridge/`。

### 3.1 模块进程 `miums/VirtualUmsProvider.java`

| 位置 | 现状 | 问题 |
|---|---|---|
| `:49-60` 常量 | `NAV_SERVICE_ID`、`NAV_VERSION`、`TRANSIT_VERSION`、`NAV_ACTION`、`NAV_DOMAIN`、`NAV_UPK_ASSET/FILE`、`TRANSIT_UPK_ASSET/FILE`、`UPK_OVERRIDE_FILE` | 业务元数据写死在 Provider 里 |
| `:77-94` 静态状态 | `sUpkVersion`、`sTransitMode`、`UPK_HASHES`、`sActive`、`sUiData`、`sGeneration`、`sDecisionTime`、`sDeadline`、`sDigest`、`TIMER`、`EXPIRE` | 只有一份状态 |
| `:96-108` `expire()` | 只有一个 `EXPIRE`；`delay` 在 `(0, 125000]` 内才重排，否则直接 `resetState` | 一个业务到期会清空全部 |
| `:172-190` `loadState()` | 读 5 个扁平键；`sTransitMode` 由 `ui_data.mode == 103` 推出；覆盖版本读键 `version` | 只有一份状态 |
| `:193-239` `loadSubscriptions()` | 不活跃时 `closeService(NAV_SERVICE_ID, null)`（`:235`） | 服务号写死 |
| `:281-290` `persistState()` | 先 `.clear()` 整个文件再写 5 个扁平键 | 多业务会互相抹掉 |
| `:313-337` `navigationDecision()` | 只产出单行 | 需要每个活跃业务一行 |
| `:339-352` `resetState()` | 只关导航订阅、只清单槽 | 需要按服务号重置 |
| `:354-400` `applyState()` | 要求 `dataSourcePkgName == com.autonavi.minimap`；`mode == 103` 判公交；时限为结束 3000 毫秒、否则 120000 毫秒 | 导航专用的校验与时限 |
| `:429-494` `decisionValue()` | 写死服务号、实例前缀、action、domain、版本 | 需要由业务给出 |
| `:496-534` `statisticsQuery()` | `/upk/<sid>` 只认 `536879184`（`:510`） | 需要查登记表 |
| `:536-575` `ensureNavigationUpk()` | 固定覆盖文件名；按全局 `sTransitMode` 选内置模板 | 需要按业务和模板变体 |
| `:577-588` `effectiveVersion()`、`isTransitUi()` | 依赖全局 `sUpkVersion`、`sTransitMode` | 需要按服务号 |
| `:675-681` `navigationTarget()` | 实例号 `"nav-" + sDecisionTime` | 需要按服务号 |
| `:696-724` `subscribeChannel()` | 服务号不是 `536879184` 就返回 `UNSUPPORTED_SERVICE`（`:705`） | 需要查登记表 |
| `:726-755` `pollDelivery()` | 把 `NAV_SERVICE_ID` 和导航目标传给账本（`:732-735`） | 其他业务的令牌一轮询就会被判 `CLOSED` |
| `:859-879` `fluidSwitchResult()` | 只对导航返回 1 | 需要查登记表 |
| `:881-980` UPK 覆盖 | 固定 `536879184_override.upk`、键 `version`、变量 `sUpkVersion` | 需要按服务号 |
| `:983-999` `openFile()` | 只接受 `upkfile/536879184` | 需要查登记表 |

### 3.2 健康 `:transport` 进程 `miums/NativeSeedlingClient.java`

| 位置 | 现状 | 性质 |
|---|---|---|
| `:45` `SERVICE_ID` | `"536879184"` | 导航专用 |
| `:51-58` `LIVE`、`PENDING_UNSUBSCRIBE`、`PENDING_ACK`、`NONCE`、`sSessionId` | 通道表与队列 | 通用 |
| `:60-67` `WORKER` | 单线程定时器，线程名 `MiUMS-navigation` | 通用，名字保留 |
| `:71-82` 标量 | `fingerprint`、`local`、`lastSave`、`pendingWrite`、`pendingClear`、`providerDown`、`connected`、`umsReconnectNeeded`、`rebindEndpointsToActive`、`pendingStaleCleanupCardId`、`lastRefresh`。同一段里的 `channelHook`、`ackHook`、`lastProviderFailureLog` 是通用标志，不在拆分之列 | **单例状态，是“单业务”假设的根** |
| `:87-109` `Endpoint` | 没有服务号字段 | 阶段 2 要加 |
| `:123-173` `install()` | 装通道 hook、定时 `pump`、两个辅助 hook；`:129` 顺带装了 `NavigationTransport` | 基本通用，`:129` 是导航专用 |
| `:181-244` `hookInitialData()` | 写死 `pages/index` 和 `ui_data` 外壳 | 导航页约定，阶段 2 可保留 |
| `:255-270` `callback()` | 服务号非空时必须等于 `536879184`，为空或读不到时卡型必须等于 `536879184` | 导航专用 |
| `:272-283` `matches()` | 用 `"nav-" + state.instance` 比对实例号 | 导航专用前缀 |
| `:285-322` `channelReady()` | 用 `"nav-"` 拼目标实例号；登记待清扫的卡号 | 前缀专用；清扫专用 |
| `:357-389` `sweepStaleAmapCards()` | 只处理高德包；水位键 `amap_card_sweep_through` | 导航专用 |
| `:391-480` 接收确认、通道销毁 | 按 owner 和 callbackId 匹配 | 通用 |
| `:482-521` `publishNavigation()` | 参数是 `AmapFluidBridge.NavigationText`；内部构造 `NavigationData`；时限 3000 / 120000 毫秒 | 导航专用入口 |
| `:523-537` `clear()` | 调了 `NavigationTransport.resetFeedback()`（`:524`） | 一处导航专用 |
| `:540-549` `activeTransitSnapshot()` | 判断 `ui_data.mode == 103` | 导航专用查询 |
| `:577-607` `Snapshot` | 没有服务号字段 | 阶段 2 要加 |
| `:743-781` `register()` | `serviceId` 写死为 `SERVICE_ID`（`:752`） | 要改用端点自己的服务号 |
| `:853-1082` `pump()` | 重绑时写 `"nav-"`（`:910`）；整段按单状态运转 | 前缀专用；单槽留到阶段 3 |
| `:1088-1139` `deliverLocally()` | Provider 失联时的本地降级 | 通用 |

### 3.3 其他文件

| 位置 | 现状 | 处理 |
|---|---|---|
| `miums/NavigationTransport.java:79` | `isNavigation()` 写死服务号和 `com.autonavi.minimap` | 导航在手表发送侧的补丁，本次不通用化 |
| `miums/NavigationTransport.java:293-296` | `isEndingText()` 是高德的中文结束文案 | 同上 |
| `miums/VirtualUmsBootstrap.java:460,469` | `u0()` 用全局 `activeTransitSnapshot()` 和写死的 `"536879184"` 选引擎 | 阶段 2 只改 `:460` 的调用方 |
| `miums/VirtualUmsBootstrap.java:589` | 默认副标题“高德导航中” | 不动 |
| `miums/VirtualUmsBootstrap.java:666-688` | `navigationAsset()` 只读 `536879184_standard_custom.upk` | 不动 |
| `miums/VirtualUmsBootstrap.java:697-763` | `attachNavigationTree()` 按导航字段建节点树 | 不动 |
| `fluid/AmapFluidBridge.java:427` | 调 `NativeSeedlingClient.publishNavigation(...)` | 阶段 2 改调用方 |
| `fluid/AmapFluidBridge.java:417,446` | 调 `NativeSeedlingClient.clear()` | 阶段 2 改调用方 |
| `fluid/AmapFluidBridge.java:372` | 同上。所在的 `nativeTransit()`（`:364`）在仓库里没有调用者 | 一并改，保持可编译 |
| `ui/ConfigActivity.java:801` | `VirtualUmsProvider.setEnabled(...)` | 不动 |

### 3.4 测试与工具

- `tests/dev/ohealth/bridge/miums/MiUmsTest.java`、`UmsSubscriptionLedgerTest.java` 钉死了一批签名，见 9.1。
- `tests/miums/push_upk.py:58,87` 调 `miumsClearUpk` / `miumsSetUpk`，不传服务号；`:42` 靠输出里的 `result=true` 判成功。
- `tests/miums/inspect_native_payload.py:61` 生成 `miumsSetState` 的参数 `{"active":true,"uiData":"..."}`，没有服务号（开关 `--state-out`、`--wrap-ui` 在 `:69-70`）。
- `tests/miums/README.md:180-182` 和 `FIND_UPK.md:181-191` 记录了 `content query` 命令，都不带服务号。

### 3.5 通道归属现在是怎么判定的

这是支持第二个服务号的关键，改之前要理解清楚。

1. 健康调用 `pantanal.internal.datachannel.d.b(...)` 建通道，after hook 进入 `callback(info)`：读 `getType`、`getCardId`、`getHostId`，再读 `getServiceId`。服务号非空时必须等于 `536879184`；为空或抛异常时，卡型必须等于 `536879184`。通过后返回 `"card:" + type + "&" + cardId + "&" + hostId`。
2. `readState()` 取当前快照，`matches(info, state)` 要求快照有效，并且 `getServiceInstanceId()` 等于 `"nav-" + state.instance`。实例号为空时退回 `getTimestamp()`：不是数字或不大于 0 直接放行，否则必须等于 `state.instance`。
3. `channelReady()` 把 callbackId 映射到新建的 `Endpoint(owner, nonce, targetInstanceId = "nav-" + instance)`，存进 `LIVE`。
4. `register()` 向 Provider 发 `miumsSubscribe`，服务号写死，实例号用 `targetInstanceId`。Provider 只接受当前活动实例。

实例号的来源是 Provider 的决策行：`serviceInstanceId = "nav-" + decisionTime`。健康把它原样填进 `CardViewInfo`，客户端只做字符串比对，没有归属令牌。

**含义**：新业务的卡型不一定等于服务号（交接包里 12306 的卡型是 10000036 这种），所以不能从 callbackId 反推业务。通道准入要按“已登记的服务号和卡型”判断，端点要自带服务号。

## 4. 不可变更的对外契约

### 4.1 authority 与 URI

`AndroidManifest.xml:35-39` 声明了四个 authority，Provider 默认 `enabled=false`，由 `setEnabled` 切换：

- `com.oplus.pantanal.ums.decision`
- `com.oplus.pantanal.ums.scenedecision`
- `com.oplus.pantanal.ums.statictis`
- `com.oplus.pantanal.ums.IntentProvider`

| 请求 | 返回 |
|---|---|
| `decision` 或 `scenedecision` 下任意路径 | 44 列的 `MatrixCursor`；没有活跃业务时 0 行 |
| `statictis/engine_version` | 列 `result`，值 `17020025` |
| `statictis/type` | 列 `result`，值 `1` |
| `statictis/upk/<sid>` | 列 `uri,version,hash`，值为 `content://com.oplus.pantanal.ums.statictis/upkfile/<sid>`、生效版本号、SHA-256；并对 `com.heytap.health` 授予该 URI 的读权限 |
| `openFile(statictis/upkfile/<sid>, "r")` | 只读 `ParcelFileDescriptor` |

### 4.2 44 列决策

列顺序不能变，取值和**类型**都不能变（`MatrixCursor` 按第一行的值推断类型）。高德的取值：

| 列 | 值 |
|---|---|
| `serviceId` | `"536879184"` |
| `serviceInstanceId`、`instanceId` | `"nav-" + decisionTime` |
| `hostPackage` | `"com.heytap.health"` |
| `versionCode` | 生效版本号的 `int` 形式 |
| `domain`、`subDomain` | `"navigation"` |
| `action` | `"pantanal.intent.prompt.NAVIGATION_PROMPT_V6"` |
| `size` | `9` |
| `score` | 字符串 `"10.1"` |
| `support_entry` | `2048` |
| `timestamp`、`createTime`、`storeTime` | `decisionTime`（long） |
| `expireTime` | `0L` |
| `available`、`serviceCategory` | `1` |
| `channelType` | `2` |
| `platformVersion` | `2000000` |
| `cardType`、`intentSrc`、`cannotReduceRecommend`、`intentCategory`、`forceRebuildSeedling`、`rebootClean`、`seedlingType`、`useTemplate`、`sortable`、`encrypt_mark`、`isSupportMultiInstance`、`isParamsSendToSeedling` | `0` |
| `param`、`capabilityID`、`name`、`url`、`policyName`、`seedlingUiPolicy`、`seedlingCardOptions`、`businessData`、`intent_params`、`extInfo`、`utrace_context`、`card_configs`、`sgExtraInfo` | `""` |

### 4.3 `call()` 方法

入口先检查 `permitted(false) && nativeEnabled()`，不通过返回 `null`。

| 方法 | 参数 | 返回 |
|---|---|---|
| `miumsGetState`、`miumsClear`、`miumsRefresh` | 无 | `result, active, uiData, generation, decisionTime, deadline, instance, instanceTime, digest`。`instance` 是 `"nav-" + decisionTime` 或空串 |
| `miumsSetState` | `arg` 是 JSON `{"active":bool 可选, "deadline":long 可选, "uiData":"<UIData 字符串>"}`，总长不超过 160000 | 成功返回上面的状态包；失败只返回 `result=false`。`active=false` 等同 `miumsClear` |
| `miumsSubscribe` | extras 必填 `session, subscriber, serviceId, serviceInstanceId, channelId, nonce`，非空且不超过 256 字符 | 成功 `result=true, status="ACTIVE", token, leaseMs=15000`；失败 `result=false, status` 为 `INVALID`、`UNSUPPORTED_SERVICE`、`INACTIVE` 或 `STALE_INSTANCE` |
| `miumsPollDelivery` | extras 必填 `token, session` | `result, status, token, retryAfterMs`；有记录时附 `serviceId, serviceInstanceId, generation, digest, attempts`；`DELIVERY` 时附 `uiData`。状态为 `DELIVERY`、`WAIT`、`CONFIRMED`、`EXHAUSTED`、`UNKNOWN`、`CLOSED` 之一。缺参返回 `result=false, status=UNKNOWN`；账本给了 `DELIVERY` 但目标已不活跃时返回 `result=false, status=INACTIVE` |
| `miumsDeliveryResult` | extras 必填 `token, session, digest`；可选 `generation`、`result`、`ackCapable` | `result=true, status` 为 `UNKNOWN`、`STALE`、`CONFIRMED`、`RETRY`、`AWAITING_ACK` 之一 |
| `miumsAck` | extras 必填 `token, session, digest`；可选 `generation` | `result=true, status` 为 `UNKNOWN`、`STALE`、`CONFIRMED` 之一 |
| `miumsReconnect` | extras 必填 `session`；可选 `token` | `result=true, count` |
| `miumsUnsubscribe` | extras 必填 `token, session` | `result=true, removed` |
| `miumsListSubscriptions` | 无 | `result=true, subscriptions("<JSONArray 字符串>"), revision` |
| `miumsSetUpk`、`miumsClearUpk` | 需要管理员身份。`miumsSetUpk` 的 `arg` 是 JSON `{"data":"<base64>", "version":long 可选}` | `miumsSetUpk` 成功返回 `result, version, bytes, hash`；失败 `result=false, error`。`miumsClearUpk` 成功 `result=true` |
| `queryFluidCloud` | extras 可选 `serviceIds`（可迭代对象） | 只有 `fluidCloudResult` 一个键，值是 JSON 数组字符串：传入的每个服务号一项 `{"serviceId":"…","serviceSwitch":n}`，高德为 `1`，其他为 `0`；不传时是 `[]` |
| 方法名含 `support` 或 `fluid` 的其他方法 | — | `is_fluid_cloud_support`、`is_seedling_card_support`、`is_seedling_intent_support`、`isSeedlingCardSupport`、`isSeedlingIntentSupport`、`result` 六个键全为 `true` |
| 其他未知方法 | — | `result=false, code=0` |

`permitted(admin)`：调用方是自身 UID、root（0）或 shell（2000）时放行；否则 `admin` 请求一律拒绝，普通请求只放行包名和 UID 都是 `com.heytap.health` 的调用方。

### 4.4 持久化

| 文件 | 键与布局 | 归属 |
|---|---|---|
| `ui_mirror` | `enabled`（默认 true）、`native_seedling`（默认 false） | 模块进程，全局开关，不动 |
| `virtual_ums_state` | `active`、`uiData`、`generation`、`decisionTime`、`deadline`，每次写入先 `.clear()` | 模块进程，阶段 1 改布局 |
| `virtual_ums_subscriptions` | `records`：JSON 数组，每项 16 个键 `token, session, subscriber, serviceId, instance, channel, nonce, generation, digest, attempts, confirmed, nextAttemptAt, leaseUntil, lastSeenAt, createdAt, ackedAt` | 模块进程，**格式不动** |
| `virtual_ums_upk_override` | `version`（long） | 模块进程，阶段 1 改布局 |
| `files/virtual_ums/` 下的 UPK | 内置模板落盘文件和覆盖文件 | 模块进程 |
| `miums_local_snapshot` | `uiData, generation, instance, deadline, digest`，整文件清空重写 | `:transport`，不动 |
| `miums_card_cleanup` | `amap_card_sweep_through` | `:transport`，不动 |

### 4.5 日志

标签：`OHealthBridge.VirtualUms`、`OHealthBridge.NativeSeedling`、`OHealthBridge.MiUms`，以及 `Diag.record("native_seedling", …)`。文档和历史验证记录靠 grep 这些字符串核对，例如：

- `channel ready`、`channel destroyed`、`subscribed`、`subscribe rejected`
- `inject … governor=ums`、`inject … governor=local`
- `snapshot mode=… source=… end=… generation=… provider=…`
- `cleared pending=…`、`deferred clear delivered`、`provider recovered`、`watch online, local redelivery armed`、`watch reconnect redelivery`、`stale cards removed=…`
- `initial data attached`、`standard watch data delivered`、`per-card engine`
- `decision sid=…`、`subscription registered`、`upk row sid=…`、`state restored`、`subscriptions restored`

## 5. 阶段 1：Provider 按服务号存状态

### 5.1 新增类型

都在 `src/dev/ohealth/bridge/miums/` 包内，包私有。

```java
/** 已登记业务的静态描述与逐帧策略。实现必须无状态、线程安全。 */
interface UmsBusiness {
    /** 决策行 serviceId，同时是状态、订阅、UPK 的主键。两个进程都会读。 */
    String serviceId();
    /** 实例号前缀，与 decisionTime 拼成 serviceInstanceId。两个进程都会读。 */
    String instancePrefix();
    /** 决策列 action、domain、subDomain。 */
    String action();
    String domain();
    /** 校验一帧 UIData 并给出存活时长和模板变体；不合法抛 IllegalArgumentException。仅模块进程调用。 */
    Frame accept(String uiData) throws Exception;
    /** 某模板变体的内置 UPK。变体未知时抛 IllegalArgumentException。仅模块进程调用。 */
    Upk upk(String variant);

    final class Frame { final long ttlMs; final String variant; /* 构造器省略 */ }
    final class Upk { final long version; final String asset; final String file; /* 构造器省略 */ }
}
```

**`NavigationBusiness`**（新文件）实现 `UmsBusiness`，把导航的常量从 `VirtualUmsProvider` 搬过来：

- `serviceId()` 返回 `"536879184"`；`instancePrefix()` 返回 `"nav-"`；`action()` 返回 `"pantanal.intent.prompt.NAVIGATION_PROMPT_V6"`；`domain()` 返回 `"navigation"`。
- `accept()` 原样照搬 `applyState()` 里 `:359-371` 的校验：
  - 解析出 `ui_data` 和 `options`；`primaryInfo` 去空白后非空；`pageId` 等于 `"pages/index"`；`dataSourcePkgName` 缺省为 `"com.autonavi.minimap"` 且必须等于它。
  - `transit` 为 `ui_data.mode == 103`；`ttlMs` 为 `ui_data.ended` 时 `3000L`，否则 `120000L`；`variant` 为 `"transit"` 或 `"standard"`。
- `upk("standard")` 返回版本 `1000004`、asset `miums/upk/536879184_standard_custom.upk`、文件 `536879184_standard_custom.upk`。
- `upk("transit")` 返回版本 `1000010`、asset `miums/upk/536879184_transit_lite.upk`、文件 `536879184_transit_lite.upk`。

**`ServiceState`**：每个登记的业务一份，所有字段只在 `STATE_LOCK` 内读写。作为 `VirtualUmsProvider` 的包私有嵌套类即可。

```java
static final class ServiceState {
    final UmsBusiness business;
    final Runnable expire;        // 投递到 TIMER，到期只重置本业务
    boolean active;
    String uiData;
    String digest;
    long generation;
    long decisionTime;
    long deadline;
    String variant;               // 最近一帧的模板变体
    long overrideVersion;         // 0 表示没有覆盖包
}
```

**登记表**：`BUSINESSES` 是 `LinkedHashMap<String, UmsBusiness>`，`STATES` 是 `LinkedHashMap<String, ServiceState>`，都在静态初始化里只登记一个 `NavigationBusiness`。`DEFAULT_SERVICE_ID` 取高德的服务号，供不带服务号的旧调用使用。

### 5.2 Provider 逐项改法

| 方法 | 改法 |
|---|---|
| `expire()` | 改成 `expire(ServiceState s)`，逻辑不变。无参调用点共十处：`:92`、`:167`、`:304`、`:392`、`:707`、`:731`、`:768`、`:787`、`:802`、`:827`，另有 `:613` 一处内联的到期检查。`:392` 在 `applyState()` 里，只对本业务调 `expire(s)`；其余都改调 `expireAll()`：遍历 `STATES`，有任意一个被重置才 `notifyDecision` 一次 |
| `resetState()` | 改成 `resetState(ServiceState s)`：只关本业务的订阅、清本业务的状态、移除本业务的过期回调、代次加一、持久化。`setEnabled(false)` 时遍历全部业务 |
| `loadState()` | 按第 5.4 节读新布局并做迁移，为每个业务填 `ServiceState`。`variant` 从持久化值恢复，缺失时用 `accept()` 重算 |
| `loadSubscriptions()` | `:235` 改成：遍历 `STATES`，对不活跃的业务 `closeService(sid, null)`。恢复出来的记录里如果有服务号未登记的，可以一并 `closeService(那个服务号, null)`（防御性清理，可选；对高德是空操作） |
| `persistState()` | 改成按业务写一个键，见第 5.4 节。**不能再用 `.clear()`** |
| `navigationDecision()` | 改名 `decisionCursor()`：按登记顺序遍历 `STATES`，每个 `active` 且 `uiData` 非空的业务加一行 |
| `applyState()` | 解析出可选的 `serviceId` 后查登记表，未登记返回 `result=false`。把校验、时限、变体交给 `business.accept()`。状态转移逻辑原样保留，只是操作对象换成该业务的 `ServiceState` |
| `decisionValue()` | 增加业务和状态两个参数：`serviceId`、`instanceId`、`action`、`domain`、`versionCode` 取自业务和状态，其余列保持第 4.2 节的取值 |
| `statisticsQuery()`、`openFile()` | `<sid>` 改为查登记表 |
| `ensureNavigationUpk()` | 改名 `ensureUpk(ServiceState s)`：先看本业务的覆盖文件，再按 `s.variant` 取 `business.upk(variant)` 的内置模板 |
| `effectiveVersion()`、`isTransitUi()` | 改成读 `ServiceState`：`overrideVersion != 0` 时取它，否则取当前变体的内置版本。在 `STATE_LOCK` 内取值后再使用。`isTransitUi()` 并入 `accept()` |
| `navigationTarget()` | 改名 `target(ServiceState s, long now)`，实例号用 `business.instancePrefix() + decisionTime` |
| `subscribeChannel()` | `:705` 改成查登记表，未登记仍返回 `UNSUPPORTED_SERVICE`。检查顺序不变：参数合法性、服务号已登记、`expire`、实例号匹配、登记 |
| `pollDelivery()` | 先用 `SUBSCRIPTIONS.serviceIdOf(token, session)` 取令牌所属服务号，再用该业务的目标调账本。取不到时返回 `UNKNOWN`，与账本现在的行为一致 |
| `fluidSwitchResult()` | 已登记的服务号都返回 1 |
| `installUpkOverride()`、`clearUpkOverride()` | 见第 5.4 节 |

`applyState()` 里这几处容易改错，要保持原样：

- `deadline = min(now + ttl, 传入的 deadline，缺省 now + ttl)`，`deadline <= now` 则拒绝。
- `restart = transition || engineChanged`，其中 `transition = !active || now >= deadline`，`engineChanged = 新变体 != 旧变体`。
- `restart` 时关闭本业务订阅并刷新 `decisionTime`；`restart` 或 `uiData` 有变化时代次加一。
- `persistState` 和 `expire` 在状态锁内、锁外的位置照旧；只在 `restart` 时 `notifyDecision`。

### 5.3 协议扩展：可选的 `serviceId`

原则：所有现有调用方都不带服务号，必须继续落到高德。

| 方法 | 扩展 |
|---|---|
| `miumsGetState`、`miumsClear`、`miumsRefresh` | `extras` 可带字符串 `serviceId`。`extras` 为 `null` 时取缺省值 |
| `miumsSetState` | `arg` JSON 可带 `serviceId`。未登记的服务号返回 `result=false` |
| `miumsSubscribe` | 已带 `serviceId`，语义不变，只是改为查登记表 |
| `miumsPollDelivery`、`miumsDeliveryResult`、`miumsAck`、`miumsReconnect`、`miumsUnsubscribe` | 不变。按令牌所属业务处理 |
| `miumsSetUpk` | `arg` JSON 可带 `serviceId` |
| `miumsClearUpk` | `extras` 可带 `serviceId` |
| 状态包 | 新增键 `serviceId`。只增不改，现有客户端会忽略它 |

写一个 helper 统一解析，别在每个分支里各写一遍：参数来源是 `Bundle extras` 或 JSON 的 `serviceId`，缺失或空白时取 `DEFAULT_SERVICE_ID`。

### 5.4 持久化与迁移

**`virtual_ums_state`**

- 新布局：每个业务一个键 `state_<serviceId>`，值是 JSON 字符串 `{"active","uiData","generation","decisionTime","deadline","variant"}`。
- 写入用 `edit().putString(key, json).commit()`。重置时照旧写入一份 `active=false` 的状态（代次保留），不 `remove` 这个键，更不要 `.clear()` 整个文件。
- 迁移（在 `loadState()` 里做一次）：若 `state_<高德服务号>` 不存在，而旧键 `active`、`uiData`、`generation`、`decisionTime`、`deadline` 存在，就把它们当作高德的状态读入，写入新键，再移除这五个旧键。新旧都在时以新键为准。
- 把编码、解码、迁移判断写成不依赖 `android.*` 的纯函数（例如 `ServiceStateCodec`），这样能在 JVM 测试里覆盖。

**`virtual_ums_upk_override`**

- 新布局：每个业务一个键 `version_<serviceId>`。
- 迁移：旧键 `version` 存在且不等于高德 standard 变体的内置版本 `1000004` 时，视为高德的覆盖版本，写入新键并删除旧键；等于 `1000004` 时视为没有覆盖，直接删除旧键。
- 覆盖文件名改成 `<serviceId>_override.upk`。高德的文件名本来就是 `536879184_override.upk`，文件不需要迁移。

**`installUpkOverride()` 的细节**

- 缺省版本号 = 已有覆盖版本，否则 standard 变体的内置版本，再加 1。结果与现在一致，都是 `1000005`。
- 拒绝规则保持现状：只拒绝等于 `1000004` 的版本；版本范围检查（正整数、不超过 `Integer.MAX_VALUE`）和 `700000` 字符的大小上限照旧。公交内置版本 `1000010` 不拦是已知问题，见第 12 章，本次不改。
- `validateUpk()`、大小限制、临时文件加改名的写法、安装后 `notifyDecision` 都不动。

### 5.5 并发与锁

- **继续用单一的 `STATE_LOCK`**，不要拆成每业务一把锁。
- 锁序保持现状：`STATE_LOCK` 在外，账本的内部锁和 `SUBSCRIPTION_PERSIST_LOCK` 在内。任何地方都不要在持有账本锁或持久化锁时去拿 `STATE_LOCK`。
- `UPK_HASHES` 现在是没有保护的 `HashMap`（`:79`），改成 `ConcurrentHashMap`。
- `:549`、`:578-579`、`:621` 这几处在锁外读全局状态，改造后在 `STATE_LOCK` 内把需要的值取到局部变量再用。
- `expire()` 会在 binder 线程被调用并操作主线程的 `TIMER`，这是现状，不要改。

### 5.6 账本只加一个只读访问器

`UmsSubscriptionLedger` 的状态机一行都不改，只加：

```java
/** 只读：返回令牌所属业务的服务号。令牌不存在或会话不符返回 null。 */
synchronized String serviceIdOf(String token, String session) {
    Record record = token == null ? null : records.get(token);
    return record != null && record.session.equals(session) ? record.serviceId : null;
}
```

`pollDelivery()` 靠它把令牌映射回业务。在 `UmsSubscriptionLedgerTest` 里补几条检查（见 9.2），并在 `tests/miums/UMS_SUBSCRIPTIONS.md` 里记一笔。

## 6. 阶段 2：`:transport` 进程的接入缝

### 6.1 目标与边界

目标：`NativeSeedlingClient` 的公开入口和常量里不再有导航；导航的东西集中到 `NavigationDelegate`；通道准入按登记信息判断。

边界：

- 内部仍然一次只驱动一个活跃业务。`local`、`fingerprint`、`pendingWrite`、`pendingClear` 这些单例状态本阶段**不拆**，留给阶段 3。
- 不改 `pump()` 的流程，只改其中写死前缀的一处。
- 不动 `NavigationTransport` 和 `VirtualUmsBootstrap` 的渲染代码。

### 6.2 新增 `NavigationDelegate`

新文件 `miums/NavigationDelegate.java`，`public final`，构造器私有，全静态方法。它会被 `fluid` 包的 `AmapFluidBridge` 和 `HookEntry` 调用，所以 `install`、`publish`、`clear` 必须是 `public static`；`activeTransitSnapshot` 只被同包的 `VirtualUmsBootstrap` 调用，保持包私有。它复用 `NavigationBusiness` 的元数据，保证两个进程看到的服务号和前缀只有一个来源。

| 成员 | 来源 | 说明 |
|---|---|---|
| `install(ClassLoader, XposedInterface)` | `NativeSeedlingClient.install()` 的 `:129` | 调 `NavigationTransport.install`，并向 `SeedlingBusinesses` 登记本业务 |
| `public static publish(NavigationText, meters, seconds, progress, mode, ended, details, arrow, stages, index, source)` | `NativeSeedlingClient.publishNavigation()`（`:482-521`） | 签名与现在完全一致，`AmapFluidBridge` 只需把类名换掉。内部构造 `NavigationData`，再调通用的 `NativeSeedlingClient.publish(...)`。构造 `NavigationData` 不读共享状态，放到类锁之外没有影响 |
| `clear()` | `NativeSeedlingClient.clear()` 里的 `NavigationTransport.resetFeedback()` | 两步放在同一个 `synchronized (NativeSeedlingClient.class)` 块里，先 `resetFeedback()` 再 `clear()`。现在 `resetFeedback()` 是在 `clear()` 的类锁内执行的，这样写保持原有的相对顺序（`clear()` 本身是 `static synchronized`，可重入） |
| `activeTransitSnapshot()` | 原样搬过来（`:540-549`） | 只被 `VirtualUmsBootstrap` 的 `u0()` 调用。它用到客户端私有的 `call(String, String)`：把 `NativeSeedlingClient.call` 放宽为包私有，不要改成 `public` |

`NativeSeedlingClient` 新增通用入口：

```java
/**
 * 发布一帧。serviceId 标识业务；ttlMs 由业务给出；describe 只用于拼日志。
 * 返回 false 表示通道 hook 未装上或帧无效，与现在 publishNavigation 的语义一致。
 */
static synchronized boolean publish(String serviceId, String uiData, String fingerprint,
                                     long ttlMs, String describe)
```

`publish()` 的函数体就是现在的 `publishNavigation()` 去掉 `NavigationData` 的构造：

- 时限：结束态 3000 毫秒、进行中 120000 毫秒，由委托换算成 `ttlMs` 传进来。
- 30 秒去重窗口、Provider 失联时先存本地快照、恢复后的重连标记，全部原样保留。
- 日志 `snapshot mode=… source=… end=… generation=… provider=…` 改成 `"snapshot " + describe + " generation=… provider=…"`，委托传入 `describe = "mode=… source=… end=…"`，拼出来的字符串必须与现在逐字相同。

### 6.3 新增 `SeedlingBusinesses`（`:transport` 侧的登记表）

```java
final class SeedlingBusinesses {
    static final class Entry {
        final String serviceId;
        final String instancePrefix;
        final int[] cardTypes;   // CardViewInfo.getType() 取这些值时属于本业务
    }
    static void register(Entry entry);
    /** 按服务号或卡型找业务；都匹配不上返回 null。 */
    static Entry forCard(String serviceId, int cardType);
    static Entry forService(String serviceId);
}
```

`forCard` 的判定必须与现在 `callback()` 的写法等价：服务号非空时只按服务号匹配；服务号为空时只按卡型匹配。`NavigationDelegate.install()` 登记的是 `("536879184", "nav-", [536879184])`，所以对高德的结果与现在完全相同。

### 6.4 `NativeSeedlingClient` 的改动

| 位置 | 改法 |
|---|---|
| `SERVICE_ID`（`:45`） | 删除 |
| `install()`（`:129`） | 删除对 `NavigationTransport.install` 的调用，移到 `NavigationDelegate.install()` |
| `Endpoint` | 加 `final String serviceId` |
| `Snapshot` | 加 `final String serviceId` 和 `final String instancePrefix`。服务号取状态包里的 `serviceId`，缺失时取高德；前缀用 `SeedlingBusinesses.forService(serviceId)` 查。查不到说明业务没登记，该快照视为无效，并打一条 `unknown service` 日志便于定位 |
| `callback()`（`:255-270`） | 读服务号时保留“读不到或为空”的分支，改调 `SeedlingBusinesses.forCard(serviceId, type)`，返回 `null` 就不认。callbackId 格式不变 |
| `matches()`（`:276`） | `"nav-" + state.instance` 改成 `state.instancePrefix + state.instance` |
| `channelReady()`（`:288,306-307`） | 目标实例号用 `state.instancePrefix + state.instance`；新建端点时带上 `state.serviceId` |
| `register()`（`:752`） | `serviceId` 改用 `endpoint.serviceId` |
| `pump()`（`:910`） | 重绑时的目标实例号改用 `state.instancePrefix + state.instance` |
| `publishNavigation()`、`activeTransitSnapshot()` | 移到 `NavigationDelegate` |
| `clear()`（`:524`） | 删除 `NavigationTransport.resetFeedback()` 这一行 |
| `publish(...)` | 新增，见 6.2 |

### 6.5 调用方改动

| 文件 | 改法 |
|---|---|
| `fluid/AmapFluidBridge.java:427` | `NativeSeedlingClient.publishNavigation(...)` 改成 `NavigationDelegate.publish(...)`，实参不变 |
| `fluid/AmapFluidBridge.java:372,417,446` | `NativeSeedlingClient.clear()` 改成 `NavigationDelegate.clear()` |
| `miums/VirtualUmsBootstrap.java:460` | `NativeSeedlingClient.activeTransitSnapshot()` 改成 `NavigationDelegate.activeTransitSnapshot()` |
| `HookEntry.java:244` | 在 `NativeSeedlingClient.install(cl, this)` 之后紧接着加 `dev.ohealth.bridge.miums.NavigationDelegate.install(cl, this)`，仍排在 `AmapFluidBridge.installNative` 之前 |

### 6.6 本阶段允许残留的导航专用代码

下面这些故意不动，不要顺手“通用化”：

- `sweepStaleAmapCards()` 和 `pendingStaleCleanupCardId`：高德旧卡清扫，在 `pump()` 里触发。
- `hookInitialData()` 里写死的 `pages/index`。
- `WORKER` 的线程名 `MiUMS-navigation`。
- `local` 等单例状态。
- `NavigationTransport`、`VirtualUmsBootstrap` 的全部渲染代码。

## 7. 阶段 3（暂缓）：`:transport` 进程多业务并发

只在第二个业务进来时做。届时需要：

- 把 `local`、`fingerprint`、`lastSave`、`pendingWrite`、`pendingClear`、`umsReconnectNeeded`、`rebindEndpointsToActive` 收进按服务号索引的状态对象；`providerDown`、`connected` 和两个待办队列保持全局。
- `pump()` 按业务循环；端点表、本地快照文件按服务号分份。
- `VirtualUmsBootstrap` 的 `u0()` 现在没有实例参数，只有一个全局公交标志（`:457-473`）。要改成按当前实例的服务号选引擎。
- 帧有效期现在有两处上限约 125 秒：Provider 的 `expire()` 和客户端的 `Snapshot.valid()`。需要长时间存活的业务（例如出发前几小时的行程提醒）要一起调整。
- 同一业务多个实例（交接包里 12306 有“行程提醒 1 / 2”两个卡槽）也在这一步考虑。

## 8. 实施步骤

每一步做完都要能编译。改动留在工作区里，不 `git commit`，除非维护者授权。

### S0 准备与基线

1. 读 `AGENTS.md`、`tests/miums/VIRTUAL_UMS.md` 的“2.100.x 当前实现”、`tests/miums/UMS_SUBSCRIPTIONS.md`、`CHANGELOG.md` 顶部。
2. 做远端同步检查并记录结果。
3. 运行 `git status`，确认未提交清单与 2.1 一致。记下这份清单，交付时对照。
4. 按 9.3 确定测试运行方式，把现有测试原样跑通，记下各测试的检查数作为基线。`CHANGELOG.md:16` 记的总量是 456 项（2.100.26 那一轮）；2.100.27 那一轮只跑了设置页调用范围 10 项和订阅账本 136 项（`CHANGELOG.md:7`）。

### 阶段 1

| 步骤 | 改动 | 自检 |
|---|---|---|
| S1 | 新增 `UmsBusiness.java`、`NavigationBusiness.java`；新增 `tests/dev/ohealth/bridge/miums/UmsBusinessTest.java`（用例见 9.2） | 编译通过；新测试通过 |
| S2 | 新增 `ServiceState`、登记表；把 `effectiveVersion`、`navigationDecision`、`navigationTarget`、`ensureNavigationUpk`、`statisticsQuery`、`openFile`、`fluidSwitchResult`、`subscribeChannel` 改成读 `ServiceState`。此时协议还没加服务号，行为不变 | 编译通过；`grep` 不到 `sActive`、`sUiData`、`sGeneration`、`sDecisionTime`、`sDeadline`、`sDigest`、`sTransitMode`、`sUpkVersion` |
| S3 | 协议加可选 `serviceId`（5.3） | 不带服务号的旧调用结果与改造前一致；状态包多了 `serviceId` 键 |
| S4 | `expire`、`resetState`、`setEnabled(false)` 按服务号 | 编译通过；逻辑对照 5.2 的表逐项核对 |
| S5 | 持久化新布局与迁移（5.4），编解码写成纯函数并加测试 | 迁移用例通过：旧布局、新布局、新旧并存三种输入 |
| S6 | 账本加 `serviceIdOf` 并补测试；`pollDelivery` 改用它；`loadSubscriptions` 泛化 | `UmsSubscriptionLedgerTest` 全部通过，含新增用例 |
| S7 | UPK 覆盖按服务号（5.4） | `tests/miums/push_upk.py` 的调用方式不变即可工作（实机验证留到授权构建后） |
| S8 | 文档同步：`UMS_SUBSCRIPTIONS.md` 补可选 `serviceId` 和 `serviceIdOf`；`VIRTUAL_UMS.md` 的“2.100.x 当前实现”加一段说明。`CHANGELOG.md` 等维护者定版本后再写 | — |

### 阶段 2

| 步骤 | 改动 | 自检 |
|---|---|---|
| S9 | 新增 `SeedlingBusinesses`、`NavigationDelegate`；客户端加通用 `publish`，删 `publishNavigation`、`activeTransitSnapshot`、`SERVICE_ID` | 编译通过；`NavigationData` 一行没动 |
| S10 | `Endpoint`、`Snapshot` 加服务号；`callback`、`matches`、`channelReady`、`register`、`pump` 改用登记信息（6.4） | 新增的准入用例通过 |
| S11 | 调用方五处（6.5） | 编译通过 |
| S12 | 全量编译、全部 JVM 测试、静态自检（9.4） | 全部通过并记录数字 |

### 编译自检（不签名、不打包）

`build.sh` 一上来就 `rm -rf build`，并且没有签名环境就不编译，所以不要用它做编译检查。在仓库外的临时目录照 `build.sh:100-145` 的做法做：

1. 下载四个依赖并按脚本里的 SHA-256 校验（`build.sh:102-114`）：DexKit 2.3.1、FlatBuffers 23.5.26、libxposed service 与 interface 102.0.0。
2. 依次编译 `apistub/`、`camera/aidl` 的生成物、`camera/src`（Kotlin，编译器在 `%USERPROFILE%\.gradle\wrapper\dists` 下的 `kotlin-compiler-embeddable-1.9.23.jar`，见 `build.sh:11-17`）、`src/`。
3. 模块源码的 javac 参数照 `build.sh:141-145`：`-encoding UTF-8 -source 8 -target 8 -bootclasspath android.jar -classpath <apistub>;<obj>;<kotlin-stdlib>;<dexkit>;<flatbuffers>;<service>;<interface> -nowarn`。
4. 用完删除临时目录，并按机器清理习惯报告下载了什么、删了什么。

## 9. 测试计划

### 9.1 现有 JVM 测试钉死的签名

仓库的测试不是 JUnit：每个类有 `private static int checks`、抛 `AssertionError` 的 `check(boolean)` 和 `main`，末行打印 `"XxxTest checks=" + checks`。它们与被测类同包，访问包私有成员。

| 测试 | 用到的签名与成员 |
|---|---|
| `MiUmsTest` | `new NavigationData(String title, String detail, int meters, int seconds, int progress, int mode, boolean ending, JSONObject fields, byte[] arrow, String stages, int index, String source, long now)`，读包私有字段 `json`、`fingerprint`。构造器内部会调 `AmapFluidBridge.formatRemaining(int,int)`（`fluid/AmapFluidBridge.java:1275`），所以测试类路径要有 fluid 包的编译产物 |
| `MiUmsTest` | `new FluidFeedbackPolicy()`、`onStandard(boolean)`、`reset()` |
| `MiUmsTest`、`UmsSubscriptionLedgerTest` | `UmsSubscriptionLedger` 的 `subscribe`、`poll`、`deliveryResult`、`acknowledge`、`reconnect`、`unsubscribe`、`closeService`、静态 `digest`、`backoffMs`，以及 `revision`、`pruneExpired`、`snapshot`、`checkpoint`、`replaceAll`；读 `Poll.status/record/retryAfterMs`、`Record.token/attempts/confirmed/expectedDigest`，并直接写 `record.confirmed` |
| `AmapMessageTest` | `AmapMessageParser.parse`、`AmapMessageParser.navigationIcon`；`new AmapSceneData(…)` 和 `end(…)`；`new AmapNavigationSession(…)`；`new NativeStartRetry(…)` |
| `FluidAuditTest` | `FocusFluidCards.Card`、`FocusFluidCards.cardId`；`new FluidTemplateSpec(…)`；`PickupCardHelper.Assets`、`PickupCardHelper.findCodeInText`；`new FocusData(…)`；`DexKitResolver`；`OHealthCompat.converter`。源码引用了 `android.os.Bundle` |
| `FluidSettingsHooksTest` | `FluidSettingsHooks.isSettingsQuery(StackTraceElement[])`；第 24 行的类名串 |

此外还有 `tests/dev/ohealth/bridge/battery/ChargeCycleTest.java` 和 `tests/dev/ohealth/bridge/watchcard/WatchPolicyTest.java`，与本次改动无关，但“全部 JVM 测试通过”要包含它们。`tests/miums/MiUmsProbe.java` 是隔离实验用的探针，不是测试，也不进入构建。

`VirtualUmsProvider`、`NativeSeedlingClient`、`NavigationTransport`、`VirtualUmsBootstrap` 目前没有任何 JVM 测试，只被编译。本次不要求给它们补测试，但要把纯逻辑抽出来测（见 9.2）。

### 9.2 新增用例

都放进 `tests/dev/ohealth/bridge/miums/UmsBusinessTest.java`，沿用 `main` 加 `check` 的写法。

`NavigationBusiness`：

- 元数据：服务号、前缀、action、domain。
- `accept()`：步行和骑行（`mode` 为 101、102）、驾驶（111、113）、缺省（0）都返回时限 120000、变体 `standard`；`mode` 为 103 返回变体 `transit`；`ended` 为 true 返回时限 3000。
- `accept()` 的拒绝：`primaryInfo` 为空或只有空白、`pageId` 不是 `pages/index`、`dataSourcePkgName` 不是高德，都抛 `IllegalArgumentException`；`dataSourcePkgName` 缺省时通过。
- `upk()`：两个变体的版本号、asset 路径、文件名；未知变体抛异常。

持久化编解码（如果按 5.4 抽成了纯函数）：

- 编码再解码，各字段一致。
- 旧布局的五个键能迁移成高德的状态。
- 新旧键并存时以新键为准。

账本：

- `serviceIdOf`：令牌和会话都对时返回服务号；会话不对、令牌不存在、`unsubscribe` 之后都返回 `null`。
- 两个不同服务号的记录互不影响：对其中一个 `poll`，另一个的记录不变。

`:transport` 侧的 `SeedlingBusinesses.forCard`（阶段 2）：

- 服务号 `536879184`、卡型任意：认。
- 服务号为空、卡型 `536879184`：认。
- 服务号为空、卡型是别的数：不认。
- 服务号是别的、卡型是 `536879184`：不认。

### 9.3 测试怎么跑

**仓库里没有记录。** 没有测试脚本，`build.sh`、`build.ps1`、`AGENTS.md` 都不引用 `tests/`，`CHANGELOG` 只记了检查数。这是实现者在 S0 要先补上的事。已知约束：

- 编译需要 `android.jar`：取 `ANDROID_HOME`（本机是 `D:\android-sdk`）或工作区的 `analysis/tools/android-sdk`，见 `build.sh:7-9`。里面是抛 `Stub!` 的桩。另外还需要 9.1 列出的同包依赖。
- 运行时 `org.json` 必须有真实实现，`android.jar` 里的桩不行。
- `UmsSubscriptionLedgerTest` 是纯 Java；`MiUmsTest` 和新增的 `UmsBusinessTest` 只需要真实的 `org.json`。
- `FluidAuditTest` 等引用了 `android.os.Bundle`、DexKit 等运行期依赖，桌面 JVM 上能不能跑需要实测。跑不了的就只在设备上跑，并在记录里写明。

两个候选做法，二选一验证，然后把确切的命令、类路径、依赖的 SHA-256 记录到 `tests/` 下的说明里：

- **桌面 JVM**：按“编译自检”的方式把 `src/` 和 `tests/dev/` 编译到临时目录，运行时类路径加上 `android.jar` 和一份 `org.json` 的实现。
- **设备上的 ART**：把测试类和模块类转成 dex，用 `adb shell` 运行。系统自带真实的 `org.json` 和 `android.*`。

不要把下载的 jar 放进仓库；用完清理。

### 9.4 静态自检

- 在 `src/` 下搜索 `536879184` 和 `"nav-"`，只允许出现在：`NavigationBusiness.java`、`NavigationDelegate.java`、`NavigationTransport.java`、`VirtualUmsBootstrap.java`、测试和文档。
- `VirtualUmsProvider.java` 里没有对 `virtual_ums_state` 的 `.clear()`。
- `UPK_HASHES` 是并发容器。
- `call()` 的每个分支在 `permitted` 和 `nativeEnabled` 不通过时仍然返回 `null`。
- 状态包的键是改造前的超集。
- 对比改造前后的日志字符串：`log("…")`、`Log.i(TAG, "…")`、`Log.w(TAG, "…")` 里改造前存在的字符串都还在。
- `git diff --stat` 只涉及本文列出的文件，加上 2.1 里原有的未提交改动。

### 9.5 实机回归（维护者授权构建之后）

改造前后各采一次基线做对比。采集命令（shell 身份在 `permitted` 放行范围内）：

```sh
adb shell content query --uri content://com.oplus.pantanal.ums.decision/services
adb shell content query --uri content://com.oplus.pantanal.ums.statictis/upk/536879184
adb shell content call --uri content://com.oplus.pantanal.ums.statictis --method miumsGetState
adb shell content call --uri content://com.oplus.pantanal.ums.statictis --method miumsListSubscriptions
```

回放输入可以用交接包 `assets/uidata-samples/` 里的导航帧，经 `inspect_native_payload.py --wrap-ui --state-out` 生成。

回归场景，按 `VIRTUAL_UMS.md`“2.100.x 当前实现”逐条对：

1. 步行、骑行、驾车各一次：首卡、同卡更新、结束后撤卡。引擎应为 Standard。
2. 公交、地铁：首卡、同卡更新、结束后撤卡。引擎应为 Lite。
3. 同一次行程里 Standard 与 Lite 切换：先撤旧卡再建新卡。
4. 快速重开导航：旧卡被清扫，不残留。
5. 手表断开再连接：当前帧补发。
6. 强停模块进程再恢复：本地快照降级投递不中断，恢复后重新同步。
7. 重启 OPPO 健康：新会话重新登记。
8. 高德被杀或停止更新：到期后旧卡被移除。进行中的帧时限是 120 秒，结束帧是 3 秒。
9. 覆盖安装（从旧布局升级）时正在导航：状态迁移后通道仍然匹配。
10. 日志里第 4.5 节列的字符串都能照常看到。

## 10. 验收标准

- 阶段 1 完成的标志：
  - `VirtualUmsProvider` 里不再有 3.1 表中列出的全局单槽状态。
  - 不带服务号的全部 `call` 方法和查询，返回值与改造前一致；唯一差别是状态包多了 `serviceId` 键。
  - 旧持久化布局能迁移；新布局能正常读回。
  - 新增和原有的 JVM 测试全部通过，数字已记录。
- 阶段 2 完成的标志：
  - `NativeSeedlingClient` 里搜不到 `536879184`、`"nav-"`、`NavigationText`、`NavigationTransport`、`activeTransitSnapshot`。
  - `AmapFluidBridge` 的导航行为不变，`MiUmsTest` 里钉死的 `NavigationData` 输出不变。
  - 第 4.5 节的日志字符串逐字保留。
- 全程：没有改版本号、构建脚本、Manifest；未提交清单是 2.1 的清单加上本次新增和修改的文件。

## 11. 风险与易错点

| 风险 | 说明 | 对策 |
|---|---|---|
| 单槽残留 | Provider 里只要漏掉一处全局状态，两个业务就会互相覆盖 | S2 的 `grep` 自检；代码评审时专门找静态可变字段 |
| 迁移丢状态 | 升级安装时正在导航，迁移后 `decisionTime` 变了会让已有通道全部失配 | 迁移必须原样保留五个值；补单元测试；实机场景 9 |
| 帧有效期上限 | Provider 的 `expire()` 和客户端的 `Snapshot.valid()` 都以约 125 秒为上限，新业务不能直接用长时限 | 记在阶段 3，本次不改 |
| 锁序 | `STATE_LOCK` 内会调账本和写盘，反过来就会死锁 | 5.5 的锁序写进代码注释 |
| 覆盖文件与版本不一致 | 缺省版本号的算法、拒绝规则都与现在强相关 | 5.4 的两条规则照抄，不要“优化” |
| 日志变了 | 文档和历史验证靠 grep 日志 | 9.4 的字符串对比 |
| 决策列类型 | `MatrixCursor` 按第一行推断类型，把 `score` 从字符串改成浮点就是行为变化 | 4.2 标明了类型 |
| 准入放宽 | `callback()` 改成查登记表后，若登记了多余条目就会认领别人的通道 | 登记表里只有高德一条；`forCard` 的用例覆盖“不认”的情况 |
| 测试编译失败 | 挪动类或收紧可见性会让同包测试编不过 | 2.3 的禁改名清单 |

容易写错的具体位置：

- `persistState()` 现在先 `.clear()`，新实现一定不能。
- 覆盖文件名 `<serviceId>_override.upk` 对高德恰好等于旧名，不要另外做文件迁移。
- `applyState()` 的拒绝路径只返回 `result=false`，不要改成带 `error` 的包。
- `expire()` 只在 `delay` 落在 `(0, 125000]` 时才重排，这个边界不要动。
- `notifyDecision` 只在 `restart`、重置、`miumsRefresh` 时发；高频帧更新不通知。

## 12. 可选的顺手修复（需维护者确认，不混进本次）

- `tests/miums/push_upk.py:70-72` 只拒绝版本 `1000004`，不拒绝公交内置的 `1000010`，推送时可能与内置公交模板撞号。
- `tests/miums/check_seedling.py` 核对插件启动顺序，它的方法特征没有标注来源版本；`tests/miums/README.md:68,324` 记录的签名基于 17.22.8，而内置插件自 2.100.10 起是 17.24.8（`CHANGELOG.md:86-88`），仓库里没有对新插件重跑它的记录。
- `tests/miums/FIND_UPK.md:292` 引用的 `scan_upk.py` 不在仓库里。
- `.local-verification/` 未被 `.gitignore` 覆盖，可以加进 `.git/info/exclude`。

## 13. 交付报告

按 `AGENTS.md` 第 8 节写，另外要写明：

- 做到了哪个阶段的哪一步。
- 没有升版本的原因（维护者指示本次不构建）。
- JVM 测试的运行方式和各类检查数，与基线数字的对比。
- 哪些只做了编译或静态检查、哪些实机验证过、哪些待验证。
- S0 记录的未提交清单与交付时的清单对比。

## 14. 未决事项（由维护者决定）

1. **版本号**。2.100.27（181）已装到维护者手机上但未提交。三个选项：
   - PATCH `2.100.28`（182）：当作既有功能的内部优化。纯重构推荐这个。
   - 并入 `2.100.27`：前提是认可已装机的同名包可以被内容不同的包替换。
   - MINOR `2.101.0`（182）：把多业务地基算作功能范围扩大。
2. **是否提交、怎么提交**。工作区里同时有 2.100.27 的未提交改动和本次改动，是否分成两个提交由维护者定。
3. **阶段 2 是否与阶段 1 同批**。
4. **测试运行方式记在哪里**。建议新建 `tests/README.md`。
5. **类名和文件名**。本文用的 `UmsBusiness`、`NavigationBusiness`、`ServiceState`、`NavigationDelegate`、`SeedlingBusinesses`、`UmsBusinessTest` 都可以改，定了之后同步本文。
