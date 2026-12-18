# 虚拟 UMS 的导航订阅能力

本文描述 `feat/ums-subscription` 分支的订阅实现。当前只注册高德导航一个业务，但订阅状态机不包含导航专用字段，后续业务可以复用同一账本和跨进程协议。

## 职责边界

```text
高德导航快照
    ↓ miumsSetState
VirtualUmsProvider（模块进程）
    导航决策、UPK、导航快照
    UmsSubscriptionLedger：权威订阅、代次、确认、重试、租约
    ↕ ContentResolver.call
NativeSeedlingClient（健康 transport 进程）
    实时 callbackId → owner、原生通道写入、接收确认、销毁通知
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

相同 `session + serviceId + channelId + nonce` 再次登记是幂等的，保留令牌和确认状态。同一通道的新 `nonce` 会替换旧记录。不同 callbackId 各自独立投递和确认。

## 跨进程命令

所有命令沿用 `content://com.oplus.pantanal.ums.statictis` 的 `ContentProvider.call`。参数放在 Bundle extras 中，避免把大载荷和二进制字段拼进命令字符串。

| 方法 | 调用方 | 作用 |
| --- | --- | --- |
| `miumsSubscribe` | 健康 | 登记原生通道，返回订阅令牌和租约；只接受当前活动导航实例 |
| `miumsPollDelivery` | 健康 | 领取当前可投递帧；每次领取消耗一次尝试，并返回下次可重试延迟 |
| `miumsDeliveryResult` | 健康 | 回报本次注入调用结果；非零结果等待重试，零结果等待真实接收确认 |
| `miumsAck` | 健康 | 回报原生接收确认；必须是当前令牌、当前代次和完整内容摘要 |
| `miumsReconnect` | 健康 | 手表重新在线时重置该会话的确认与代次缓存，让当前快照重新投递 |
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

## 代次、确认与重试

- 新导航或新内容产生新代次；相同内容只续期 TTL 时不换代，也不重新投递已确认的订阅。
- 每次投递前由 UMS 领取并增加尝试次数；退避为 80、160、320、600 毫秒，之后保持 600 毫秒，最多八次。
- 原生 `pantanal.app.seedling.k.a` 接收数据后，健康执行端用整帧 UIData 的 SHA-256 回报确认。旧帧的迟到确认不会确认新帧。
- 没有确认 Hook 的兼容路径保留原策略：第一次成功返回只等待，第二次成功返回才由 UMS 确认。
- 新代次重置尝试次数和确认状态。过期租约的旧会话会被清理；健康重启后使用新会话并重新登记。
- Provider 只在订阅结构或投递状态变化时提交持久化；纯租约续期不刷盘。写盘使用独立串行锁，并在账本同一临界区内同时取得版本与记录副本，较旧的持久化不能覆盖较新的状态。登记、重连和写盘时清理过期租约，避免健康进程反复重启后旧会话持续积累。Provider 重启后可恢复未过期记录，过期记录要求健康重新登记。

## Provider 暂时失联

当前实机日志已确认模块 Provider 会被冻结，Binder 调用可能返回 `BR_FROZEN_REPLY`。因此健康仍把最新导航快照保存在私有 SharedPreferences。正常时所有投递计划都来自 UMS；只有 Provider 暂时不可达时，健康才用本地快照向**已经成功登记过**的通道做有限降级投递：

- 不创建新订阅，不执行首次建卡。
- 仍使用内容摘要、确认和相同的八次退避上限。
- 手表从离线恢复在线时，即使 Provider 仍不可达，也会清除本地降级确认并立即补发当前帧；下一次联系 UMS 时再同步重连状态。
- 新内容优先于旧内容；Provider 恢复后补写最新快照，重新登记丢失的令牌，并通知 UMS 重新投递。
- 本地降级不会写回 UMS 确认；恢复后的重投可能产生幂等重复帧，UMS 账本仍是正常状态下的唯一权威。

## 验证范围

纯 JVM 的 `UmsSubscriptionLedgerTest` 136 项检查覆盖独立通道、精确确认、旧确认拒绝、退避耗尽、无确认 Hook 回退、重连、单通道撤销、业务实例切换、租约、过期清理、检查点隔离和账本恢复。当前代码只完成静态编译与纯 JVM 检查；Provider 持久化、跨进程 Bundle 往返以及真机首卡、同卡更新、撤卡、断连重连、Provider 冻结恢复和健康重启仍需按实际健康版本验证。
