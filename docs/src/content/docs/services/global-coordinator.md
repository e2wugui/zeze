---
title: "GlobalCoordinator 缓存同步"
sidebar:
  order: 2
---

GlobalCoordinator（简称 Global）是 Zeze **缓存一致性**协议的核心组件。在分布式事务中，多个服务器可能同时缓存同一份数据，GlobalCoordinator 通过权限模型（Modify/Share/Invalid）协调各服务器的缓存状态，保证事务的正确性。GlobalCoordinator 是 Zeze 实现无死锁乐观锁事务的关键基础设施。

## 缓存同步协议

GlobalCoordinator 使用三种权限状态管理缓存记录的访问控制：

- **Modify**：排他写权限。同一时刻只有一台服务器可以持有 Modify 权限。持有 Modify 的服务器可以直接修改数据而无需通知其他服务器。
- **Share**：共享读权限。多台服务器可以同时持有 Share 权限，但此时任何服务器都不能修改数据。
- **Invalid**：无权限。服务器不持有该记录的任何缓存。

### Acquire 协议

服务器在事务执行过程中通过 `Acquire` 请求向 GlobalCoordinator 申请权限。申请 Modify 时，GlobalCoordinator 需要先向当前持有者发送 **Reduce**（降级）请求，将其权限降低到 Share 或 Invalid。

```java
// 在 GlobalAgent.acquire 中，根据 globalKey 的哈希值选择对应的 GlobalCoordinator Agent
var agent = agents[getGlobalCoordinatorHashIndex(gkey)];
var rpc = new Acquire(gkey, state); // state 为 Share 或 Modify
rpc.SendForWait(socket, acquireTimeout).get();
```

### Reduce 协议

当 GlobalCoordinator 需要降级某台服务器的权限时，向该服务器发送 `Reduce` 请求。服务器收到后，在本地执行缓存降级操作：

- **ReduceInvalid**：完全释放缓存记录。
- **ReduceShare**：将 Modify 降级为 Share。

降级结果返回给 GlobalCoordinator 后，GlobalCoordinator 再将权限授予申请者。

### 权限转换流程

典型的 Modify 申请流程：

1. 服务器 A 向 GlobalCoordinator 发送 `Acquire(Modify)` 请求
2. GlobalCoordinator 发现服务器 B 当前持有 Modify 权限
3. GlobalCoordinator 向服务器 B 发送 `Reduce(Invalid)` 请求
4. 服务器 B 执行本地缓存降级，返回成功
5. GlobalCoordinator 将 Modify 权限授予服务器 A，返回成功

## 运行模式

### 单机/分片异步模式 (GlobalCoordinatorServer)

使用非阻塞异步状态机处理 Acquire/Reduce，在等待远程 Reduce 响应时不阻塞线程，而是通过回调机制继续处理，适合高并发场景。

所有协议以 `DispatchMode.Direct` 方式在 IO 线程上直接执行，避免线程切换开销。

```bash
java -cp ... Zeze.Services.GlobalCoordinatorServer -port 5002
```

### Raft 模式 (GlobalCoordinatorWithRaft)

Raft 模式将 GlobalCoordinator 的状态（权限分配记录、服务器会话信息）持久化到 Raft 集群的 RocksDB 中。使用**悲观锁**（`RocksMode.Pessimism`）保证事务的原子性。

Raft 模式下 Reduce 操作使用 `reduceWaitLater` 异步发送并等待结果，不阻塞 Raft 事务线程。

同一 Raft 组的所有节点必须共用数据库并配置相同的 `DeploymentId`、`ShardIndex` 和 `ShardCount`。首次启动时，Leader 通过共识写入这三项。重新打开已有目录和切主时会核验绑定，配置不一致的节点不能发放或续签租约。请修正配置后重启该节点。

已有会话或锁记录但缺少部署绑定的旧集群无法自动确认原部署身份。升级前应停服并等旧租约和写入全部结束，保留旧目录备份，用全新 Raft 数据目录和独立的部署标识统一启动新集群。

```bash
# 单节点
java -cp ... Zeze.Services.GlobalCoordinatorServer -raft 127.0.0.1_5556 -raftConf global.raft.xml

# 本地启动所有节点
java -cp ... Zeze.Services.GlobalCoordinatorServer -raft RunAllNodes -raftConf global.raft.xml
```

