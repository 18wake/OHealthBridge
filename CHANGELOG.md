# 变更记录

## 2.107.5（257，修复强停高德不撤卡 & 地铁换乘进度条分色与三节点窗口对齐）

- **修复强停高德后手表卡片僵死残留（小米与非小米模式共用）**：
  - `AmapFluidBridge` 在健康 `:transport` 进程监听 `Intent.ACTION_PACKAGE_RESTARTED`（`package:com.autonavi.minimap`），收到强停广播后立即取消重试、重置 `AmapNavigationSession`、清理 `ExternalFeedSource` 高德缓存与高德打车状态并撤卡。
  - `AmapNavigationSession.removed()` 新增 `navNotification` 重载；`nativeMode` 下 `onNotificationRemoved` 对高德导航主通知（`id == 10000`、`ROUTE_CHANNEL_ID`、`CATEGORY_NAVIGATION` 或含 `miui.focus.param`，不含无关前台服务通知）即使 `notificationKey == null` 也触发 3s 短防抖撤卡。
  - `AmapNavigationSession.forceStopped(now)` 立即清空活跃会话并将 `lastEvent = now`，过滤早于强停时刻的在途广播且不影响重启后新会话。
- **地铁换乘进度条对齐 `public-transit1` 协议与诊断日志（A+B）**：
  - 第一层（`AmapTransitPhase` / `AmapSceneData` / `AmapMessageParser` / `ExternalFeedConverter`）：提取并归一化 `planData[].color`（回退 `bgColor` / `borderColor` / `lineColor`，忽略 `@` 语义色、透明及近白/近黑）写入 `details.transitColors`，与 `transitNodes` 下标 1:1 对齐。
  - 第二层（`NavigationData.transitView`）：对 >3 节点的换乘行程按当前进度生成最多 3 槽位滑动窗口，保留各线路真实颜色（步行中灰 `#8E95A2`、单线回退沿用原规则），补齐 `isTransfer` / `isTransferLine` / `nodeType` / `isCurrent` / `isCurStation`。
  - 第三层（`NavigationTransport`）：在 `converter native transit` 日志追加只读字段摘要（`cur`、`isCur`、`xferLine`、`names`、`colors`、`xfer`、`nTypes`），不改动转发数据。
- **DexKit 适配检查**：未新增任何宿主类/方法/字段 Hook，原有 Hook 与降级逻辑保持不变。
- **验证状态**：构建、官方 Release 同证书签名校验与主机 JVM 回归/联调均通过；强停高德撤卡、地铁换乘分色与三节点渲染及与 `MiUmsVerifier v0.3.5` 的非小米联调已在真机覆盖安装实测通过。

## 2.107.4（256，修复流体云二级页「非小米系统」卡片间距与文案排版）

- **修复卡片紧贴重叠与文案拥挤（`FluidPageBuilder`）**：
  - `Miuix.card(ctx)` 默认上下外边距为 `0dp`，`nonXiaomiCard` 紧接 `coreCard` 且无小节标题导致两张圆角卡片直接相贴；现为 `nonXiaomiCard` 增加 `12dp` `topMargin`。
  - 精简「非小米系统」开关副标题为「经 MiUmsVerifier 获取流体云，小米系统请保持关闭」，并精简各提供端错误状态文案以便 1–2 行内整齐换行；显式设置 `nonXiaomiRow` 与 `providerStatusView` 的 `MATCH_PARENT`/`WRAP_CONTENT` 布局参数，并为状态行添加 `2dp` 行间距。
- **严格隔离**：仅改动 `FluidPageBuilder.java` 与版本字段，未触及 `fluid/`、`miums/`、`feed/`、`assets/` 及 `MiUmsVerifier`。
- **验证状态**：Linux 编译（`UPK count: 18`、`Nav icon count: 24`）与官方 Release 签名一致性校验通过（`versionCode=256`, `versionName=2.107.4`）；实机 UI 间距与换行效果待覆盖安装复核。

## 2.107.3（255，小米系统方案同步地铁乘车大标题显示下一站名）

- **提取共用纯 Java 8 下一站工具（`AmapTransitPhase`）**：
  - 新增 `extractNextStationFromText`、`extractStationFromSubText`（排除 `7站`、时长、时刻及非站名关键词）、`stripRedundantNextStation` 与 `applyNextStationTitle`（仅在乘车且未偏航时生成 `<线路> · 下一站 <站名>` / `<线路> · 即将到达 <站名>`，幂等校验仅匹配完整前缀加站名，避免终点站方向文案误判）。
  - `ExternalFeedConverter.applyTransitNextStationTitle` 改为委托上述共用方法，使小米与非小米方案共享同一规则。
- **同步小米 HyperOS 第一层公交/地铁解析与跨源缓存**：
  - `AmapMessageParser`：`TRANSIT` `cardData` 分支新增 3 级 `nextStation` 提取（显式 JSON 键 → `subText` 纯站名 → `title`/`subTitleItems`/`remainMessage`/`tip` 文案正则），乘车且未偏航时提升至大标题并去除副标题重复站名；新增纯 Java `NextStationTracker`（`30s` 下一站缓存、`15s` 主通道保护期内原位补全但不刷新 `lastRichAtMs`，切段/非乘车/`end`/步行接管时清空）。
  - `AmapSceneData`：`fromNotification` 补充 `即将到达` 关键字；`infos` 分支同样提升 `nextStation` 至大标题并去重副标题。
  - `AmapSceneSource`：在 `sendTransit`、`send`（`TRANSIT` 及 `WALK` 接管）与 `emitEnd` 接入 `NextStationTracker`，未新增任何 DexKit Hook。
- **严格隔离**：第 2–4 层（`src/dev/ohealth/bridge/miums/*`、`Seedling*`、`Compat*`、`assets/miums/upk/*`）以及 `AmapTransitOwnership`、`AmapNavigationSession`、`AmapFluidBridge`、`AmapRouteSource`、`AmapLocalGuidance`、`AmapMessageSource` 均保持零改动。
- **验证状态**：
  - **已通过**：纯 Java 8 零 `android.*` 检查（`AmapTransitPhase`、`AmapMessageParser`、`ExternalFeedConverter`）；`TestOHealthFeedConsumer`、`TestAlignmentV2` 全通；Linux 编译（`UPK count: 18`、`Nav icon count: 24`）与官方 Release 签名一致性校验通过（`versionCode=255`, `versionName=2.107.3`）；仓库 JVM 单测 **17/20 通过（1290 项检查）**，其中 `AmapTransitStationTest` 由 68 项扩展至 **95 项全部通过**。
  - **未触及的既有基线差异**：`ExpressPickupTest`、`OfficialLiteSeedlingTest`、`TaobaoSeedlingTest` 3 项为上游基线既有断言差异（本轮未修改对应第 2–3 层代码）。
  - **待实机验证**：小米 HyperOS 实机覆盖升级后，验证地铁乘车大标题下一站显示、副标题去重、跨源 `route_notice` 补全以及步行/换乘/偏航边界表现。

## 2.107.2（254，修复非小米系统高德公交/地铁剩余时间、下一站大标题与导航通道优先级）

- **公交/地铁消费端幂等对齐（`ExternalFeedConverter`）**：
  - 在乘车阶段（`AmapTransitPhase.isRiding`）且未偏航时，幂等将 `nextStation` 提升至大标题（`<线路> · 下一站 <站名>` / `<线路> · 即将到达 <站名>`）。
  - 在副标题缺少时间文案且 `remainSeconds > 0`（未偏航）时，幂等追加 `剩余N分钟` / `剩余H小时M分钟`；同时兼容 `v0.3.3` 与 `v0.3.4` 提供端，`AmapSceneData.details` 白名单保持不变。
- **高德导航通道归属与防覆盖（`ExternalFeedSource`）**：
  - 按信封时间戳（`max(updatedAtMs, postTimeMs)`）维护活动高德导航通道归属（同时间戳优先 `TRANSIT` 优于 `DRIVE`），避免过期 CH2 驾车会话覆盖活动公交/地铁卡片或误发 `end` 撤卡。
