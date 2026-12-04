# OHealthBridge

**让 OPPO / 一加 / realme 手表在非 OPPO 手机上，也能与手机同步勿扰状态和闹钟。**

OPPO 健康把手表联动能力绑在 ColorOS 私有接口上。换到小米 HyperOS、荣耀 MagicOS、三星 One UI 或原生 Android 后，手表收不到手机的勿扰变化，手机闹钟也不会在手表上响。本模块通过 LSPosed 在运行时补齐这些能力——不修改 OPPO 健康，不重打包，不侵入系统。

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
- **品牌自适应**：OPPO 系手机自动闲置（原生即可用），其他品牌自动启用
- **手表相机（远程取景与控制）**
  - 在手表上查看小米相机取景、拍照，并可重新打开或退出
  - 需在 LSPosed 作用域同时勾选「OPPO 健康」与「相机」
- **手机充满电提醒**
  - 手机充满且保持充电时，向手表发送「手机电量已充满」
  - 拔电后自动复位，发送失败定时重试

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

免 Gradle，Windows + JDK 17 + Android SDK（platform-34 / build-tools 34）：

```bash
cd OHealthBridge && bash build.sh
```

产物为自签名 APK，仅供自用；正式分发请自行更换签名证书。

## 高德导航流体云（试验）

已在小米 17 Pro Max、OPPO 健康 6.11.10 和 OPPO Watch X3 上通过高德骑行模拟导航验证。表盘顶部显示高德 App 图标，展开后显示白色转向箭头、下一步转向提示和到终点的剩余距离、时间。

1. 在 OHealthBridge 打开「高德导航同步（试验）」并保存，确认 OPPO 健康已获通知使用权。
2. 如需显示到终点的剩余距离和时间，在 LSPosed 的模块作用域勾选「高德地图」。这两项数据取自高德导航，未勾选时仍可转发超级岛的转向提示。
3. 彻底关闭并重新打开 OPPO 健康和高德地图。连接手表，在高德开始导航，待手机出现超级岛后，点开手表的流体云查看卡片。

Watch X3 的兼容卡片将到终点的剩余距离和时间放在第二行，原有补充路名可能省略。

v2.48 同时支持高德导航数据中的 `route_remain_dist` 和 `route_remain_length`，并兼容带通知标签的发布方式。高德的 OPPO 驾车和步骑格式化入口会各记录一次是否实际生成过结构化载荷。日志只记录是否命中。手表卡片仍通过 OPPO 健康的外部卡片入口发送。

## 多应用流体云（试验）

在 OPPO 健康 6.11.10 上，进入 OHealthBridge 打开「多应用流体云（试验）」并保存，再重新打开 OPPO 健康。可将受支持应用的实时通知转为手表流体云卡片，覆盖百度地图、公交地铁、打车、外卖快递、取餐取件及铁路航班行程。卡片内容取决于手机通知提供的信息，显示样式取决于手表固件。高德导航仍可通过单独的「高德导航同步（试验）」开关管理。公交地铁与打车卡片在导航结束或页面销毁时会自动从手表撤下。

多应用流体云的焦点通知解析和卡片模板集成自 **酷安@无尽世界的尽头** 的 [OHealth Fluid Unlock](https://github.com/edgeofendlessworld/ohealth-fluid-unlock/tree/f6381b5b3de891f909288c31cefa3282e9b9a9d5)，原项目的 [MIT 许可证](META-INF/OHealthFluidUnlock-LICENSE.txt) 随源码和 APK 保留。

### 百度地图换乘和实时引导

v2.47 同步了上游 [feat/baidu-transit 的 d646450](https://github.com/edgeofendlessworld/ohealth-fluid-unlock/commit/d646450)。公交地铁卡片支持换乘线路、剩余站数与预计时间。普通通知仍由 OPPO 健康的「同步手机通知」处理，百度地图的常驻导航通知可作为流体云的备用数据源。

在 Android 14 及以上系统，可以在 LSPosed 为 OHealthBridge 勾选「百度地图」，然后重新打开百度地图和 OPPO 健康。结构化引导使用百度地图 22.2.20 的已知接口。百度地图实际输出逐站、步行、骑行、驾车或红绿灯数据时，模块可据此更新手表卡片。结构化引导的真机显示仍待验证。

## 手表相机（远程取景与控制）

小米相机的手表远程取景和控制功能集成自 **酷安@无尽世界的尽头** 的 [MiCamOppoWatchBridge](https://github.com/edgeofendlessworld/MiCamOppoWatchBridge)，基于提交 `4c065796056533bc1a51aadac067ca1cc8ce34fc` 适配。使用时需在 LSPosed 作用域中同时勾选「OPPO 健康」与「相机」，并重启对应应用。已在小米 17 Pro Max 上验证取景、拍照、重新打开与退出。

该上游仓库未附开源许可证，其代码保留作者来源；已获作者同意随本项目再分发，本项目的 MIT 许可证不覆盖这部分上游代码。

## 手机充满电提醒

手机充满电且保持充电时，模块通过 OPPO 健康的通知协议向手表发送「手机电量已充满」提醒。拔掉充电器后自动复位，下次充满会再次提醒；发送失败时每 15 秒重试。已在小米 17 Pro Max 上实测通过。

## 贡献者

本项目在以下上游作品的基础上合入功能，感谢作者：

- [@edgeofendlessworld](https://github.com/edgeofendlessworld)（酷安@无尽世界的尽头）—— [OHealth Fluid Unlock](https://github.com/edgeofendlessworld/ohealth-fluid-unlock)（多应用流体云、百度地图换乘）、[MiCamOppoWatchBridge](https://github.com/edgeofendlessworld/MiCamOppoWatchBridge)（手表相机）、[OppoHealthNoMusicBlacklist](https://github.com/edgeofendlessworld/OppoHealthNoMusicBlacklist)（音乐控制兼容）
- [@Endlessworld](https://github.com/Endlessworld) —— OHealth Fluid Unlock 贡献者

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

