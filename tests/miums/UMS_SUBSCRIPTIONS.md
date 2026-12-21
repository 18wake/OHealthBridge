# 虚拟 UMS 的导航订阅能力

本文描述 `miums` 分支工作区的订阅实现。模块和健康 transport 进程都按服务号与卡位管理状态。当前只注册高德导航，第二业务及多实例使用合成数据验证。

## 职责边界

```text
NavigationDelegate 生成高德导航快照
    ↓ miumsSetState
VirtualUmsProvider（模块进程）
    每个活动卡位各有一份决策、快照和到期计时，按服务和版本查询 UPK
    UmsSubscriptionLedger：权威订阅、代次、确认、重试、租约
    ↕ ContentResolver.call
NativeSeedlingClient（健康 transport 进程）
    每个卡位的实时 callbackId → owner、原生通道写入、接收确认、销毁通知
```

只有健康进程持有原生 Seedling 回调对象，因此 Provider 不保存也不跨进程传递 owner。UMS 保存 `channelId`、业务实例和不透明投递令牌；健康执行端把令牌映射到实时 owner。

## 数据模型

账本中的一条记录包含：

| 字段 | 含义 |
| --- | --- |
| `serviceId`、`serviceInstanceId` | 业务与具体业务实例，目前是 `536879184` 和 `nav-<decisionTime>` |
| `subscriber`、`session` | 订阅方和其进程会话，目前是健康进程；会话变化后旧通道不会再收到数据 |
| `channelId`、`nonce` | 健康原生 callbackId 与该次通道建立的非随机重复标识 |
| `token` | UMS 发给该通道的订阅令牌 |
| `generation`、`expectedDigest` | 当前目标代次和完整 UIData 的 SHA-256 |
| `attempts`、`confirmed`、`ackedAt` | 已领取次数、是否确认、确认时间 |
| `nextAttemptAt`、`leaseUntil`、`lastSeenAt` | 下次可重试时间与健康会话租约 |

相同 `session + serviceId + serviceInstanceId + channelId + nonce` 再次登记是幂等的，保留令牌和确认状态。同一实例同一通道的新 `nonce` 会替换旧记录。即使不同实例的通道名相同，令牌也独立。回调时还要核对当前进程中的 owner。

### 卡位和实例

每个服务预先声明允许同时展示的卡片数。可选的整数 `slot` 标识稳定卡位，缺省为 0，越界、负数、字符串均被拒绝。高德只接受 0，原调用和返回字段不变。多卡业务状态包额外带 `slot`，决策行的 `isSupportMultiInstance` 为 1。

卡位 0 的实例号仍是 `<prefix><decisionTime>`，其余卡位为 `<prefix><slot>-<decisionTime>`。同一服务同毫秒建卡时依次递增时间戳，便于仅有时间戳的旧插件唯一匹配。多卡业务没有实例号也没有有效时间戳时不认领通道。撤卡、到期和换模板只关闭本轮实例的订阅，其他实例保持原代次和确认。

## 跨进程命令

所有命令沿用 `content://com.oplus.pantanal.ums.statictis` 的 `ContentProvider.call`。旧的状态和模板请求可以省略 `serviceId`，缺省或空白字符串沿用高德 `536879184`。未知服务或类型错误的请求返回 `result=false`，不会修改高德。订阅登记仍要求明确的服务号。

| 方法 | 服务号位置 | 作用 |
| --- | --- | --- |
| `miumsGetState`、`miumsClear`、`miumsRefresh` | 可选的 `extras.serviceId` 和 `extras.slot` | 读取、清空或刷新指定卡位的决策。成功状态包带字符串 `serviceId` |
| `miumsSetState` | 可选的 `arg` JSON 字段 `serviceId` 和 `slot` | `uiData` 仍为字符串，`active=false` 只清指定卡位。拒绝时只返回 `result=false` |
| `miumsSetUpk` | 可选的 `arg` JSON 字段 `serviceId` | 为指定服务安装覆盖包，仍限管理员 |
| `miumsClearUpk` | 可选的 `extras.serviceId` | 删除该服务的覆盖包，仍限管理员 |
| `queryFluidCloud` | `extras.serviceIds` | 登记表内的服务返回 1，其他服务返回 0 |

`miumsSubscribe` 等账本命令通过 Bundle extras 传参。轮询时 Provider 用只读的 `serviceIdOf(token, session)` 和 `instanceIdOf(token, session)` 选择对应快照，再由原有 `poll` 检查租约并领取。未知令牌或会话不匹配返回 `UNKNOWN`，查询本身不续租、不改代次。回报、确认和撤销仍按令牌处理。

| 方法 | 调用方 | 作用 |
| --- | --- | --- |
| `miumsSubscribe` | 健康 | 登记原生通道，返回订阅令牌和租约，只接受指定服务当前的活动实例 |
| `miumsPollDelivery` | 健康 | 领取当前可投递帧；每次领取消耗一次尝试，并返回下次可重试延迟 |
| `miumsDeliveryResult` | 健康 | 回报本次注入调用结果；非零结果等待重试，零结果等待真实接收确认 |
| `miumsAck` | 健康 | 回报原生接收确认；必须是当前令牌、当前代次和完整内容摘要 |
| `miumsReconnect` | 健康 | 客户端按令牌请求补发，未提供令牌的旧调用仍作用于整个会话 |
| `miumsUnsubscribe` | 健康 | 原生 `onDestroy` 只撤销对应令牌 |
| `miumsListSubscriptions` | 调试 | 返回当前订阅快照，用于核对状态，不包含载荷和 owner |