- **严格隔离**：第一层小米 HyperOS 原有识别方案（`AmapRouteSource`、`AmapSceneSource`、`AmapMessageSource`、`AmapMessageParser`、`AmapLocalGuidance`、`AmapNavigationSession`、`AmapTransitOwnership`、`AmapTransitPhase`、`HyperOsFocusParser`、`FluidTemplateRouter`、`AmapFluidBridge`、`Baidu*`）以及第二～四层转发渲染代码均保持零改动。
- **验证状态**：
  - **已通过**：纯 Java 8 校验；主机 JVM 联调测试 `TestFeedProtocolV1`、`TestOHealthFeedConsumer`、`TestAlignmentV2` 全通；Linux 编译与官方 Release 签名一致性校验通过（`versionCode=254`, `versionName=2.107.2`）；仓库 JVM 单测 **17/20 通过（1269 项检查）**，覆盖全部高德/公交/MiUMS 回归测试。
  - **未触及的既有基线差异**：`ExpressPickupTest`、`OfficialLiteSeedlingTest`、`TaobaoSeedlingTest` 3 项为上游基线既有断言差异（本轮未修改对应第 2–3 层代码）。
  - **待实机验证**：从现有正式版覆盖升级以及与 `MiUmsVerifier v0.3.4` 在高德 `16.16.6.2013` 上的公交/地铁真机实测。

## 2.107.1（253，修复「非小米系统」MiUMS 提供端检测与高德全场景模板对齐）

- **修复 MiUMS 数据提供端「未检测到」与自动重连问题**：
  - `AndroidManifest.xml` 新增 `<queries>` 声明 `dev.miums.verifier`、`dev.miums.provider` 及 `dev.miums.provider.feed` authority，解决部分 ROM 应用列表可见性限制导致的误判。
  - `ExternalFeedClient` 不再在 `resolveContentProvider()` 返回空时直接中止，改为直接尝试 `acquireUnstableContentProviderClient` 并通过 `getCapabilities.providerPkg` 校验授信提供端；区分 `provider_start_blocked`、`provider_outdated`、`provider_unauthorized`、`provider_untrusted`、`provider_missing` 等具体原因，并新增有界指数退避自动重连（`5s → 15s → 30s → 60s`）。
  - `FluidPageBuilder` 按具体错误码展示可操作提示并支持点击重新检测；`ConfigActivity.onResume` 在流体云页自动刷新提供端状态，切换「非小米系统」时提示重启 OPPO 健康与高德地图。
- **对齐非小米外部获取层（第一层 `ExternalFeed*`）与第二层高德模板语义**：
  - `FeedProtocolV1` 同步新增 `AMAP_HOOK` 来源通道常量。
  - `ExternalFeedConverter.toAmapSceneData` 改为调用 11 参 `AmapSceneData` 构造函数：不再将路口距离 `distanceMeters` 误填入全程剩余距离 `meters`；驾车标题对齐 `<dist>后<op>`；补齐白名单 `details`（`source`、`icon`、`stepMeters`、`gpsSignalStatus`、`isOverview`、`unknownFootMode`、`remainStations`、`trafficLight*`、`directionCount`、`iconType`、`isLaneInfo`、`arrived`）；透传 `transitNodes` 与 `transitIndex`；高德打车兼容 `536877203` 并回填 `content`/`desc1`。
  - `ExternalFeedConverter.buildFocusParamJson` 在缺少 `rawFocusParam` 时将 `islandPicKey` 写入 `param_island.smallIslandArea.picInfo.pic`。
  - `ExternalFeedSource` 在撤卡时透传 `arrived` 标志；修复巡航红绿灯误将信号灯倒计时填作行程 ETA `seconds` 的问题；对非 PNG 转向箭头执行防御性 PNG 转码。
- **严格隔离**：第一层小米系统原有识别方案（`AmapRouteSource`、`AmapSceneSource`、`AmapMessageSource`、`AmapMessageParser`、`AmapLocalGuidance`、`HyperOsFocusParser`、`Baidu*`、`FluidTemplateRouter` 等）与第二～四层转发渲染代码均保持零改动。
- **验证状态**：本轮已完成主机 JVM 联调/回归测试与 Linux `--compile-only` 构建；签名与实机验证结果见交付报告。

## 2.107.0（252，新增「非小米系统」开关与 MiUMS Feed Protocol v1 外部获取层）

- **保留小米 HyperOS 原有架构，新增单一「非小米系统」开关（默认关闭）**：
  - 位于「多应用流体云」二级设置页，默认关闭（fail-closed）；关闭时零监听、零线程、零行为变更，100% 保持原架构。
  - 开启后在**消息获取层**接入 MiUMS Feed Protocol v1（`content://dev.miums.provider.feed`），开关下方附一行异步提供端连接状态提示（不额外增加模式子开关）。
- **零改动下游转发与渲染通道**：
  - 新增纯获取转换与适配层（`dev.ohealth.bridge.feed.*`、`ExternalFeedConverter`、`ExternalFeedSource`），将外部提供端的标准化 CH2/CH4/CH6 实时通知转换为标准 `StatusBarNotification` 或 `AmapSceneData`，原封不动送入既有 `AmapFluidBridge` 入口处理；全部下游 MiUMS 转发、渲染与保活通道代码保持零修改。
  - 在线时按 `pkg + notificationId` 与高德导航/打车状态自动抑制重复原生通知，提供端断开或会话过期时自动回退原生通知；开启时同步跳过高德进程内 `AmapRouteSource` 避免双重 Hook 冲突。
- **验证状态**：本轮已完成跨仓库主机 JVM 单测与 Linux `--compile-only` 未签名编译校验；本机无匹配官方 Release 签名密钥，尚未签名发布与实机验证。

## 2.106.0（251，9 款官方 WATCH Lite UPK 升级、兼容卡片统一接入 MiUMS、流体云二级设置页）

- **9 款应用升级为官方已签名 OPPO WATCH Lite UPK**（保留原始 `META-INF/*.RSA` 签名字节不变）：美团 / 美团外卖（`536878029`，`pages/index2`）、饿了么（`536878973`）、京东外卖（`536878631`）、朴朴生鲜（`536878835`，5 节点 4 步进度）、滴滴出行（`536879187`）、高德打车（`536879321`，13 色官方车型图）、哈啰单车（`536878855`）、淘票票（`536878360`）、大麦（`536878300`）。
- **兼容卡片统一接入 MiUMS**：
  - 10 款双模式应用（上述 9 款 + 淘宝闪购 `536878642`）在切换为「兼容卡」后不再走旧 `doInject`，改由 `MiumsCompatBridge` 在 `SeedlingUIData` 节点树内渲染并统一走 MiUMS 生命周期。
  - 新增 4 槽位 `CompatFluidBusiness`（`536878999`）与 `CompatFluidChannel`，在原生引擎开启时承接其余通用焦点通知。
- **新增 Miuix「多应用流体云」二级设置页**：仅展示本地已安装且接入 MiUMS 的流体云应用（未安装自动隐藏），左侧显示系统真实应用图标；点击应用进入第 3 级对比详情页，原生绘制「官方原生卡 | 兼容卡片」手表预览并支持点击切换，自动保存并通过 `RemoteSettings` / `ohealth_bridge_cfg.xml` 跨进程同步。
- **修复 4 处 MiUMS 生命周期与传输问题**：补充转换器 `center:text-highlight`/`multi-texts`/`progress` 与 `custom:travel` 放行；高德导航与打车按 `KEY_SERVICE_ID` 严格隔离；高德打车广播帧免绑定 `notificationKey` 防 10 分钟保活误撤；`OfficialLiteSeedlingChannel.remove` 未命中时触发兜底对账。
- **12306 / 航班（`TravelSeedlingChannel`）与取餐码图片刷新改为 100% 纯 MiUMS**：在 `onWatchOutput` / `convertFluidNew` 直接补齐 `custom:travel` 的 `KEY_TEXTS` 槽位，移除 `dispatchWatchCard` 中的 `resolveDoInject` 与 `resolveDoRemove` 依赖；`FocusFluidCards.schedulePickupImageRefresh` 在 `seedlingKind == 3` 时改为经 `CompatFluidChannel.tryPublish` 刷新。
- **彻底移除旧 `doInject` 兼容通道**：删除 `FluidCardPayload.java` 及 `OHealthCompat.resolveDoInject`，全量流体云卡片仅保留 MiUMS 单一通道；合并单一「多应用流体云」开关。
- **Root 后台保活与常驻绑定**：新增 `VirtualUmsKeepAliveService`（Doze 白名单、AppOps 后台/自启动免限制、`:transport` `BIND_IMPORTANT` 常驻绑定）与 `VirtualUmsBootReceiver`（开机与升级后自动拉起），`VirtualUmsProvider` 默认启用。
- **首页右上角一键 Root 重启作用域**：在首页顶部栏右上角新增 `Miuix.ICON_RESTART` 按钮，获取 Root 权限后一键重启所有已安装作用域应用（严格跳过 `system`、`android` 与模块自身），并在重启后自动拉起 OPPO 健康与保活服务。
- **新增权限引导开始页（`WelcomePageBuilder`）与独立 `:ums` 精简常驻进程**：首次启动展示柔光极光品牌舞台（动态矢量 `OmiLogoView`）、实时权限就绪进度与 4 项检测/一键获取（Root、电池优化白名单、HyperOS 自启动、OPPO 健康勿扰访问），首页顶部提供「权限检测」入口随时复查；`VirtualUmsProvider` 与 `VirtualUmsKeepAliveService` 隔离运行于 `:ums` 进程（`BridgeApp` 短路跳过初始化），消除权限日志刷屏与空闲 CPU 占用。

