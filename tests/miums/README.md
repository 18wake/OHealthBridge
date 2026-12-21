# 高德导航无 UMS 对照实验

此文记录早期对照，当前虚拟 UMS 的使用方式和验收边界见 [VIRTUAL_UMS.md](VIRTUAL_UMS.md)。

本轮在小米 2509FPN0BC、Android 17、OS4.0.8.0.XPBCNXM 上测试，健康 6.11.10_611314d_261125，Pantanal SDK v1.3.130-5a024cf，高德 17.03.0.2008。手机原模块 2.96.2（105），实验基线 ba2220b。全程没有安装真实 UMS。未核实手表固件和 LSPosed 具体版本。

## 结论

健康的 SEEDLING 引擎在插件文件初始化阶段因找不到 com.oplus.pantanal.ums 报错 1002。此组合下，直接使用健康已集成的 SDK 未能建立原生高德订阅。实验未引入新的兼容服务，也未测试其他 SDK 版本。

## 对照记录

1. 原包运行时，健康进程出现高德 Health_inject，紧随其后 OHealthBridge.Amap 记录 post_submitted 和 drive_event_submitted。导航结束后同一 ID 出现 Health_remove 和 remove_submitted。这符合模块构建模板后交给健康发送的路径。
2. 在临时副本中停用 AmapFluidBridge.install，保留 FluidGates。主进程和 transport 均记录 fluid=true，transport 记录 template_off。观察点安装成功。高德通知 ID 1236 仍在，10:39:30 至 10:40:20 留存的去重日志中至少有 50 次高德通知回调。没有观测到 sdk_channel 事件。此为持续导航期间的冷启动观察，没有确认隔离期间重新起导航或手表端显示。
3. 同一 transport 进程的关键日志如下。phoneSupport=true 不能证明引擎就绪。

    10:39:33.276 SeedlingSdkPluginFileUtils: Exception while init plugin files : Application package com.oplus.pantanal.ums not found.
    10:39:33.283 NTF_FluidMgr: Health_FluidManager onFailed,engineType=SEEDLING,code =1002,msg = throw exception during init plugin files
    10:39:40.172 NTF_FluidMgr: Health_reSync: update phoneSupport=true

4. 恢复原 APK 并比对 SHA-256 后重启健康。新进程记录 hooks posted=true removed=true connected=true 和 trip_receiver_ready，仍然复现同一插件文件初始化错误。

## 复测边界

MiUmsProbe.java 不参与正常打包。仅在独立的临时源码副本中将它放入 src/dev/ohealth/bridge，在 HookEntry 的 hookAppAnchor 调用前调用 MiUmsProbe.install(cl, sProcessName, Config.get().fluidSync)，并将 transport 中的 AmapFluidBridge.install 调用替换为 template_off 日志。其余代码不变。探针仅观察调用，不改返回值。SDK 方法定位仅针对该版本。Resolver 观察点仅覆盖正常返回，不能据此排除抛异常的调用。

本轮 build.sh 第 54 行语法检查失败，使用同一提交的 build.ps1。临时同版本覆盖仅限本轮明确授权。不得发布诊断包。正式基准为 GitHub v2.93fix，原包、诊断包和基准的证书 SHA-256 一致。设备上恢复后的原包 SHA-256 为 78D439497307977609C1C9D63AB2805B920637EC3A3ECDD4D44127CAEA6880E1。

下一步优先确认健康 SDK 是否提供独立插件资源加载入口。只有引擎成功初始化后，才继续验证业务决策、订阅建立、同卡更新、撤卡及手表显示。现有模板保留为对照。

## 第二轮：插件来源和缓存顺序

从测试机只读拉取的健康 6.11.10 APK 的 SHA-256 为 `5C4924AEE5B3742DD2F5441D0AAFEFB43F6CE992C2324FED88F5CAAE6AAF5F80`。在 classes4.dex 中，方法内偏移以十六进制表示。

| 方法 | 观察 |
|---|---|
| SeedlingSdk.doInit | 0042 调用 PluginManager.init |
| PluginManager.init | 0019 调用 initPluginFiles，0037 包含与真机 1002 一致的错误文本 |
| SeedlingSdkPluginFileUtils.initPluginFiles | 0014 固定包名 com.oplus.pantanal.ums，0017 请求该包的 Context，0020 才将其传给 initSeedlingSdkPluginFiles |
| initSeedlingSdkPluginFiles | 0006 获取远端配置路径，0024 读取该 Context 的 assets，0068 才取本地配置路径。远端配置为空时提前失败 |