状态机的外部结果：

```text
UNKNOWN       令牌不存在、会话不符或租约已过期
CLOSED        业务失活或业务实例已变化
WAIT          当前代次仍在退避，retryAfterMs 后可以再领取
DELIVERY      本次领取到一帧，健康执行端负责注入和后续回报
CONFIRMED     当前代次已经确认，不重复投递
EXHAUSTED     当前代次已用完八次尝试，等待内容换代或重连
STALE         回报属于旧代次、旧内容或其他会话，不改变状态
AWAITING_ACK  注入调用成功但尚无对应的原生接收确认
RETRY         注入调用失败，已计入尝试并等待退避
```

## 登记、持久化及迁移

- `SeedlingBusinesses.forCard` 优先匹配非空服务号。仅在读取不到服务号或得到空串时按卡型查找。两者冲突时以明确的服务号为准。端点保存服务号，回调名保持 `card:<type>&<cardId>&<hostId>`。
- `virtual_ums_state` 的 `state_<serviceId>` 保存 JSON，含 `active`、`uiData`、`generation`、`decisionTime`、`deadline`、`variant`。高德沿用旧五个扁平键的值，缺少变体时根据帧恢复。新旧布局并存时以新键为准，写新键和移除旧键在同一次提交完成。清空只写回本服务的非活动状态，保留递增的代次。
- `virtual_ums_upk_override` 使用 `version_<serviceId>`。旧 `version` 只迁移给高德，值为内置 Standard 版本 `1000004` 时按无覆盖处理。文件名 `<serviceId>_override.upk` 与高德旧文件兼容。缺省覆盖版本取已有覆盖版本加一，无覆盖时从默认模板版本加一。
- 额外卡位的状态键为 `state_<serviceId>_<slot>`。健康端沿用高德的 `miums_local_snapshot`，其他卡位使用 `miums_local_snapshot_<serviceId>` 或 `miums_local_snapshot_<serviceId>_<slot>`。订阅 `records` 格式和本地快照字段均未变。旧调用方和 `push_upk.py` 无需修改。
- 多卡服务使用 `statictis/upk/<serviceId>?version=<versionCode>` 选择活动模板。不同活动模板共存且版本无法确定时返回空结果。文件 URI 带卡位和版本，打开时复核版本。管理员覆盖包仍作用于整个服务。高德保留原有查询及文件 URI。
- 业务时限上限由 `maxTtlMs()` 声明，Provider 和本地镜像统一保留 5 秒时钟容差。高德进行中 120 秒、结束 3 秒，其他业务可声明更长时间。

## 代次、确认与重试

- 新导航或新内容产生新代次；相同内容只续期 TTL 时不换代，也不重新投递已确认的订阅。
- 每次投递前由 UMS 领取并增加尝试次数；退避为 80、160、320、600 毫秒，之后保持 600 毫秒，最多八次。
- 原生 `pantanal.app.seedling.k.a` 接收数据后，健康执行端用整帧 UIData 的 SHA-256 回报确认。旧帧的迟到确认不会确认新帧。
- 没有确认 Hook 的兼容路径保留原策略：第一次成功返回只等待，第二次成功返回才由 UMS 确认。
- 新代次重置尝试次数和确认状态。过期租约的旧会话会被清理；健康重启后使用新会话并重新登记。
- Provider 只在订阅结构或投递状态变化时提交持久化；纯租约续期不刷盘。写盘使用独立串行锁，并在账本同一临界区内同时取得版本与记录副本，较旧的持久化不能覆盖较新的状态。登记、重连和写盘时清理过期租约，避免健康进程反复重启后旧会话持续积累。Provider 重启后可恢复未过期记录，过期记录要求健康重新登记。

## Provider 暂时失联

当前实机日志已确认模块 Provider 会被冻结，Binder 调用可能返回 `BR_FROZEN_REPLY`。因此健康仍把最新导航快照保存在私有 SharedPreferences。正常时所有投递计划都来自 UMS；只有 Provider 暂时不可达时，健康才用本地快照向**已经成功登记过**的通道做有限降级投递：

- 不创建新订阅，不执行首次建卡。失联期间切换模板时不再沿用旧引擎的通道，恢复后由新实例建卡。
- 失联判定按卡位记录。某卡位读写失败时，其他已确认卡片只续期不会触发补发。共享的确认和撤销队列每轮按令牌分别尝试，失败项留待下一轮处理。
- 仍使用内容摘要、确认和相同的八次退避上限。
- 手表从离线恢复在线时，即使 Provider 仍不可达，也会清除本地降级确认并立即补发当前帧；下一次联系 UMS 时再同步重连状态。
- 新内容优先于旧内容；Provider 恢复后补写最新快照，重新登记丢失的令牌，并通知 UMS 重新投递。
- 本地降级不会写回 UMS 确认；恢复后的重投可能产生幂等重复帧，UMS 账本仍是正常状态下的唯一权威。

## 验证范围

运行方式和检查数见 [JVM 测试说明](../README.md)。`UmsSubscriptionLedgerTest` 覆盖令牌归属、独立通道、精确确认、迟到确认、退避耗尽、重连、撤销、租约、检查点及账本恢复。`UmsBusinessTest` 覆盖准入、帧校验、模板变化、迁移与状态隔离。实际升级迁移、跨进程通信、健康重启、手表首卡、更新、撤卡、重连和 Provider 冻结恢复仍需在新包上验证。