## 2.105.5（250，过滤淘宝闪购手表卡中的「点击查看详情」文案）

- 过滤淘宝闪购焦点通知中的手机端跳转提示语（如「点击查看详情」「查看详情」等），避免出现在手表卡片的标题或副标题中，并将 `buttonText` 置空（保持 `isShowFluidButton=false`）。
- 移除关于页开发者名单下方的说明小字，每行仅保留圆形头像、昵称、角色标签与右侧箭头。

## 2.105.4（249，新增 Omi 自适应应用图标）

- 新增 Android 自适应桌面图标（`res/mipmap-anydpi-v26/ic_launcher{,_round}.xml` + `res/drawable/ic_launcher_{background,foreground}.xml` + `res/mipmap-xxxhdpi/ic_launcher.png` 兜底），采用精修 `Omi` 矢量图标（`#181A22` 主体 + `#5B7CFA` 心电波与 `i` 圆点点缀）。
- `AndroidManifest.xml` 配置 `android:icon="@mipmap/ic_launcher"` 与 `android:roundIcon="@mipmap/ic_launcher_round"`。

## 2.105.3（248，底栏收窄并修复上滑误触）

- **底栏尺寸收窄**：`LiquidGlassNavBar` 底座胶囊由 `212dp × 64dp` 收窄为 `196dp × 54dp`（内部槽位高度 `46dp`，悬浮水滴放大至 `66dp`），同步调整 `BackdropHostLayout` 折射高度（`24dp → 20dp`）与底栏外边距（`6dp`）。
- **防上滑误触**：透明溢出区域不再拦截触摸并直接透传给 `ScrollView`；`ACTION_DOWN` 延迟 `45ms` 弹出按压水滴，纵向滑动超过阈值立即取消按压并交由页面滚动，仅横向拖动锁定底栏拦截。

## 2.105.2（247，严格按 Kyant0/AndroidLiquidGlass 重构底栏 LiquidBottomTabs）

- **移植官方 AGSL 着色器（`LiquidGlassShaders.java`，Apache-2.0）**：完整移植 `Kyant0/AndroidLiquidGlass` 的 `RoundedRectRefractionShaderString`（圆角 SDF + `circleMap` 曲率折射）、`RoundedRectRefractionWithDispersionShaderString`（7 波段棱镜色散）、`DefaultHighlightShaderString`（45° 方向性玻璃高光）与 `vibrancy(1.5)`。
- **二阶阻尼弹簧物理（`LiquidGlassNavBar.java`）**：参照 `DampedDragAnimation.kt` 改用 `Choreographer` 驱动多轴弹簧——按下/长按立刻弹出 `78/56 ≈ 1.393×` 悬浮液态玻璃水滴（高于 `64dp` 底座），拖拽中随速度果冻形变并带动底座 `±4dp` 弹性偏移，松手平滑吸附回落。
- **3 层 `RenderNode` 严格 Z 序合成（`BackdropHostLayout.java`）**：所有离屏 `RenderNode` 按各自局部尺寸执行着色器，实现底座（`vibrancy → blur(8dp) → lens(24dp, 24dp)` + `0.4` 容器底色 + `45°` 高光）、`tabsBackdropNode`（主题色 `1.2×` 放大图标折射源）、悬浮水滴（`lens(10dp*p, 14dp*p, chromaticAberration=1)` + 内阴影 + `45°` 晶莹高光边）完整效果。

## 2.105.1（246，底栏真 GPU AGSL 液态玻璃折射 + Omi 矢量图标精修 + 关于页居中修复）

- **真实 GPU 液态玻璃底部悬浮栏（`BackdropHostLayout` + `LiquidGlassNavBar`）**：Android 13+（API 33+）引入基于 `RenderNode` + 链式 `RenderEffect` + AGSL `RuntimeShader` 的实时背景折射管道（圆角矩形 SDF 曲率折射 + RGB 色散 + vibrancy 增艳 + 方向性 Fresnel 高光 + 指针光泽 + 轻微背景模糊），外壳与可拖拽液态透镜各自独立采样底层滚动内容；移除 `LAYER_TYPE_SOFTWARE`，全硬件加速运行，API 26–32 优雅回退高通透半透明玻璃。
- **`OmiLogoView` 矢量感强化**：移除模糊径向光斑与锯齿 `clipOutPath`，改用精确同心圆弧构建表带内缘；新增 HyperLight 风格偏移细线矢量轮廓层、极细内表盘刻度环、表圈锐利高光弧，以及心电波动态流光高光扫描。
- **关于页品牌文字居中修复**：为 `hero` 容器及 `OHealthBridge` / 副标题 / 版本号三行 `TextView` 补齐 `MATCH_PARENT` 宽度与 `Gravity.CENTER_HORIZONTAL`。

## 2.105.0（245，Miuix + AndroidLiquidGlass 界面重构与功能精简）

- **全新 Miuix / HyperLight 风格界面**：重构 `Miuix.java` 与 `ConfigActivity.java`（浅色/深色主题自动适配），将主页开关升级为带纯 Canvas 矢量图标的分组卡片，支持 `通话音频切换` 与 `手表低电量提醒`（含 1%–100% 数值输入与滑块双向联动）子面板展开。
- **自动保存与防抖 Toast**：移除底部「保存并生效」按钮，所有开关、滑块与白名单变更后自动防抖保存并弹出悬浮胶囊 Toast（`已自动保存 · 重启 OPPO 健康后生效`），保留原有跨进程配置同步与宿主重启策略。
- **独立二级菜单与彻底精简**：拆解原「更多设置」页，将「闹钟识别」归入「闹钟同步」二级页、「勿扰权限」归入「勿扰同步」二级页（主页行左侧进二级页、右侧直接切换开关并双向同步）；彻底移除「状态与维护」全部 UI 入口及对应后端逻辑（保留 Hook 侧 `Diag.java` 不变）。
- **全新「关于」页与「捐赠与支持」页**：
  - 集成精修版 `OmiLogoView` 矢量图标（保留原版手表/心电波/`mi` 轮廓，增加渐变、高光弧、底光晕与呼吸光效）。
  - 「开发者」采用单张圆角卡片平铺展示 `18wake`、`edgeofendlessworld`、`@YumeSemi`（内嵌对应 GitHub 真实头像）。
  - 新增「感谢名单」双标签分段卡片（「开源致谢」/「捐赠名单」）。
  - 「适配信息」移除「作用域覆盖」；底部新增「引用与开源组件」及第三方版权声明（`OHealthBridge`、`Miuix`、`AndroidLiquidGlass`、`DexKit`、`FlatBuffers`）。
  - 关于页右上角新增爱心按钮，进入「捐赠与支持」二级页（内嵌微信赞赏码 `assets/ui/donate_qr.jpg`，支持保存相册与拉起微信扫一扫）。
- **可拖拽液态玻璃底部悬浮栏**：参考 `Kyant0/AndroidLiquidGlass`（`Apache-2.0`）实现 `LiquidGlassNavBar`，支持动态高光跟随、点击弹性切换与按住左右拖拽液态透镜切换「功能」/「关于」。
- **验证状态**：本轮仅完成 JVM 单测与 `--compile-only` 未签名编译校验；尚未执行 Release 签名与实机 UI 回归测试。

## 2.104.2（244，快递取件码补齐 3D 包裹图 D19 + 驿站圆点拆分排版）

