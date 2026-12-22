# 桌面 JVM 回归测试

在仓库根目录用 PowerShell 执行以下命令。

```powershell
python tests/run_jvm_tests.py
```

需要 Python 3.9+、JDK 17（`java`、`javac` 在 PATH 中）、Android SDK platform-34 和 build-tools 36.0.0。脚本读取 `ANDROID_HOME`，未设置时沿用 `../analysis/tools/android-sdk`。Kotlin 1.9.23 从用户目录下的 `.gradle/wrapper/dists` 查找，也可以通过 `KOTLIN_LIB` 指定 Gradle 8.9 的 `lib` 目录。

脚本优先使用 `build/music-deps` 中已有的四个原始归档和用户 Gradle 缓存中的 `org.json`。缺少的归档从 Maven Central 下载到系统临时目录。所有归档先校验 SHA-256，AAR 只取 `classes.jar`。退出时自动清理临时目录，保留已有缓存和 `build/`。无需签名、手机或 APK 构建。

## 编译和运行

1. 编译 `apistub/`、生成并编译相机 AIDL 接口，再用 `K2JVMCompiler -jvm-target 11` 编译相机 Kotlin。
2. `src/` 使用 `javac -encoding UTF-8 -source 8 -target 8 -bootclasspath android.jar`。类路径依次为 API 桩、相机和模块输出目录、Kotlin stdlib、DexKit、FlatBuffers、libxposed service、libxposed interface。
3. 编译 `tests/dev`，按文件名逐个运行 `*Test.java` 的 `main`。运行类路径依次为测试输出、上一步的模块类路径、`json-20180813.jar`、`android.jar`。真实的 JSON 实现必须排在 Android 桩之前。脚本会在编译或断言失败时以非零状态退出。

## 依赖校验

| 归档 | SHA-256 |
| --- | --- |
| DexKit 2.3.1 AAR | `da4448017a2a66dd299da2a300db05987e253aa6e865ad7a7879a7a48906b373` |
| FlatBuffers Java 23.5.26 | `8d10cac2ea9878896077ba437d76fdb1b9a07f55a863c560bb8a024b04103f8b` |
| libxposed service 102.0.0 AAR | `a665e4af4638924047f5d5cb610553e15bc2c0ea2ce64a27afb6dee257ff014c` |
| libxposed interface 102.0.0 AAR | `4e0b76d6050be1d3dc0d35525180ad7d9b60a47fd8d8fe1d18c2bdc840be9ddb` |
| org.json 20180813（仅桌面测试） | `518080049ba83181914419d11a25d9bc9833a2d729b6a6e7469fa52851356da8` |

## MiUMS 多业务改造检查记录

当前分支已同步上游原生铁路支持（`TrainBusiness`、`TravelSeedlingChannel` 等），本地不再保留独立的 12306 原型、诊断 Hook 或专用测试。新增的 14 项通知路由检查覆盖两种模式下的出行、外卖、地图及模块自排除；高德首卡重试修复另增 `NativePublishPolicyTest` 20 项，高德失联清理另增 `NativeCleanupQueueTest` 27 项。新增测试数量以当前运行结果为准，下表保留改造阶段的历史结果。

基线为已包含流体云设置修复的 2.100.27 工作区。阶段 3 的全量编译覆盖 90 个模块 Java 文件。

| 测试类 | 改造前 | 阶段 1～2 | 阶段 3 |
| --- | ---: | ---: | ---: |
| ChargeCycleTest | 78 | 78 | 78 |
| AmapMessageTest | 100 | 100 | 100 |
| FluidAuditTest | 37 | 37 | 37 |
| FluidSettingsHooksTest | 10 | 10 | 10 |
| MiUmsTest | 35 | 35 | 35 |
| MultiInstanceTest | — | — | 67 |
| UmsBusinessTest | — | 87 | 87 |
| UmsSubscriptionLedgerTest | 136 | 149 | 149 |
| WatchPolicyTest | 70 | 70 | 70 |
| **合计** | **466** | **566** | **633** |

`MultiInstanceTest` 使用未登记的合成双卡业务，检查同毫秒建卡、实例与时间戳匹配、受保护的插件方法、8 小时时限、两套模板、独立恢复和同名通道的确认隔离。它不需要设备。

### 额外模拟记录

以下检查使用一次性的桌面模拟环境，单独计数，未包含在上述脚本中。Android 系统服务、健康回调和手表连接均由测试替身提供。

- 阶段 1～2 对照旧 Provider，除新增的服务号、时间和随机令牌外，254 条记录一致。第二服务隔离检查 31 项，健康端检查 27 项通过。
- 阶段 3 再次对照阶段 2 的高德 Provider，254 条记录一致。另有 140 项并发模拟通过，包含高德与合成业务共存、同业务两张卡、按版本读 UPK、单卡失联、仅续期不重投、跨引擎切换、确认队列部分失败、独立撤卡、Provider 重建和整表重连。
- 三个线程分别向两个服务的三个卡位同时写入，每轮每张卡 75 帧，共 4 轮、900 帧。期间反复清空其中一张卡。每轮结束时三张卡的末帧与对应输入一致，全部清空后决策行数为零。

### 实机回归

新包获准构建后，先执行 [原有回归清单](miums/MULTI_BUSINESS_REFACTOR.md#95-实机回归维护者授权构建之后)。引入第二个真实业务时还要核对以下场景。

1. 高德与双卡业务同时在线，检查三行决策、三个实例号及各自通道。分别更新并撤销，其他卡保持原内容和提醒档位。
2. 同一服务两张卡选用不同版本，核对 UPK 查询、引擎日志和手表实际显示。切换一张卡的模板后，旧通道不得再收到新模板的帧。
3. 单卡失联时让另一张已确认卡续期，恢复后核对补发次数。断开并重新连接手表，核对各活动卡的独立补发。
4. 在长时业务存活期间重启健康和模块，检查重订阅与超时清理。覆盖安装时验证原有高德快照和设置页。
