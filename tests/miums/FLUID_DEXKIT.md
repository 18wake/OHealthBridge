# 流体云 Hook 适配核查

本次核查以健康 6.13.2_002f743_261208 和模块内置 Seedling SDK 为基准。健康主包与插件分别扫描，缓存同时记录两个 APK 的时间和长度。变更定位规则时同步更新 CoreDexResolver.SCHEMA_VERSION。

| 入口 | 动态定位依据 | 未命中时的处理 |
| --- | --- | --- |
| 卡片发送、输出、转换 | 发送参数、事件管理器、转换方法特征字符串 | 已知版本签名 |
| 公交专用卡分类 | 高德、百度服务号与两个 String 参数 | 已知分类方法 |
| 建立通道、首帧、回执 | CardManagerProxy、SeedCardEngine、SeedlingCard 和参数、返回值 | 旧版方法仍须通过签名检查 |
| 数据归属、撤卡 | CardViewInfo、监听器与转换器字段类型，注入器的业务字符串 | 旧版入口，无法确认时不写入清理进度 |
| 支持能力与设置页 | NTF_Ability、OSUtils、AppSettings、协程参数 | 原版公开方法和旧版混淆入口 |
| 插件引擎 | 引擎枚举常量、返回枚举的实例方法、SeedlingIntent 返回类型 | 已知插件版本 |
| 插件更新与字体配置 | EngineViewProxy、ULEView、SystemUtils 及签名 | 延迟到对应类加载时安装 |
| 高德图片、百度引导 | 高德资源回调完整签名，百度业务特征与参数 | 旧名与签名复核 |

Android 框架方法、高德公开 AJX 桥、SDK 公开接口和生成的 protobuf 存取方法仍按公开契约调用。旧版 FluidManager.init、normalizeFluidBundle、isDuplicateFluidSeedingCard 等在新版本中可能已经内联或消失，没有可靠特征时跳过，禁止把任意布尔方法当作替代。6.13.2 的通知档位和指示窗分别检查转换输出及 setUpdateIndicator 路径。

## 回归步骤

1. 运行 python tests/run_jvm_tests.py，检查 FluidMethodsTest 的过期缓存、重载歧义、字段类型及降级测试。
2. 模块更新后重启健康，核对冷启动扫描和下一次启动缓存。插件类可能在首张卡到来后才加载。
3. 在高德开启公交地铁导航，核对手表专用卡、站点、换乘、更新和主动撤销。随后切换独立步行，检查旧卡不会复活。
4. 复测百度公交、设置页开关和手表断连重连。入口安装成功不能替代手表显示验证。