- 快递取件码支持提取超级小爱（`com.miui.voiceassist`）`miui.focus.rv.island.expand` / `miui.focus.rv` 中的 3D 包裹大图（`memory_scene_focus_icon`）并透传至手表 `center:access-code` 的 **`D19`** 插图槽位（WebP + PNG 静态 `aod-static-image` 兜底，单次 `setRawDataMap` 合并挂载 `A0`/`D1`/`D19`）；加固 `PickupCardHelper`（兼容 `mBitmapCache`、`Icon`、父类字段，跳过 `action_bg`/按钮与纯色位图）及 `FluidNotificationContent.readViews`。
- `ExpressPickupChannel` 按槽位缓存 `SLOT_PRODUCT_RAW`/`SLOT_PRODUCT_WEBP`/`SLOT_PRODUCT_PNG`，避免同内容重放抖动指纹。
- 卡片文案按圆点（`·`/`•`/`・`）拆分：`C1` 大标题显示点前部分（如 `菜鸟驿站`），`C2` 取件点显示点后部分（如 `取件点:西区示范公寓3栋`）；无圆点时回退原站点名与 `pickupLabel`。并在 `ExpressPickupChannel.applyWatchOutput` 中通过 `restoreC2Text` 还原真实 `C2`（绕过 OPPO 健康 `g0#j` 对 `536878933` 将 `C2` 硬编码覆盖为 `"取件点:" + C1` 的逻辑）。
- `AmapFluidBridge.onListenerConnected` 在 `nativeMode` 下同样触发 `replayFocusCards`，确保重启 OPPO 健康后主动重放活跃的快递取件码超级岛通知。
- `ExpressPickupChannel.remove` 改为返回是否命中内存槽位；未命中时 `AmapFluidBridge.bridgeRemoved` 立即回退执行 `scheduleRemovedReconcile`（`reconcileSeedlingNotifications(active, false)`），确保进程重启或通知 ID 变更后手机岛消失也能及时撤掉手表卡片。

## 2.104.1（239，快递取件码切原生大码模板 center:access-code + 首帧弹卡）

- 快递取件码 Standard 节点树（`ExpressPickupStandardTree`）从通用 `center:common` 切换至手表原生 48sp 彩色大码模板 **`center:access-code`**（背景 `#FF2B2B2E → #FF141416`）：`B1` 显示彩色大号取件码、`C1` 显示驿站/取件点（`#FFE7E7E7`）、`C2` 显示承运商与标签（`#FF8F8F8F`）、胶囊采用 `[A0][B0]`（省略 `B` 并仅发 `A0` + `D1` 避免双图）。
- `ExpressPickupData` 补齐主流快递承运商识别（申通/圆通/中通/韵达/极兔/EMS/邮政/德邦/顺丰/京东及 `ic_logo_*` 标识），透传超级岛 `param_island.highlightColor` 主题色（如申通 `#FD6802`、圆通 `#B16AFF`），并保留 `菜鸟驿站·西区示范公寓3栋` 等 `·` 后缀完整站点名。
- `ExpressPickupChannel` 提取正文时合入 `Notification.EXTRA_SUB_TEXT`，图标提取新增源包上下文 `getSmallIcon()` 兜底（覆盖超级小爱 `com.miui.voiceassist` 66×66 资源图标），并实现新卡/换码首帧 `KEY_NOTIFY_LEVEL=1` 弹卡提醒、后续更新 `0` 静默刷新。
- `NavigationTransport` 转换器钩子新增放行 `center:access-code`；补充真实超级岛载荷单测。

## 2.104.0（238，淘宝闪购切官方 UPK 536878642 + 快递取件码 Standard 多实例）

- 淘宝闪购切换至 OPPO 官方签名 Lite UPK `assets/miums/upk/536878642_taobao_flash.upk`（`serviceId=536878642`、`versionCode=1004017`、`domain=takeout`、`action=pantanal.intent.takeout.VIEW_ORDER_PROGRESS_V3`），按官方 `pages/index.json` 与 `seedling.js` 对齐全部字段（`fluidTitle`/`fluidContent`/`capsuleTitle`/`capsuleContent`/`showCapsuleIcon`/`currentStep`/`fluidProgress`/`isShowFluidProgress`/`progressTabContent`/`isShowFluidButton`）。
- 快递取件码（`serviceId=536878933`）改用自建 Standard 手表模板 `assets/miums/upk/536878933_express_pickup_standard.upk`（`versionCode=1000100`、`lite=false`）与 `ExpressPickupStandardTree`（`center:common` + `F1` 深蓝渐变 `#FF162236 → #FF0B111C`），避免被缓存的旧 Lite 版本号（`1000016`）覆盖。
- 快递取件码支持最多 **4 张** 超级岛同时显示（`ExpressPickupBusiness.instanceCount()=4`），`ExpressPickupChannel` 维护 4 个独立槽位（`slot 0..3`）按通知 key 隔离，撤销单张不影响其余卡片；并经 `ui_data.islandIconB64` 跨进程透传超级岛图标至手表 `A`/`A1`/`D1`（缺图回退 `assets/images/express_pickup_logo.png`）。
- 扩展 `NavigationTransport` 转换器钩子放行 `center:common` 与 `center:pickup-code` 新字段标记，保留待取件误判防护与业务边界隔离。
- 新增 `ExpressPickupTest`，更新 `UmsBusinessTest` 与 `TaobaoSeedlingTest`；实际手表端渲染效果待真机验证。

## 2.103.7（237，淘宝闪购深橙渐变背景色与送达留存）

- 淘宝闪购原生 Standard 手表树新增 `expanded` / `F1` 背景色节点（`bgColor` / `bg-color` 设为 `#FF451E05`）。
- 新增 `TaobaoSeedlingChannel.install()` 并在 `HookEntry` 原生 transport 分支接入，注册 `NavigationTransport` 修饰器并复用 DexKit 的 `OHealthCompat.resolveConvertFluidNew` 转换器 Hook，向原生淘宝闪购手表输出注入深橙渐变背景（`F1_COLOR` / `F1_COLOR_START=#FF451E05`、`F1_COLOR_END=#FF1A0B03`）；跳过含兼容卡标记的普通淘宝通知，Hook 不可用时降级保留节点树 `F1` 背景色。
- 区分「已送达 / 进度 100%」与「订单取消 / 全额退款」：已送达卡片不再触发 3 秒自动过期撤卡，而是保留「已送达」与 100% 进度，跟随手机通知生命周期（划掉或超级岛超时消失时经 `onNotificationRemoved` / `reconcileNotifications` 撤卡，最长 30 分钟保底）；真正取消或全额退款仍维持 3 秒自动撤卡。
- 紧裁淘宝闪购骑手图 `assets/images/taobao_progress_rider.png`（`180×141` → 正方形 `116×116`，去除左右多余透明留白），显著放大手表 `D12` 固定槽位内的可见骑手尺寸。
- 手表端深橙渐变背景、送达留存与放大骑手图效果待真机验证。

## 2.103.6（236，淘宝闪购大标题与正文排版）

- 淘宝闪购手表大卡大标题（`B1`）优先显示完整焦点通知标题（如「骑士正在店内取货，请耐心等待」），仅在标题为空或为通用兜底名「淘宝闪购」且有明确状态时回退到状态短文；桌面指示窗（`B`/`B0`）仍保留简短状态与到达时间。
- 正文（`C1`/`C2`）优先显示焦点副标题（如「骑士已到店 · 店名」），缺少副标题时依次回退预计送达时间或状态短文，并在不重复时补入已识别的店名。
- 进度条（`D13`）与骑手图（`D12`）保持不变。未涉及 DexKit Hook 变更；实际手表渲染排版待真机验证。

## 2.103.5（235，淘宝闪购进度卡正文）

- 修复部分淘宝闪购订单的店名缺失。优先读取明确的商家字段，兼容超级岛将店名放在附加正文的双行通知，详细信息保留完整分店名。
- 进度卡标题仍显示配送状态，两个正文位置都提供当前标题和店铺短名。缺少店名时仍显示预计送达等信息，骑手图和进度条保持不变。
- 新增真实通知结构的脱敏回归用例。实际手表排版待验证。

## 2.103.4（234，高德公交地铁重开出卡提速）

- 结束导航后立即重开时，新一程的首条路线通知可以立即发卡。高德先发出明确启动消息、稍后才更新页面按钮时，也能接收有效首帧。
- 重新发卡后，若手表在线且新卡仍未建立订阅，约 500 毫秒后额外提醒宿主刷新一次。已订阅或已结束的卡片不重复提醒。
- JVM 回归通过 1417 项检查。手表实际出卡速度、连续重开和撤卡效果待真机验证。

## 2.103.3（233，高德公交地铁立即重新导航）

- 修复结束公交或地铁导航后立即重新开始同一路线，手表可能收不到新卡片的问题。高德复用或重建导航数据页面时，都能接收新一程的首帧。
- 新一程首帧到达前，旧数据页面迟到的结束或销毁事件不会撤掉新卡。
- JVM 回归通过 1373 项检查，含高德会话 153 项、淘宝闪购 362 项。手表实机发卡、撤卡和淘宝骑手图显示待验证。