当前入口没有观察到允许调用方指定插件来源的参数。入口 authority 在通道初始化和释放中使用，轻量与标准引擎选择在读取配置后生效。二者均未改变上述 Context 来源。健康自带的业务 UPK 无法替代 SDK 插件。

交接包内两份插件均为 11,950,661 字节，内部哈希与各自配置一致，标准版目录还有 9,763,144 字节的 libuleflutter.so。两份插件独立执行 apksigner verify 均报 Missing META-INF/MANIFEST.MF。配置哈希只证明包内一致性，不能证明来源可信，独立 APK 签名检查也不能代替 SDK 自身的插件验签。未加载或执行这些文件。

复核命令（使用本机 Android Build Tools 的 dexdump，无需安装任何 APK）

```powershell
python tests/miums/check_seedling.py <健康APK路径> <交接包路径> --dexdump "$env:ANDROID_HOME\build-tools\36.0.0\dexdump.exe"
```

脚本检查指令顺序及资源哈希，不模拟引擎启动。当前结论仅限上述健康版本的正常初始化路径。若能取得厂商支持的独立引擎或可指定资源来源的 SDK，须重新核对入口、插件信任链和初始化回调，再验证业务订阅。

## 第三轮：插件管理器、渲染回调和决策依赖

使用上面的命令复测。18 组方法特征匹配，健康与插件的 IInitManager 各有 9 个方法描述符，集合相同。检查器按字节码排列顺序匹配特征，同一方法的互斥分支也有可能同时匹配。它不证明实际执行顺序、类型加载兼容或回调成功。

### 健康端 classes4.dex

1. PluginManager.doInit 在 initPluginFiles 之后读取本地配置。配置为空时报告失败。根据当前加载器状态和初始化参数决定是否创建加载器，然后进入 doInitSdk。未发现它提供独立资源入口。
2. loadInitManager 优先复用已有管理器，否则从插件加载器解析 SeedlingSdkInternal 单例并按 IInitManager 接口使用。获取对象只说明入口可解析。
3. doInitSdk 交换版本、查询能力，支持回调时进入异步初始化。InstallMonitor.onSdkInternalInited 接收布尔值并通知等待方。旧版兼容分支与异步分支的完成信号不同。

### 插件 classes.dex 和 classes2.dex

| 证据 | 含义 |
|---|---|
| SeedlingSdkInternalHelp.exchangeVersion | 内部版本字符串 17.22.8，版本码 170220008。与插件清单的 13.1.1 及宿主入口的 1.3.130 属于不同字段 |
| IInitManager | exchangeVersion、isPluginSupportFeature、两种 initSdk、dispatchConfigurationChanged、notifyHostBlurAbilityChanged、onTrimMemory、quitSdk、releaseSdk |
| SeedlingSdkInternalHelp.initSdk | IUserContext 重载最终转入 Context 重载。内部模块初始化后按线程直接调用或调度外部模块。“init sdk success”不足以判定渲染完成 |
| initExternalModules | 初始化统计、StaticSDK、Seedling 引擎和 RemoteViews 相关模块。Standard 与 Lite 分别走 t6.c.b 和 v6.l6.i，结果经回调返回。两者均不提供业务决策数据 |
| v6.q4.w | 读取 UMS 包信息用于调试状态，有异常处理。仅凭出现 UMS 包名不能推断 Lite 必然启动失败 |
| DecisionDao（t8.b） | 两种上下文都获取 Provider 客户端并查询决策。客户端或游标为空时有空列表路径。即使引擎就绪也可能没有任何业务卡 |
| BindClientHelper.bindUmsClient | 存在条件性绑定 UMS CardComponentService 的路径。未证明每次高德导航都需要这一绑定 |

### 判断与后续验收

现有安装方式首先受限于插件来源。未发现可通过 IInitManager 直接传入替代资源或决策源的参数。插件内部的渲染与业务决策有独立的结果信号，不能断言渲染本身必须依赖完整 UMS。若取得受支持的独立资源入口，分别记录渲染回调为真、决策返回有效导航实例、订阅建立、连续两次同卡更新及结束撤卡。任何一步都不能用前一步的成功替代。