## 客户端 (GlobalAgent)

`GlobalAgent` 是 GlobalCoordinator 的客户端代理，管理与一个或多个 GlobalCoordinator 实例的连接。它根据 `globalKey` 的哈希值将请求路由到对应的 GlobalCoordinator Agent，支持多 GlobalCoordinator 实例的水平扩展。

```java
// GlobalAgent 根据哈希选择 Agent
public int getGlobalCoordinatorHashIndex(Binary gkey) {
    return Integer.remainderUnsigned(gkey.hashCode(), agents.length);
}
```

GlobalAgent 负责处理 Reduce 请求：收到 Reduce 后，找到本地的 Table 并调用 `reduceInvalid` 或 `reduceShare` 执行本地缓存降级。

## AchillesHeel 守护

普通版与 Raft 版的 `LeaseDurationMs` 默认是 30 秒。显式配置的正租期范围为 500 至 2,147,480,647 毫秒。客户端默认空闲 3 秒发送心跳，最短心跳间隔为 100 毫秒。下限为调度、网络往返和重试留出时间，上限保证加上最多 3 秒的宽限期后，外部守护进程的强杀超时仍能用有符号 32 位整数表示。生产环境还需为暂停和重连预留时间。

已有部署将租期和回收期限绑定在控制记录中。若原租期低于 500 毫秒，应先停止旧部署并确认旧租约全部失效，再用独立的部署标识和统一的新超时配置启动，避免在同一控制记录上混用两套期限。

GlobalCoordinator 内置 **AchillesHeel** 守护机制，定期检测服务器连接活跃度。如果某台服务器超过 `globalDaemonTimeout` 未活跃，GlobalCoordinator 会主动踢掉该服务器的连接并释放其所有权限。这防止了服务器异常退出后权限永久无法释放的问题。

## 性能影响

缓存同步是分布式事务的主要开销来源：

- **Share 申请**：通常只需一次网络往返（与 GlobalCoordinator 通信）
- **Modify 申请**：至少需要两次网络往返（向 GlobalCoordinator 申请 + GlobalCoordinator 向持有者 Reduce）
- **Reduce 超时**：如果 Reduce 请求超时，申请会失败并触发事务重试

## XML 配置

```xml
<GlobalCoordinator
    InitialCapacity="10000000"
    MaxNetPing="3000"
    ServerProcessTime="14000"
    ServerReleaseTimeout="60000" />
```

| 属性 | 说明 |
|------|------|
| `InitialCapacity` | 全局缓存状态 HashMap 初始容量 |
| `MaxNetPing` | 最大网络延迟（毫秒） |
| `ServerProcessTime` | 服务器处理时间阈值 |
| `ServerReleaseTimeout` | 服务器释放超时时间 |

Java客户端将最后一次致命退出保存纳入已有释放预算：先拒绝新提交、等待已获准发布的事务，再在剩余合法权限窗口内重试保存，最多30秒。默认60秒释放配置能为这次保存留出时间；减小该值会缩短保存机会，部署时应覆盖扫描、调度、在途事务和后端IO开销。它不是应答前持久化的保证，Table异步提交仍可能在持续后端故障或断电时丢失未落盘值。

使用外部看门狗时，`Zeze.Services.Daemon` 和它启动的 GS 必须使用同一版本，升级或回滚时一起替换。GS 启动须收到 Daemon 对注册及所有 GlobalCoordinator 分片配置的成功确认，等待上限沿用 `GlobalCoordinatorLoginTimeout`。GS 用独立的通信线程通过本机 UDP 周期上报各 GlobalCoordinator 的最近活跃时间，正常停机时发送注销并等待确认。Daemon 按最后一次有效上报判断超时，权限到期时立即强杀。GS 收到 `Release` 时按本地活跃时间判断是否仍需释放。GS 与 GlobalCoordinator 的 Login 协议保持兼容。任意长暂停后恢复、旧进程退出后远端数据库请求迟到生效，仍需要独立的后端授权校验。

## 与其他组件的关系

- **ServiceManager**（[服务发现](./service-manager.md)）：GlobalCoordinator 可以独立运行，不依赖 ServiceManager。
- **Raft**（[Raft 共识](./raft.md)）：Raft 模式下 GlobalCoordinator 通过 Raft 实现高可用和数据持久化。