## 2.103.2（232，淘宝闪购进度条骑手图）

- 淘宝闪购 Standard 进度条新增独立 `D12` 图片节点，使用指定橙色骑手图作为滑块，沿 `D13` 两段进度移动。
- 骑手图随模块 APK 独立打包，通过 `EngineRawData` 和 `setRawDataMap` 注册；资源缺失或宿主不支持图片注册时，保留文字与进度条，不影响卡片创建。
- JVM 回归 1338 项检查通过，其中淘宝 Standard 树 82 项、淘宝通知链路 280 项；真实订单在手表上的骑手图尺寸、位置和更新效果待验证。

## 2.103.1（231，淘宝闪购 Standard 原生卡片）

- 淘宝 App 内的闪购改用独立的 Standard 模板和手表卡片节点，模板版本升至 1000001。
- 修复私有通知只显示“淘宝闪购 / 配送中”的问题。优先读取原通知的标题、详情、骑士状态、送达时间和进度，公开版本只补缺。继续过滤秘密通知和分组摘要。
- 区分预计送出和预计送达，将超级岛总进度映射到接单、取货、送达三个节点。缺少时间或进度时留空。
- JVM 回归通过，真实订单在手表上的显示、更新与撤卡待验证。

## 2.103.0（230，淘宝闪购原生 Seedling）

- 新增淘宝闪购原生 Seedling 卡片通道：小米超级岛识别 `com.taobao.taobao` 的闪购通知，通过原生 `536899035` UPK 单槽更新，不走兼容卡。
- 完善闪购生命周期：快照过时重放不清理或重投旧单，新鲜快照撤销后可恢复较早订单；防止同 key 旧进度、旧取消及重复 pending 干扰，新状态覆盖旧 pending。
- 保留私密/分组通知过滤，部分退款成功、订单取消申请中及已取消退款申请不提前结束，真实终态 3 秒内不续期。
- 原生模式下兼容入口和重放均按当前通知再次识别闪购并拒绝兼容发送，覆盖原通知或 publicVersion 中任一确认闪购，避免新到或同 key 变更通知造成双卡。
- 本地 JVM 回归 1185 项检查通过；实际设备与手表显示待真机验证。

## 2.102.2（220，集成：高德公交地铁适配）

- 适配健康 6.13.2 与 Seedling 插件的 DexKit，并加入离线撤卡重试。
- 高德公交地铁接收器提前注册，启动失败后重试；原生通道不可用时公交兼容回退。
- 已用 Git Bash 完成正式同证书签名构建，`apksigner`（v2/v3）、`aapt`（2.102.2 / 220）及 SHA-256 核验通过；JVM 969 项检查全部通过。
- 已 `adb install -r` 覆盖唯一测试机（2.102.1 / 219 → 2.102.2 / 220），保留应用数据；仅重启 OPPO 健康后，transport 日志出现 `trip_receiver_ready`，且 `dumpsys activity broadcasts` 中 `dev.ohealth.bridge.action.AMAP_TRIP` 动态接收器归属于 transport。DexKit 缓存命中，无 FATAL 崩溃；未对高德强停或改配置。复测确认正常公共交通帧到达健康端、注册订阅和卡片注入返回 0，手表显示与撤卡仍待验证。

## 2.100.26（180，主分支集成 MiUMS 原生 Seedling）

- 以 `origin/main` 的 `80534d4 / 2.96.27` 为基线，完整接入 `feat/ums-subscription` 的 `45e65b6`，包括原生 Seedling 插件与 UPK 资产、虚拟 UMS Provider、订阅账本、高德消息源、导航会话、Standard 驾驶页、公交地铁原生 Lite、旧通知拦截和逐卡清理。
- 保留主分支 `2.96.27` 的百度步行导航与实时公交修复，不覆盖较新的 `BaiduTransitBridge`、`BaiduTransitHook` 和相关 Hook 入口。
- 同时纳入 MIUMS 后续修复 `6920737`，补齐历史卡清扫对 `Targets`、`ig0.n.d`、`jg0.p.a` 的就绪检查，并将清扫水位独立持久化到 `miums_card_cleanup`。
- 解决版本和构建脚本冲突时占用新的 `2.100.26 / 180`，同步 `AndroidManifest.xml`、`build.sh`、`build.ps1`、`HookEntry.MODULE_VERSION`；修复目标提交里 `build.ps1` 残留 `2.100.18` 输出名的问题。
- 审查发现 `.gitignore` 的 `*.apk` 规则让原提交漏掉 Lite/Standard 两份 `SeedlingSdk.apk`，集成时已强制纳入并核对配置哈希，保证新克隆可构建和运行。仅用于历史 A/B 诊断且没有运行时代码引用的 `todaystep.upk` 不进入主分支，文档中的真实道路名也已脱敏。
- 集成结果已通过 `build.sh` 完整构建与正式签名校验，456 项 JVM 检查通过；本包只完成构建与静态/JVM 验证，尚未安装或实机回归。

## 2.100.25（179，独立持久化旧卡清扫水位）

- `2.100.24` 已验证事件转换器、监听服务全部就绪后，历史 ID 64～98 的 35 条移除均进入蓝牙发送队列，`cid=215 success=1`；驾驶/公交切引擎时旧卡 99 也先被移除再创建 100。
- 发现清扫水位保存在 `miums_local_snapshot`，会被 `remember()` 更新快照时的 `edit().clear()` 抹掉，导致每次新卡重复扫描并发送最多 64 条移除。清扫水位改存独立 `miums_card_cleanup`，后续只补发新增缺口。
- `2.100.25（179）` 已构建、签名并安装。升级后新卡 101 清扫 64～100 共 37 条，37 条均由 `NTF_EventManager` 标记为 `remove sbn` 并通过 `cid=215 success=1` 发出；随后 Standard/Lite 切换创建 102 时水位生效，只补发旧卡 101 一条，证明不再重复全窗口扫描。456 项 JVM 检查通过；当前 Provider 已清空且无订阅。

## 2.100.24（178，等待事件转换器初始化后清旧卡）

- `2.100.23` 已等到 `ig0.n.d` 监听服务，但 `jg0.p.a` 事件转换器仍为空；`d0.i` 生成的移除任务没有可转换的 `MessageEvent`，因此历史卡仍未真正发送移除。
- 现在同时检查监听服务和 `jg0.p.a` 转换器实例，二者均就绪后才清扫；使用 `amap_card_sweep_ready_v3` 水位重新覆盖历史 ID，并在提示消息进入告警前完成旧卡清理。

## 2.100.23（177，以通知管理器就绪为清扫门槛）

- `Targets.isCurrentConnected()` 只表示底层连接在线，早于健康 `NTF_EventManager.onCreate`。`2.100.22` 的移除因此仍在监听器注册前丢失。
- 改为轮询健康事件管理器静态字段 `ig0.n.d`，仅在监听服务实例已注册后执行清扫；使用新水位键 `amap_card_sweep_ready_v2` 重新覆盖历史 ID。

## 2.100.22（176，等待手表会话就绪后清旧卡）

- `2.100.21` 在 `channelReady` 当场调用逐卡移除，日志出现 `Health_remove`，但此时健康 transport 刚启动、蓝牙和通知转换器尚未就绪，移除没有进入 `NTF_EventManager` 发送队列。
- 清扫现在延迟到本进程首次确认 `Targets.isCurrentConnected()` 为真后执行，并使用新水位键 `amap_card_sweep_ready_v1` 重新覆盖历史 ID；确保每一条移除都进入通知发送链后再创建新卡帧。

## 2.100.21（175，清理重复旧卡与历史遗留实例）

- 修复 native 模式仍把高德原始系统通知交给健康旧监听流程的问题。旧路径会立即发送一张普通卡，MiUMS 原生卡随后再出现，形成“先旧卡、后新卡”。现在仅在通知确实由 MiUMS 原生处理器接管时拦截旧流程，普通高德营销通知继续放行。
- 恢复并扩展孤儿卡清理：每次健康为新高德实例分配递增 `cardId` 时，在投递首帧前由健康原有 `ExternalFluidCloudInjector.remove` 逐 ID 清扫最近 64 个旧卡，并持久化已清扫水位。进程被杀、升级重启留下的旧 `cardId` 不再只能依赖一次 `DismissAll`。
- 公交模式切换导致 Standard/Lite 引擎变化时，Provider 现在关闭旧订阅并生成新的服务实例时间戳，健康会先销毁旧实例，再创建新引擎实例。

## 2.100.20（174，公交识别移出 Provider 热路径）