## 第四轮：在测试机进程中验证 Lite 的初始化与建视图阻塞点

测试对象为交接包内 UMS APK 自带的 `assets/seedlingsdk_plugin/lite/SeedlingSdk.apk`，SHA-256 `2702de8fcdf403ca6ae54ecadc6e77ac429655479abd35a74744dcaa081775a2`。测试机仍是没有 `com.oplus.pantanal.ums` 的小米 2509FPN0BC。没有安装 APK、UMS 或兼容模块。仅在 `adb shell` 的临时 `app_process` 进程中用 `DexClassLoader` 加载原始插件，并从临时目录调用公开入口；观察结果仅适用于该进程和上述 SHA-256。

### 原始插件直接加载

1. 原始 `v6.l6.i(Context, Function1)` 进入 `initULELiteEnvironment`。`v6.q4.w` 查询 UMS 包信息失败，日志为 `[setUMSDebuggable] error message = com.oplus.pantanal.ums` 和 `umsDebuggable=false`，随后继续执行预加载。因此，仅缺 UMS 本身不会阻断这个入口。
2. 预加载线程在 `e7.do.<clinit>` 查询 `com.oplus.content.OplusFeatureConfigManager.hasFeature("oplus.software.support_fluid_entry")` 时抛出 `NoClassDefFoundError`。该异常发生在静态初始化器内，插件和健康 APK 都没有定义这个系统类。`v6.l6.m` 只捕获 `Exception`，没有接住这个 `Error`，线程终止，未调用传入的成功回调。
3. 仅增加一个临时 `OplusFeatureConfigManager` 查询桩并返回 `false` 后，原始预加载完成 `119/121`，记录两个缺失类的警告，最后实际调用回调参数 `true`。另外观察到缺失 `com.oplus.inner.content.res.ConfigurationWrapper` 的警告，但该处自行降级，不阻断回调。

这证实了字节码中的成功值是预加载完成信号：它不要求 UMS，也不代表已创建 `v6.e2` 引擎、模板视图或业务订阅。

### 对象创建和正常渲染入口

在保留上述查询桩的条件下继续调用：

| 调用 | 未补兼容类时的实际结果 |
|---|---|
| `new v6.tb(Context)` | `NoClassDefFoundError: com.oplus.wrapper.os.SystemProperties` |
| `new v6.e2(Context, String, long)` | `NoClassDefFoundError: com.oplus.os.OplusBuild$VERSION` |
| 补类后再构造 `v6.tb(Context)` | `NoClassDefFoundError: com.oplus.util.OplusPlatformLevelUtils` |

临时增加属性转发、动画级别 `0`、`SDK_VERSION=SDK_SUB_VERSION=0` 的兼容桩后，`v6.tb` 和 `v6.e2` 构造器均返回对象。这些值是为继续排查选择的降级值，未证明与 ColorOS 行为等价。

把交接包的 `assets/nav-upk/.../1000004` 按原目录结构临时复制到测试机，调用公开 `v6.tb.T5` 设置卡信息后，从正常模板入口 `v6.tb.Q4(path, null)` 加载。调用在进入异步加载前直接抛出：

```text
NoClassDefFoundError: android.content.res.OplusBaseConfiguration
  at f8.t5.b
  at v6.tb.R4
  at v6.tb.Q4
```

`f8.t5.b` 不仅检查类名，还把测试机 Android 的 `Resources.getConfiguration()` 实例传给 `OplusTypeCastingHelper.typeCasting`，再强转为 `OplusBaseConfiguration`，随后读取 `mOplusExtraConfiguration` 中的字体字段。小米实际的 `Configuration` 没有该父类。普通兼容桩不能改变已加载 Android 框架对象的继承关系，所以正常 `Q4/R4` 路径需要修改该方法、等价 hook，或由 OPPO 框架实现提供对象。它也不取决于 UMS 数据，是独立于插件来源的第二个阻断。

### 绕过 R4 前置检查的有限实验

为判断后续是纯校验还是整个视图引擎都依赖 OPPO 框架，进一步做了仅诊断用途的调用：在临时探针里直接反射调用私有 `v6.tb.S4(path, null, null)`，将卡入口设为 `Notification`，并把原始 Lite APK 的 `Resources` 挂到测试上下文。此步骤跳过公开加载流程，不能当作正常调用成功。

