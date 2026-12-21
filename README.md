# OHealthBridge

**让 OPPO / 一加 手表在非 OPPO 手机上，也能与手机同步勿扰状态和闹钟。**

OPPO 健康把手表联动能力绑在 ColorOS 私有接口上。换到小米 HyperOS、荣耀 MagicOS、三星 One UI 或原生 Android 后（目前仅在小米手机上，搭配 OPPO Watch X3实测通过），手表收不到手机的勿扰变化，手机闹钟也不会在手表上响。本模块通过 LSPosed 在运行时补齐这些能力——不修改 OPPO 健康。

| | |
|---|---|
| 运行方式 | [LSPosed](https://github.com/LSPosed/LSPosed) 或兼容的现代 libxposed 框架，作用域已内置 |
| 目标应用 | OPPO 健康 `com.heytap.health` 6.7.x – 6.9.x、6.10.15、6.11.10 |
| 系统要求 | Android 8.0+，已 Root |
| 下载 | [最新版本](https://github.com/18wake/OHealthBridge/releases/latest) |

## 功能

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
cd OHealthBridge && bash build.sh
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



## 多应用流体云（试验）

在 OPPO 健康 6.11.10 上，进入 OHealthBridge 打开「多应用流体云（试验）」并保存，再重新打开 OPPO 健康。可将受支持应用的实时通知转为手表流体云卡片，覆盖高德地图、百度地图、公交地铁、打车、外卖快递、取餐取件及铁路航班行程。卡片内容取决于手机通知提供的信息，显示样式取决于手表固件。公交地铁与打车卡片在导航结束或页面销毁时会自动从手表撤下。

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

## 已知限制

- “手表 → 手机”方向的勿扰写入依赖勿扰访问授权（Root 授予）或 Root 兜底；“手机 → 手表”方向无需任何权限
- 个别 ROM 可能拒绝 `cmd notification allow_dnd`，此时使用 Root 兜底
- 锁屏步数小部件不在实现范围内

## 免责声明

本模块仅供个人学习与研究，通过运行时 Hook 增强自有设备的互联互通能力，不修改、不分发 OPPO 健康应用本身。使用产生的一切后果由使用者自行承担。

## 许可

[MIT](LICENSE)