- 公共交通归类完全依据当前 Seedling 节点树中的 `public-transit` 分类，不再为普通驾驶帧额外同步查询 Provider，避免 Provider 冻结或不可达时给每次卡片更新增加阻塞和错误日志。
- `2.100.19` 已验证的原生 `center:public-transit1` 首帧、同卡更新、转换器类型保留和撤卡逻辑保持不变。
- `2.100.20（174）` 已构建、签名并安装到实机；重启后合成公交首帧仍输出 `types=center:public-transit1`、`converter native transit nodes=3` 与 `cid=216 success=1`，456 项 JVM 检查通过。

## 2.100.19（173，公交地铁接入原交通卡处理器）

- 修复 Lite 原生公共交通视图已经解析成功、手表却仍收到普通兼容卡的问题。高德实际服务号 `536879184` 现在仅在公共交通快照时进入健康原生的 `NTF_FluidTrafficTravel` 处理器，读取 UPK 生成的 `center:public-transit1` 节点和 `CP1` 站点数据。
- 健康转换器在异步线程仍会按旧兼容闸门把高德类型改写成 `center:compat`。新增仅针对公共交通 Bundle 的转换上下文，使最终手表协议保留 `center:public-transit1` 及 `ProcessInfo` 站点，不影响其他通知。
- 撤销会把 Watch 入口改成 Notification 的实验 Hook，避免新插件因 `modular` 分类不支持而跳过模板创建。
- 实机合成长度 3 的首帧输出 `types=center:public-transit1`，更新为 4 个站点时复用同一 callbackId/cardId，转换器记录 `converter native transit` 且不再出现 `center:compat`；清空后正常销毁并发送撤卡。驾驶 Standard 回归继续输出进度、节点与模式图标。456 项 JVM 检查通过；手表最终视觉待确认。

## 2.100.18（172，开发中：UMS 侧导航订阅账本）

- 将导航订阅的权威状态迁入虚拟 UMS：`VirtualUmsProvider` 新增通用 `UmsSubscriptionLedger`，以 `serviceId + serviceInstanceId + subscriptionId` 登记宿主通道，持久化令牌、目标代次、内容摘要、尝试次数、确认状态与租约。当前只注册高德导航，状态机不包含导航专用字段。
- 健康进程的 `NativeSeedlingClient` 改为薄执行端：只保存本进程有效的 `callbackId → owner` 及其建立时的目标业务实例，通过 `miumsSubscribe`、`miumsPollDelivery`、`miumsDeliveryResult`、`miumsAck`、`miumsReconnect`、`miumsUnsubscribe` 与 UMS 协作。接收确认只入队，由工作线程回报，避免在原生回调线程同步跨进程。新通道不会再被 `pump` 的旧状态误判为过期；清空失败时保留实时通道，待 Provider 恢复后严格按“清空 → 写入新状态”顺序执行，仍在存活的原生通道会改绑到新业务实例。
- 旧确认、旧会话和旧内容不会确认新代次；每代最多八次、80～600 毫秒退避；重连只重新开放当前业务会话的投递；销毁只撤销对应令牌。Provider 冻结时保留健康本地优先的有限降级投递；手表在失联期间重新上线也会立即从本地补发当前帧。恢复后重新以 UMS 账本为准。
- 订阅持久化使用独立串行锁和账本同一临界区取得的版本检查点，防止旧快照覆盖新状态；登记、重连和写盘时清理过期租约。新增纯 JVM `UmsSubscriptionLedgerTest`，136 项检查通过；模块 82 个 Java 源文件静态编译通过。尚未构建/签名新 APK，跨进程 Bundle、持久化恢复及真机首卡、更新、撤卡、重连和冻结恢复待验证。

## 2.100.17（171，清理失败初始化的历史幽灵卡）

- 定位到手表残留的四张卡来自 2.100.11～2.100.13 调试期间未完成首帧的 cardId 80、81、82、83。它们未进入活动实例表，普通 Provider 清空只销毁当前成功卡，无法移除这些历史通知。
- 健康 transport 启动并等待通知服务就绪后，通过 `ExternalFluidCloudInjector.doRemove` 按高德包名与四个旧 cardId 发送撤销，完成后持久化一次性标记。实机日志确认四个 `Health_remove` 与 `cid=219 success=1`。
- 为 `wrapper.os.Trace` 补上视图追踪常量，减少新 Lite 路径的无关警告。2.100.14 的原生公交地铁验证不变，当前版本 2.100.17 已安装。

## 2.100.14（168，原生公交地铁视图实机贯通）

- 修正公交地铁按卡选择 Lite 的时机：在已稳定命中的 `u0()` 中读取当前活动 Provider 快照，结合实例 serviceId 决定引擎，不再依赖首次建卡时尚未生效的额外方法包装。Standard 快照继续返回 `STANDARD`，`mode=103` 返回 `LITE`。
- 为新插件 Lite 字体路径补充 `OplusTypeCastingHelper.typeCasting()` 和 `OplusExtraConfiguration.mFlipFont/mFontVariationSettings` 等进程内兼容实现，使原生 `public-transit1` UPK 能够完成解析与视图创建。
- 实机合成验证：公交地铁实例 `card:536879184&84&90` 使用 `engineType:LITE`、版本 `1000010`，创建 `com.oplus.ule.lite.sc`，记录 `onReadyToDrawFirstFrame`、`parseDataIfNeed success`、`update result isSucceed=true`、`startSeedling result:success`，并通过 cid=214 发往手表。进度更新复用同一 callbackId，不新建通道；提醒档位首帧 `0→1`，更新 `0→0`。
- 同一进程切回驾驶后新实例 `card:536879184&85&90` 使用版本 `1000004` 与 `engineType:STANDARD`、视图 `t6.g` 并成功首帧，证实两引擎可按卡片共存。
- 新 Lite 路径仍会打印可选的 `wrapper.os.Trace` 追踪字段警告和个别可选 ColorOS UI 包装类缺失提示，当前不阻断模板解析或首帧。332 项 JVM 检查通过；真实公交、地铁路线的视觉和持续更新待确认。

## 2.100.11（165，公交地铁原生 Lite 视图）

- 公交与地铁统一改走 MiUMS 原生实例订阅。Provider 在快照 `mode=103` 时发布独立版本 `1000010` 的 Lite UPK，其他导航继续使用版本 `1000004` 的 Standard UPK。
- 新插件加载 `536879184` 的公共交通版本时按卡片选择 `x5.c0.LITE`，其余业务仍选择 `x5.c0.STANDARD`。Standard 与 Lite 共存，不再把公交地铁送到旧兼容注入器。
- 新增 `536879184_transit_lite.upk`：保留高德配置、资源与操作，把展开区尾部改为新版插件原生 `public-transit1` 组件，数据使用 `metroValue.stationList/curIndex`。`NavigationData` 将高德 `transitNodes` 各阶段映射为站点列表，公交与地铁共用这一套结构。
- 332 项 JVM 检查通过。原生 Lite 公共交通的实机显示、更新、震动与撤卡待验证。

## 2.100.10（164，接入 UMS 17.24.8 插件）

- 从用户提供的智慧建议服务 `com.oplus.pantanal.ums` 17.24.8（17024008）中提取并替换模块内置 Seedling 插件：配置版本 `170240000`，Lite 与 Standard APK 均为 12,008,097 字节，SHA-256 `5981c671724888db44f8c8b7839186d99bc145512c9f50e6f51ba73d768d8ddc`；`libuleflutter.so` 哈希保持 `a8b66e8a8eda80285d159b8d68a21a6b78c5cc8ea2e2b59492dd38708e858b10`。
- 深入扫描 UMS APK 的 15 个内置仓库 UPK、其他压缩容器、dex、资源与插件：新插件已有公共交通展示组件，但 UMS APK 本身未携带高德公共交通业务 UPK；服务配置只登记 OPPO 自有智慧地铁 `536879177`。公交与地铁属于同一个公共交通场景，本次不拆成两套业务，也不把不匹配的 OPPO 乘车码模板冒充高德模板。
- 326 项 JVM 检查通过。新插件已实机加载为 `sdplugin:v17.24.0-1bbb9f1a`，手写 Standard Hook 全部命中，合成驾驶卡进入 Standard 并成功首帧；旧版 ColorOS 配置补丁目标 `f8.t5` 在新插件中不存在，但不影响当前已验证路径。

## 2.100.9（163，按交接包约定保持实例订阅）