- 直接进入 `S4` 时先遇到未定义的 `com.oplus.wrapper.os.Trace`。用无操作桩替代后，模板继续解析。
- 导航 UPK 的 `template[0]` 被解析，流程进入 `v6.a2.G2/H0/q3` 和具体组件的 `updateData`。用正确挂载的插件资源时，已进入 `layout/card_modular_center_common` 的 `LayoutInflater`，开始构造 `ContentSwitchView`。这证明 Lite 的 ULE 模板解析与原生 View 构建逻辑本身可以从文件系统取得模板并执行一段。
- 本次临时上下文最终在 `ContentSwitchView -> SimpleMarqueeView -> AppCompatTextView -> Typeface.getNativeInstance` 抛出 `IllegalStateException: The Typeface is not fully initialized`。这是 `app_process` 探针自建上下文的结果，尚未区分是探针缺少应用主题/字体环境还是小米运行环境问题。探针最终 `childCount=1`，但调用期间已有解析/Inflation 异常，不能计作一张成功渲染的卡。

### 当前结论与下一处需要真实宿主的实验

不安装真实 UMS 时，Lite 的预加载入口在补齐一个 OPPO 特性查询后可以走到 `true`；真正的视图路径仍有独立的 OPPO 框架依赖。原始组合在第一步就失败；即使补齐可用类，公开模板入口仍被 `OplusBaseConfiguration` 强制转换阻断。故目前不能直接作为独立运行的高德流体云引擎交付，也不能把 `init success` 当作运行成功。

静态上的模板来源限制已经降低：只要给出已解包的真实 UPK 目录，`d8.e/d8.d` 使用普通文件和目录即可读取，路径无需来自 UMS。导航 UPK 的 `pages/index.json` 是 `card-template` 结构；Lite 解析到 `notification/modular` 后能进入具体 View 创建。尚未验证有效导航业务数据、渲染回调成功、连续更新或撤卡。若继续动态测试，应把同样的观察点放进真实健康进程及其插件 `Context/Resources`，保留正常加载入口，先解决 `OplusFeatureConfigManager` 和 `OplusBaseConfiguration` 两处，再以实际视图层级和 `h2` 回调分开验收。

后续总体方向是让 OHealthBridge 在健康进程内充当虚拟 UMS，详见 [VIRTUAL_UMS.md](VIRTUAL_UMS.md)。它记录模块资产、平台兼容、决策与模板、业务快照、原生 UIData 通道之间的边界和分阶段验收点。截至 2.97.0，P0 已在真实健康进程中实机通过，P1～P3 仍属设计。

## 第五轮：P0 在真实健康进程中通过

2.97.0 诊断包（versionCode 123）把原始 UMS 的 `assets/seedlingsdk_plugin/config.json`、Lite APK、标准 APK 和 `libuleflutter.so` 放入 OHealthBridge。原始哈希分别与 UMS 配置一致。标准资产虽然不用于 Lite 运行，但健康自己的更新器会先读取并校验它，因此 P0 也必须保留，不能只带 Lite。

模块内 `VirtualUmsBootstrap` 提供 P0 基础：缺失平台类回落、插件类加载回落、Seedling 能力入口、`f8.t5.b(Context)`、插件只读和插件文件来源。`SeedlingSdkPluginFileUtils.initPluginFiles` 被转到模块资产上下文，随后的复制、校验、解压和更新仍由健康原始实现完成。

测试机没有安装 UMS。模块 UI 打开“原生 Seedling 引擎（实验）”，关闭旧“多应用流体云”后重启健康。健康各进程日志先出现 `P0 hooks installed=11`，transport 随后记录：

```text
OHealthBridge.MiUms: bootstrap code=1011 apk=16643648
OHealthBridge.MiUms: f8.t5.b hooked
ULELite: [ULELiteSdk]preloadClasses [119/121] finished
PantaCard.Watch.PantanalClient: ... engineType=Lite ...
NTF_FluidMgr: Health_onSuccess engineType=SEEDLING
NTF_FluidMgr: Health_init: fluid support=true
```

`Health_onSuccess` 出现两次，健康主进程、transport、SportDaemonService 和 once 进程保持运行。P0 只证明虚拟资产和兼容层能让原始 Lite 插件完成初始化。虚拟决策、UPK 供给和原生 UIData 还未接入，所以不出卡是预期行为。