- 重新核对《流体云交接包-20261214.zip》：`Main2.hookUiDataInject` 获取 `createUIDataChannel` 的 callbackId，`pushToExistingCard` 对同一业务实例持续复用该通道；文档生命周期为 create → subscribed → show → update_data → hide → unsubscribed → destroy，没有独立的结束卡回调。
- 修正公交地铁切换逻辑：只在离开原生 Standard 会话、进入公交卡时清理一次原生状态，后续每分钟更新不再调用 `NativeSeedlingClient.clear()`，不再反复清空虚拟实例快照和订阅表。
- 326 项 JVM 检查通过。高德驾驶、步行和骑行继续使用同一实例 callbackId 持续更新；公交地铁目前仍由公共交通兼容卡承载，其每次更新复用同一兼容卡 ID，尚未改为虚拟 UMS 的原生实例订阅。

## 2.100.8（162，结束帧提醒状态修正）

- 修正 Standard 结束帧识别。健康转换后的结束文案存放在 `KEY_TEXTS` 的 `TextBean` 列表中，现在同时读取直接字符串和文本对象，退出或到达后正确复位提醒状态。
- 326 项 JVM 检查通过。2.100.7 的合成发送已验证新卡首帧由原始 `0` 修正为 `1`、后续更新为 `0`；本版继续验证结束后新会话重新提醒。

## 2.100.7（161，手表提醒与失联撤卡）

- 记录完整提醒链路：健康 Standard 转换会为每次更新写入 `KEY_NOTIFY_LEVEL=1/2`，兼容卡注入器则强制写 `1`，最终由转换器装入手表通知协议。因此首卡与普通刷新没有独立的提醒策略，重复投递也会持续触发震动。
- 在健康 transport 的最终发送出口统一恢复提醒档位。高德 Standard 新会话首帧使用 `notifyLevel=1`，后续内容和进度更新使用 `notifyLevel=0` 且保留 `forceShow=true`，原地静默刷新；结束、清除或切换到公交卡后重置，下次新导航首帧重新提醒。
- 公交、地铁和打车兼容卡使用业务载荷给出的首帧/静默档位，修正兼容注入器固定写 `1` 的问题。公交地铁仍每分钟接收高德更新，但只在首卡出现时震动。
- 原生模式的公交地铁卡增加 90 秒无更新撤卡：高德后台被系统杀掉而收不到结束事件时，自动撤销手表卡片。计时随每次有效更新顺延，正常退出仍立即撤卡；打车和其他卡保持原超时。
- 326 项 JVM 检查通过。手表震动时机和进程被杀后的撤卡时点待实机确认。

## 2.100.6（160，恢复公交地铁专用卡片）

- 高德公交、地铁数据改由现有公共交通卡片处理，保留线路、当前站与下一站、剩余站数、步行换乘阶段和到站结束语义。此前原生模式把它送进仅支持步行和驾驶字段的 Standard 导航页，手表只能看到残缺的普通文字卡。
- 公交开始时停止旧的 Standard 导航会话并撤销旧卡，阻止普通导航通知抢占公交卡。步行和驾驶继续使用 Standard 模板与汽车轮廓。
- 320 项 JVM 检查通过。公交地铁的真机显示与撤卡待复测。

## 2.100.5（159，导航快照本地优先）

- 导航快照改为健康进程本地优先。Provider 被系统冻结时，首次建卡的快照也会先写入健康自己的持久镜像并进入待同步队列，`publishNavigation` 立即返回成功，不再依靠 3 秒重试窗口决定是否降级。
- 已有订阅在冻结期间继续接收本地镜像更新。Provider 解冻后由后台任务写回最新快照并触发原生决策；Provider 冻结本身不再触发旧兼容卡，其他发布失败仍保留原有 3 秒保护与回退。休眠或长期冻结期间不维持前台服务，也不申请电池优化白名单。
- 314 项 JVM 检查通过。冻结 Provider 时的首次建卡端到端恢复待实机专项复测。

## 2.100.4（158，冻结 Provider 恢复增强）

- 首次建立原生卡的 Provider 重试窗口从 1.5 秒延长到 3 秒，仍每 80 毫秒尝试一次并保留最新导航帧。实测一次系统冻结约 1.1 秒后恢复，延长窗口为解冻和 Binder 重试留出余量。
- 首次原生投递失败、恢复成功或超时切换兼容卡时输出明确状态；Provider 调用异常按方法名和异常类进行限频诊断，不记录导航内容。
- 314 项 JVM 检查通过。冻结进程下的首次建卡恢复待专项实机复测。

## 2.100.3（157，驾驶图标与首帧降级修复）

- 驾驶导航 111 与驾车眼镜入口 113 的 D12 进度图标改用汽车轮廓，不再误用高德 logo。图标由模块现有绘图逻辑生成并作为原生 Standard 图片资源投递，步行与骑行保持各自专用图标。
- 定位到一次 Provider 写回失败时，`libbinder` 同步记录 `BR_FROZEN_REPLY` 和 `FAILED BINDER TRANSACTION`，说明目标进程当时被系统冻结；原路径依靠健康进程内的本地镜像继续更新的确恢复了该帧。为覆盖首次建卡也遇到同类瞬态 Binder 失败的情况，保留原生会话并在 1.5 秒内每 80 毫秒重试，期间继续使用最新导航帧。只有重试窗口结束仍不可用才切换旧兼容卡。
- 314 项 JVM 检查通过。驾驶实机确认 D12 已显示汽车轮廓；冻结进程下的首次建卡自动恢复路径仍待专项复测。

## 2.100.2（156，连续更新与回执绑定）

- 高德同一帧经多个通道在数十毫秒内重复到达时，先用最新内容合成状态，再以 100 毫秒窗口合并为一次手表投递；窗口从首帧起算，退出导航和清除仍立即下发。
- 数据通道回执绑定本次发出的内容。旧帧迟到的确认不会挡住新帧投递，未确认的帧继续按原有上限重试。
- 304 项 JVM 检查通过。实机安装 2.100.2 后，合成进度从 30% 更新到 60% 时同一卡片只投递一次，健康标准发送成功；驾驶导航确认同一卡连续更新，同时暴露 D12 图标误用 logo 和启动时瞬时失败直接降级的问题，见下一修订。

## 2.100.1（155，MIUMS 实测修订）

- 修复健康 6.11.10 在缺少 ColorOS 系统组件时忽略高德导航进度的问题。仅对正在组装的虚拟高德导航卡生效，保留手表自身的能力判断。
- 退出导航后过滤多通道重复发送的最后一帧，减少旧卡再次弹出。步骑消息缺少模式或进度时保留当前路程的有效信息。
- 临时模板工具默认避开内置版本号，检查 Provider 返回值并清理设备临时文件。
- 283 项 JVM 检查通过。在 Watch X3 验证同卡转向更新，测试卡可见图标、文字和进度条，结束后健康已销毁卡片。

## 2.100.0（154，MIUMS 接入高德消息）

- 原生 Seedling 模式优先读取高德穿戴消息、设备适配器和本地驾车引导，超级岛仅作备用。主模块可独立运行，建议在 LSPosed 关闭独立 message 探针。
- 虚拟 UMS 维护业务实例、订阅、更新确认、重试、到期和撤销，导航卡支持转向图片和行程进度。打车沿用独立兼容卡。
- 274 项 JVM 检查通过。实机步行能显示转向和文字，发现手表进度缺失及退出时末帧重复建卡，后续修订见 2.100.1。

## 2.99.10（接收原生模板的预备入口）

- 虚拟 UMS Provider 新增 `miumsSetUpk` / `miumsClearUpk` 控制命令，可在不重编译模块的情况下临时注入或撤销任意标准 UPK，并同时指定 versionCode 触发健康重新解包。
- UPK 临时文件保存在模块私有 `virtual_ums/536879184_override.upk`，Provider 重启后仍会优先使用；撤销后恢复内置 `536879184_standard_custom.upk` 与 1000004 版本。
- 新增 `tests/miums/push_upk.py` 用于通过 adb 推送待验证模板，新增 `inspect_native_payload.py` 用于检查对方捕获的 OPPO/高德原生载荷字段结构并生成 Provider 测试状态。
- 2.99.10 已安装到手机；已用当前自建 UPK 验证 `miumsSetUpk` 指定 1000005 版本后查询到新版本 row，`miumsClearUpk` 后恢复 1000004。等待对方拿到原生模板后直接推包验证。

## 2.99.8（原生 Seedling 手表卡片发送修复）