此次 2.97.0 是本地源码实验与诊断构建，未发布。测后已恢复设备原模块 2.96.2、原证书身份及旧多应用流体云开关。

## 第六轮：P1 原生决策、UPK 与建卡回调通过

2.97.1 在模块 APK 中加入默认禁用的虚拟 UMS Provider。实验开关保存到模块偏好后启用 Provider，健康继续使用标准 ContentResolver：

```text
query content://com.oplus.pantanal.ums.statictis/engine_version
query content://com.oplus.pantanal.ums.decision/services?platformVersion=17020025
decision sid=536879184 version=1000004 cols=44
query content://com.oplus.pantanal.ums.statictis/upk/536879184?version=1000004
upk row sid=536879184 version=1000004 bytes=70292 hash=4746f9ae...
openFile content://com.oplus.pantanal.ums.statictis/upkfile/536879184 mode=r
```

导航 UPK 是从交接包 `assets/nav-upk/.../1000004` 的 60 个原始文件重新封装，哈希由虚拟 Provider 按实际文件计算。健康没有安装真实 UMS，仍自行完成复制、哈希校验、解压并建立本地 UPK 记录。其日志显示本地目录为 `files/upk/fd2498966bec24690ef303c73fb3f66b0003dba48c9e788846defe4eba05bb5f/1000004`，与真实导航服务的目录命名一致。

随后 transport 中日志确认：

```text
SDP.Watch.BaseSeedling: ... engineType:LITE load begin ... versionCode:1000004
SDP.Watch.BaseSeedling: createEngineViewMap ... engineViewMap:{9=[EngineViewProxy(... lite=v6.tb...)]}
ULELite: [ULEView.Watch3notification_lg][sdk] load->...;null;Watch;notification_lg
SDP.Watch.LiteClient: ...onReadyToDrawFirstFrame invoked from engine ...
SDP.Watch.BaseSeedling: report startSeedling result:success!
PantaCard.Watch.CardManagerProxy: ... life_circle:create ... page_id=pages/index.json
```

这次验收证明虚拟决策和虚拟 UPK 能让健康创建真实 Lite 视图并进入原生 subscribed/create/update/show 生命周期。日志同时记录 `loadPage uiData is null` 和 `updateViewData but getCardDataIntf is null`，符合 P1 尚未投递业务 UIData 的范围。主题日志仍缺少 `com.color.inner.content.res.ConfigurationWrapper`、`OplusSmoothRoundedManager` 等可选类，不能据此宣称最终导航画面完整。P2 接入原生 UIData 后再验证直行、更新、结束态及撤卡。

2.97.1 先用临时强制开启诊断包定位链路，随后用默认关闭的最终包（SHA-256 `2AAA89546E77945C8079A0B5FB319DF665D93E7F16E5B8937E2C50882AF9607E`）在解锁设备上走了一遍正式 UI 路径。UI 初始显示实验开关为关闭。打开“原生 Seedling 引擎（实验）”、关闭旧“多应用流体云”并保存后，模块日志出现 `provider enabled=true`，`content query` 能读到 engine_version 和 44 列高德决策。重启健康后再次完整完成 UPK 读取、Lite 视图创建、两次 `onReadyToDrawFirstFrame` 和 `report startSeedling result:success!`。

关闭实验开关、恢复旧多应用流体云并保存后，日志出现 `provider enabled=false`。随后 `content query` 返回 `Could not find provider: com.oplus.pantanal.ums.statictis`，说明最终包的动态启停生效。测试结束后设备恢复原模块 2.96.2。

P1 合成决策在运行期间被健康周期性重复查询，日志中依次出现 Watch1、Watch2 等新序号和新的 `v6.tb` 对象。原因是尚无业务 UIData 完成一次更新，原生框架重试建卡。实验开关会因此反复创建空视图，不能作为日常开启功能使用，P2 必须接入稳定快照、callbackId 和结束清理。

## 第七轮：P2 原生 UIData、同卡更新与撤卡通过

2.97.6 在健康 transport 中安装 `NativeSeedlingClient`。原生模式下 `AmapFluidBridge` 仍负责识别真实高德通知，但跳过旧模板发送，把标准导航快照交给虚拟 UMS。Provider 仅在有活跃快照时返回一条高德决策。transport 捕获健康真实的 `pantanal.internal.datachannel.d.b` 通道，调用 `seedling_client_health` 的 callback，把 `UIDataProto` 投到健康自身。