- 修复 Standard 模式下 `SeedlingCardImpl.parseDataByEngine` 回调不完整导致手表通知侧收不到 `SeedlingUIData` 的问题。`z5.d.D()` 重定向到 Flutter 更新时，同时从导航 `ui_data` 生成标题、副标题和 `EngineTreeNodeData`（B1/C1 文本节点），交回宿主原有 `UIDataInterceptor → NTF_FluidMgr` 发卡流程。
- 修复数据通道 `observe` 注册晚于首次 callback 的竞态。Hook `pantanal.app.seedling.k.a` 确认卡片真正收到数据，未确认时自动重投，避免 `inject result=0` 但实际被 Channel Server 丢弃。
- 真机验证 `NotificationAgent cid=214 send success=1`、`NTF_EventManager Health_onSendResult`，首次导航卡和后续距离更新均已发送到已连接的 OPPO Watch X3。
- 当前发送的是手表通知流体云卡片，文本节点已提供，转向图标图片节点尚未补齐。

## 2.99.4（message 信息捕获专用包）

- 移除虚拟 UMS、相机、手表状态等额外 Provider 和入口 Activity，解决与旧包安装时 `INSTALL_FAILED_CONFLICTING_PROVIDER (-13)` 冲突。
- 作用域收敛为 `com.autonavi.minimap`，`HookEntry` 只在高德主进程安装捕获 Hook，不再启用健康、手表、音频、相机等其它功能。
- 高德进程直接安装 `AmapRouteSource`，不依赖配置开关；继续观察 OPPO formatter 是否被调用并记录字段结构。

## 2.99.3（message 分支共存包）

- 包名改为 `dev.ohealth.bridge.message`，应用名改为 `OHealthBridge message`，可与另一会话的模块或应用并行安装。
- 同步隔离模块自有的 `XposedService`、相机设置、手表状态 Provider 及状态/广播 action，避免与原包同时启用时互相串用。
- 原生 Seedling 所需的高德 OPPO formatter 观察探针进入本轮验证：只在日志记录字段名和类型，不输出道路名、坐标或目的地，也不改变高德返回值。

## 2.99.2（标准导航更新链路修复）

- 保留自建标准导航页面 UPK，补齐 Standard Flutter 资源层所需的 `phone`、`xxhdpi` 及暗色资源别名，加载日志不再出现 `assets/res/*.json` 缺失。
- 修复标准视图业务更新链路。健康数据通道仍进入 `x5.b0`，在 `EngineViewProxy.D()` 发现没有 Lite 视图时会报 `parseData error, lite is null`。现在检测到标准 `t6.g` 视图时改走 `EngineViewProxy.X()`，最终调用 `t6.g.k0()`。真机日志确认出现 `updateData after` 与 `ULEView panta-sugg-ULE:updateData ... jsonData length: 840`。
- 健康 transport 进程增加本地导航快照镜像。即使模块 Provider 被系统停止，后续更新仍可用本地快照注入同一回调；实测 Provider 不可用时日志显示 `provider unavailable, using local snapshot`，注入 `result=0` 且标准更新成功。
- 复测 `todaystep.upk` 的 A/B 结果与自建导航页一致。两者在手机端都会出现 `render_node.cpp UpdateAll` 和 `SetRootRect view scale is zero`，因为手表视图在当前 ColorOS 兼容环境中为 `0,0-0,0` 且未挂载表面；这些日志不能单独判定模板失败。
- 已知边界：手机端仍无法直接观察手表卡视觉；标准版决策和 UPK 仍依赖虚拟 Provider 可被健康解析，Provider 冷启动受限时业务更新可由本地快照继续，但首次建卡仍需 Provider 可用。

## 2.99.1（标准模板 A/B 诊断）

- 临时把 Provider 指回 `todaystep.upk`，标准 17.22.8 引擎同样报 `render_node component is null`、`card_transition` 与零缩放日志，证明这些是未挂载手表视图的通用现象，不是自建导航页独有错误。
- 确认标准页缺少资源别名时会请求 `assets/res/phone.json`、`xxhdpi.json` 以及暗色组合文件。
- 该包仅用于诊断，不代表最终功能配置；2.99.2 已恢复高德导航 Provider。

## 2.99.0（自建标准导航页面原型）

- 新增 `tests/miums/build_standard_nav_upk.py`，以旧导航 UPK 的元数据和图标为素材，按健康内置 UPK 的 `classList`/`styles` 标准页面语法重写 `pages/index.json`，生成 `assets/miums/upk/536879184_standard_custom.upk`。
- 页面包含导航转向图标、主指令、副指令、剩余距离和进度环，并绑定 `navigation_icon`、`primaryInfo`、`secondaryInfo`、`rightInfo`、`percent`。
- 真机标准引擎日志到达 `LoadPage: pages/index.json`、`Page build success`、`onReadyToDrawFirstFrame`、`report startSeedling result:success`，并实际解析 `assets/images/fnt_action2.png`。
- 首版已能加载页面，但更新仍进入 Lite 回调并报错；该问题在 2.99.2 修复。

## 2.98.12（标准模板可用性验证）

- 使用项目 `analysis/mod/assets/todaystep.upk` 临时替换 Provider 模板做标准引擎验证。
- 标准 Flutter ULE 成功解析 `pages/index.json`，触发 `onReadyToDrawFirstFrame` 并报告 `report startSeedling result:success`，证明项目内置 UPK 格式可被标准渲染器接受。
- 测试后 Provider 恢复高德 serviceId/版本/UPK 配置，测试包留在设备，Provider 状态为 inactive。
- 项目 `FluidTemplateSpec/FluidTemplateRouter` 生成的是 HyperOS `fluid_texts/fluid_images` Bundle，不能直接输入标准 Seedling。

## 2.98.10（标准引擎实验）

- 原生实验模式改为选择标准 Seedling：隐藏健康的手表入口 Lite 配置，并把插件内 SeedlingManager 的卡片引擎缓存切换为标准分支。
- 真机成功加载 `libuleflutter.so`、启动 Flutter ULE 标准 shell、创建 `t6.g` 标准视图并得到 `Health_onSuccess`。
- 为首次页面加载补充 `CardViewInfo.cardUiData`、`systemInitData` 和 `pageId=pages/index`，标准 Flutter 已实际执行 `LoadPage: pages/index.json`。
- 当前交接包中的高德 UPK 被标准 17.22.8 解析器拒绝为 `ERR_PAGE_INVALID (-201)`。该包由 Lite 可正常渲染，标准立体云需要匹配的新版本高德 UPK。

## 2.97.6（P2 真机实验通过）

- 虚拟 UMS 状态持久化到模块私有存储，Provider 进程被回收或重启后保持活跃服务和 UIData generation。
- 原生模式继续监听真实高德通知，使用现有通知解析结果生成原生 UIData，不再发送旧模板卡。
- 捕获健康真实的数据通道回调，通过 seedling_client_health 投递 UIDataProto，后续更新复用同一 callbackId。
- 相同快照去重，真实高德更新不再每秒重复注入。导航结束发送“导航结束 / 已到达终点”，延迟后清空虚拟状态并交给健康原生撤卡。
- 样本快照验证首次上卡、82 米级指令更新、结束态和撤卡。真实高德验证“18米后右转 / 进入目标道路”首卡、退出导航结束态及撤卡。

## 2.97.1（本地实验，未发布）

- 虚拟 UMS 增加独立 Provider，向健康提供 44 列高德导航决策、统计信息和原生 UPK 文件读取。
- 模块内置从交接包原始目录重新封装的导航 UPK，健康成功复制、校验、解压并建立 Lite 引擎视图。
- 真机日志到达 `onReadyToDrawFirstFrame` 和 `report startSeedling result:success`。业务 UIData 尚未接入，因此只验证模板与原生建卡，不验证导航文案和更新。
- 最终默认关闭包已通过首页开关完成动态启用、健康复验、动态禁用和 Provider 不可解析验证。
- 已知限制：合成决策没有业务 UIData，健康会周期性重试并创建新的 Lite 视图，仅用于 P1 实验验证。

## 2.97.0（本地实验，未发布）

- 新增首页独立开关“原生 Seedling 引擎（实验）”，默认关闭。关闭时保持现有流体云路径。
- 模块内置原始 Seedling 插件资产，在未安装真实 UMS 时由虚拟资源上下文提供给健康原始插件更新器。
- 补充 ColorOS 平台兼容类与插件类加载回落，健康实际选择 Lite 引擎并完成预加载和初始化。
- P0 仅验证原生插件环境与初始化。虚拟决策、UPK 下发和业务 UIData 尚未接入，因此不会创建或更新卡片。

验证范围：小米 2509FPN0BC、Android 17、OS 4.0、健康 6.11.10_611314d_261125。2.97.0/versionCode 123 诊断包与设备原模块使用同一证书身份。测后设备恢复 2.96.2。