### 固定样本验证四阶段

通过模块 Provider 的状态控制入口写入交接包里的三份真机 UIData 样本：

1. 首次样本 `104米后直行`：健康创建 `card:536879184&20&90`，`inject ... generation=1 bytes=1200 result=0`，原生 `handleReceiveUIData` 解析出标题“104米后直行”、副标题“高德导航中”、`category=modular`。
2. 更新为 `81米后直行`：`generation=2 bytes=1198 result=0` 继续发往同一个 `card:536879184&20&90`。这一阶段 `onReadyToDrawFirstFrame` 计数为 0，没有出现新的 `create`，原生解析标题“81米后直行”。
3. 写入结束样本：`generation=3 bytes=1203 result=0` 仍发往同一 callback，原生解析标题“导航结束”、副标题“已到达终点”。
4. 清空虚拟状态：Provider 变为 inactive，健康原生请求 `unsubscribed` 和 `destroy`，并记录 `destroying uleview`。

这组验证证明同卡更新和撤卡不依赖重建视图。Provider 的决策时间在活跃期间保持不变，避免健康把每秒查询误判为新推荐。

### 真实高德验证

打开模块的原生实验模式并启动真实高德导航后，transport 解析并发布：

```text
OHealthBridge.VirtualUms: state active=true generation=1 ... notify=true
OHealthBridge.NativeSeedling: update primary=18米后右转 right=18米 callback=false
OHealthBridge.NativeSeedling: channel ready card:536879184&25&90
OHealthBridge.NativeSeedling: inject card:536879184&25&90 generation=1 bytes=887 result=0
```

健康原生 SeedlingCard 随后解析出 `title=18米后右转, des=进入目标道路｜高德导航中, category=modular`。相同导航快照的重复通知由指纹去重，不再每秒刷新同一份数据。

在真实高德地图点击“退出导航”并确认后，日志记录：

```text
OHealthBridge.NativeSeedling: ending primary=导航结束 right=0米 callback=true
OHealthBridge.NativeSeedling: inject card:536879184&25&90 generation=2 bytes=897 result=0
handleReceiveUIData: ... title=导航结束, des=已到达终点, category=modular
OHealthBridge.Amap: native_clear_scheduled delay=1500
OHealthBridge.NativeSeedling: cleared provider state
lifeCircle = unsubscribed
destroying uleview
lifeCircle = destroy
```

真实结束态复用了首卡的同一个 callbackId。结束快照保留 1.5 秒后清空 Provider，由健康自己撤订并销毁原生 Lite 视图。

### 进程恢复与设备状态

强制停止模块进程 `dev.ohealth.bridge` 后再调用状态接口，新进程日志为 `state restored active=true generation=1`，transport watcher 在同一 callback 上重新注入 generation 1，期间健康卡片未收到撤卡或销毁。持久化状态消除了 Provider 被系统回收后丢卡的问题。

2.97.6/versionCode 129 是本轮最终 P2 测试包，结束时按用户要求保留在设备，未恢复原模块。模块当前开启原生实验模式、关闭旧多应用流体云，Provider 状态为 inactive，真实高德导航已退出。设备侧还需人工确认手表像素、动画和长时间稳定性。

## 第八轮：标准版立体云引擎验证

后续实验把原生模式从 Lite 切到标准 Seedling，最终诊断版本为 2.98.10。宿主有两层引擎选择：`pantanal.app.seedling.g.a` 根据 `Configuration.seedingConfiguration` 生成 `SeedlingInitConfig`，真正建卡时插件内 `x5.g0.u0()` 又决定 `EngineViewProxy` 使用标准还是 Lite。两处都必须在类加载后切换，标准视图才会使用 `t6.g`。

真机已经验证标准引擎本体可以运行：

```text
engineType = STANDARD
Load .../libuleflutter.so ... ok
engineViewMap:{9=[EngineViewProxy(standard=t6.g, lite=null)]}
LoadPage: pages/index.json
```

为让标准版首次加载获得数据，`NativeSeedlingClient` 在宿主 `pantanal.app.seedling.r.b` 执行前，把 Provider 快照中的 `ui_data` 对象写入 `CardViewInfo.cardUiData`，并补齐 `extraData.pageId=pages/index` 与 `systemInitData={"initData":...}`。日志已确认标准加载参数变成 `{"options":{"pageId":"pages/index"},"ui_data":{...导航字段...}}`。

即使数据和 pageId 正确，标准 17.22.8 Flutter 解析器仍对当前导航 UPK 报：

```text
LoadPage: pages/index.json page id: 1
panta-sugg-ULE: root template invalid, isStartSeedlingSucceed = false
error code -201
StandardClient: onLoadPageFailed reason=ule::ERR_PAGE_INVALID
```

同一导航 UPK 在 Lite 引擎能正常首帧成功。交接包 `upk-store` 的 132 份缓存也没有 navigation 域的更新版高德 UPK，当前只有从 UMS 缓存解出的旧 `1000004` 模板。因此结论是标准立体云技术路径可运行，但需要与当前标准插件兼容的新版高德 UPK，不能把现有 Lite 模板硬交给标准引擎。

2.98.10 保留在设备作为标准引擎诊断包，Provider 已清空为 inactive。原模块仍未恢复。

### 手机原始 UPK 缓存逐包解包核查

按用户说明，这些资料来自其实际手机。将 `assets/upk-store` 的 132 个 UPK 全部解压到临时目录，共得到 6,302 个文件，并扫描 `config.json`、`pages`、资源和脚本内容：

- 没有任何一个包的 domain 为 navigation，也没有高德包名、`navigation_icon`、`fnt_action*` 或 `default_ride_action_end`。
- 只有 5 个页面出现 `primaryInfo`/`secondaryInfo` 字段，分别属于倒计时、进度、热点、投屏和设备连接卡，均不是导航模板。
- UMS APK 的 `assets/repository` 又提供 15 个内置包，也不含导航模板和导航图标字段。
- `ums_local_repository_14.db` 的 `repo_info` 有 128 条，但高德导航只在 `download_info` 中。记录为 serviceId 536879184、versionCode 1000004、文件 `amap_navigation_in_ss-release-1.0.4-20260409.upk`、hashServiceId `b10984799e8cbff8629355c3acc3d9780b0b509943bf64e431862543cb788638`、path 在 UMS `files/store/b109...`。
- 该原始下载文件没有包含在交接包的 `upk-store` 文件列表中。现有 60 个文件来自健康解包缓存，重新封装后健康可接受，但标准 Flutter 解析器拒绝其页面根模板。

更关键的是，手机真实 ColorOS 运行日志 `logs/coloros17/oppo-coloros17-test-log.txt` 显示，高德 watch 入口创建 `PantaCard.Watch.SeedlingCard` 时明确使用 `SeedlingConfiguration(engineType=Lite)`，加载的正是 hashServiceId `fd249...` 的 serviceId 536879184。也就是说 OPPO 手机上当前手表流体云路线本身就使用 Lite；交接包中不存在已验证的标准版高德导航 UPK。若目标是标准立体云，需要从对应 ColorOS 版本的 Phone/SystemUI 侧取得其 Standard 模板和业务字段，不能只替换引擎枚举。

### 项目模板能否输入标准引擎

项目中“模板”分为三类：

1. `FluidTemplateSpec/FluidTemplateRouter/FluidCardPayload` 是现有手表兼容卡序列化，产物含 `KEY_TYPES`、`fluid_texts`、`fluid_images`、`ProcessInfo`。它由 HyperOS 外部注入路径消费，标准 Flutter ULE 不认识这种 Bundle，不能直接换引擎后复用。
2. `FluidTemplateRouter` 生成的转向箭头、应用图标等 PNG 可作为将来制卡素材，但不是页面模板。
3. `analysis/mod/assets` 与 `analysis/orig/assets` 的 12 个 UPK 是 OPPO 健康真正内置页面包，含 `config.json` 与 `pages/index.json`。

为了验证第 3 类，临时把项目内置 `todaystep.upk`（serviceId 268439593、versionCode 1012、hash `7ac38256...`）接入虚拟 Provider，并保持标准引擎。结果标准 Flutter 日志为：

```text
engineType:STANDARD load begin, versionCode:1012
engineViewMap:{9=[EngineViewProxy(standard=t6.g, lite=null)]}
RunPage
LoadPage: pages/index.json page id: 1
onReadyToDrawFirstFrame invoked from engine
report startSeedling result:success!
```

这证明项目内置 UPK 的格式可以用于标准引擎，问题集中在旧高德 `536879184` 模板与其字段/资源。`todaystep` 是步数业务包，导航数据不能满足它的业务变量，也不能仅靠替换数据把它当成高德原生立体导航卡。可把 `todaystep` 当标准页面语法参考，重新制作导航页面和资源；若要保留 OPPO 原版高德立体视觉，仍需要匹配的标准导航 UPK。

测试后已重新构建 2.98.12，高德 Provider 配置恢复，临时测试状态为 inactive，标准诊断环境保留在设备。

## 第九轮：自建标准导航页面与标准更新链路

2.99.0 将 `build_standard_nav_upk.py` 生成的自建导航页接入 Provider。UPK 使用旧高德包的配置、转向图标和图片资源，页面改为标准 Flutter 接受的 `classList`/CSS 结构。真机日志确认标准引擎执行以下流程：

```text
engineType:STANDARD load begin, versionCode:1000004
engineViewMap:{9=[EngineViewProxy(standard=t6.g, lite=null)]}
LoadPage: pages/index.json page id: 1
Page build success, can push page.
onReadyToDrawFirstFrame invoked from engine
report startSeedling result:success
```

首版页面日志还确认动态绑定已生效。`primaryInfo`、`secondaryInfo`、`rightInfo` 进入文字样式解析，`navigation_icon` 被解析为 `assets/images/fnt_action2.png` 并进入图片准备阶段。

标准引擎会按层次尝试读取 `assets/res/default.json`、`phone.json`、`xxhdpi.json`、`phone-xxhdpi.json` 以及对应暗色文件。2.99.2 在自建 UPK 中补齐这些资源别名后，加载日志中的 `Failed to open asset: assets/res/*.json` 已消失。

为确认 `render_node.cpp UpdateAll ... component is null` 与 `SetRootRect ... view scale is zero` 是否由自建页面引起，2.99.1 用同一环境加载健康内置 `todaystep.upk` 做 A/B。`todaystep` 同样出现这些日志，而且缺少 `assets/res` 文件时报错更多。两次日志里 `t6.g` 均为 `0,0-0,0`，ULEView 记录 `isSurfaceAvailable=false`，说明日志来自手机端手表视图未挂载且尺寸为零的通用状态。当前证据只能确认页面解析、数据绑定、图片解析和首帧回调，不能替代真实手表屏幕的视觉验收。

标准版更新链路在 2.99.0 中还暴露出问题。健康实际创建的是 `x5.b0` 包装对象，即使 `u0()` 被切换到标准枚举，数据通道更新仍调用 `EngineViewProxy.D(String)`，该方法只查找 Lite 字段 `c`，所以标准视图日志为：

```text
SDP.Watch.LiteSeedling ... parseDataIfNeed success
SDP.Watch.EngineViewProxy ... parseData error, lite is null
```

反编译插件 17.22.8 后确认，标准视图的正确更新入口是 `EngineViewProxy.X(String, UTraceContext)`，它调用 `t6.g.k0(String, String)`。2.99.2 在 `z5.d.D(String)` 上安装重定向，仅当字段 `b` 存在标准视图时转入 `X()`，Lite 路径保持原逻辑。真机更新日志变为：

```text
OHealthBridge.MiUms: standard update routed via EngineViewProxy.X()
SDP.Watch.EngineViewProxy: updateData after
ULEView : panta-sugg-ULE:updateData [updateData view]: t6.g..., jsonData length: 840
```

手机端 `t6.g` 的 Flutter Surface 仍未就绪，`t6.g.k0()` 会把数据暂存等待表面可用，因此日志没有继续进入可见刷新。这属于手表视图在本机的显示边界，更新方法调用链已经走通。

2.99.2 还为健康 transport 增加本地快照镜像，状态写入健康自身私有 SharedPreferences。Provider 正常时优先读取 Provider；Provider 被系统停止调用返回 `Unknown authority` 时改用本地上次快照。实测 Provider 不可用期间，状态轮询日志依次出现 `provider unavailable, using local snapshot`、`inject ... source=local ... result=0` 和 `standard update routed via EngineViewProxy.X()`，同一原生回调可以继续更新。首次建卡所需的决策查询与 UPK 读取仍依赖 Provider 可解析。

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
