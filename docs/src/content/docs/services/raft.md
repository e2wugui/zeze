---
title: "Raft 共识实现"
sidebar:
  order: 3
---

Zeze 实现了完整的 **Raft 共识算法**，用于构建高可用的有状态服务。Raft 保证在少数节点故障的情况下，集群仍然能够正确地提交和复制日志，维持数据一致性。Zeze 的 ServiceManager 和 GlobalCoordinator 均支持 Raft 模式部署。

## 核心组件

### Raft

`Zeze.Raft.Raft` 是 Raft 算法的核心实现，管理节点的状态转换（Follower、Candidate、Leader）、日志复制和选举超时。

```java
// 创建 Raft 实例
var stateMachine = new MyStateMachine();
var raft = new Raft(stateMachine, nodeName, raftConfig);
```

Raft 的关键状态：

- **Follower**：被动接收 Leader 的日志复制和心跳
- **Candidate**：发起选举，请求其他节点投票
- **Leader**：处理客户端请求，将日志复制到所有 Follower

Raft 通过低精度定时器（`lowPrecisionTimer`）驱动选举超时和心跳发送。`leaderHeartbeatTimer` 控制心跳间隔，`electionTimeout` 使用随机化策略避免选举活锁。

### StateMachine

`Zeze.Raft.StateMachine` 是应用状态机的抽象基类，用户需要继承并实现以下接口：

```java
public abstract class StateMachine extends ReentrantLock {
    // 将状态机快照保存到指定路径
    public abstract SnapshotResult snapshot(String path) throws Exception;

    // 从快照文件恢复状态机
    public abstract void loadSnapshot(String path) throws Exception;

    // 重置状态机（可选，用于无快照时的初始化）
    public void reset() { }
}
```

StateMachine 还负责注册 **Log 工厂**，将 Log 类型 ID 映射到构造函数：

```java
public class MyStateMachine extends StateMachine {
    public MyStateMachine() {
        addFactory(AddCountLog.TypeId_, AddCountLog::new);
    }

    @Override
    public SnapshotResult snapshot(String path) throws Exception {
        // 序列化状态到文件
    }

    @Override
    public void loadSnapshot(String path) throws Exception {
        // 从文件恢复状态
    }
}
```

### Log

`Zeze.Raft.Log` 是 Raft 日志条目的抽象基类。每个 Log 代表一次状态机操作。用户需要实现 `apply` 方法和 `typeId` 属性：

```java
public class AddCountLog extends Log {
    private int delta;

    public AddCountLog(IRaftRpc req) {
        super(req);
    }

    @Override
    public long typeId() {
        return TypeId_; // 在 StateMachine 中唯一
    }

    @Override
    public void apply(RaftLog holder, StateMachine sm) throws Exception {
        ((MyStateMachine)sm).count += delta;
    }
}
```

Log 通过 `unique`（`UniqueRequestId`）字段实现重复请求检测。当 `uniqueRequestExpiredDays`（默认 7 天）内的重复请求到达时，Raft 直接返回已缓存的结果（`RaftApplied`），而不是重复执行。

### Server

`Zeze.Raft.Server` 是 Raft 节点的网络层，继承自 `HandshakeBoth`，同时配置 Acceptor（接收其他节点连接）和 Connector（连接其他节点）。它处理以下 Raft 协议：

- **AppendEntries**：Leader 向 Follower 复制日志
- **RequestVote**：Candidate 请求投票
- **InstallSnapshot**：Leader 向落后较多的 Follower 发送完整快照

### Agent

`Zeze.Raft.Agent` 是 Raft 集群的客户端，管理 Leader 连接，自动处理 Leader 切换和请求重发：

```java
var agent = new Agent("MyApp", raftConfig, config);
agent.setOnSetLeader(this::onLeaderChanged);
agent.start();
```

Agent 的关键行为：

- **Leader 跟踪**：维护当前 Leader 的连接，Leader 变更时自动切换
- **请求重发**：发送到旧 Leader 的请求会失败并自动重发到新 Leader
- **Pending 管理**：未完成的请求保存在 pending 队列中，Leader 切换时重新发送

### ProxyAgent

当多个 Raft 实例运行在同一进程内时，可以使用 `ProxyAgent` 共享网络连接。`ProxyAgent` 通过 `ProxyServer` 将请求转发到实际的 Raft 节点，减少连接开销。

## 选举与日志复制

### 选举流程

1. Follower 在 `electionTimeout`（`leaderHeartbeatTimer + 100 + random(0, electionRandomMax)`）内未收到 Leader 心跳
2. 转换为 Candidate，自增 term，向所有节点发送 `RequestVote`
3. 获得多数票后转换为 Leader，开始发送心跳和日志复制

### 日志复制

Leader 通过 `AppendEntries` 将日志复制到所有 Follower：

- `nextIndex`：下一个要发送给该 Follower 的日志索引
- `matchIndex`：已确认复制到该 Follower 的最高日志索引
- `maxAppendEntriesCount`（默认 500）：每次 AppendEntries 最大打包日志数

当日志被复制到多数节点后，Leader 将其标记为已提交（committed），并通过 `apply` 应用到状态机。

### Java RocksRaft 并发模式

`Rocks` 状态机当前仅支持悲观模式（`RocksMode.Pessimism`），不会像经典 `Zeze.Transaction` 那样自动执行乐观版本校验与 redo 重试。多个并发事务访问同一 key 时，须由业务侧通过 `Transaction.addPessimismLock(PessimismLock)`（例如 `GlobalCoordinatorWithRaft` 的 `GlobalLockey`）或外部串行化机制保证隔离。

`RocksMode.Optimistic` 已标注 `@Deprecated`，在 `Rocks` 构造器中会在初始化任何 Raft/RocksDB 资源前直接抛出 `UnsupportedOperationException`（传 `null` 抛出 `NullPointerException`），避免误用导致静默丢更新。

### Java RocksRaft 动态字段

RocksRaft 表的 `kind="rocks"` Bean 可将具名动态类型用作字段或集合值。例如在模块中声明 `<dynamic name="PayloadValue"><value bean="Payload:7"/></dynamic>`，字段可使用 `PayloadValue`、`list[PayloadValue]`、`map[K,PayloadValue]` 或 `sortedmap[K,PayloadValue]`。载荷也须声明 `kind="rocks"`。同一编号可以在不同的动态类型中映射到不同的载荷。

使用自定义类型映射时，仍须用 `<value>` 声明工厂可能返回的每个具体载荷类。生成器据此注册载荷内部的日志工厂。自定义映射可以指定实际使用的编号，正向和反向映射须对应同一具体载荷类。

RocksRaft 的 `sortedmap` 和排序映射日志统一使用键类型的自然顺序。完整值和增量日志传输键值数据，各节点按相同的自然顺序构造和重放。

生成的 RocksRaft Bean 解码完整值时，省略的标量和集合字段按编码规则恢复为零值或空值。例如 GlobalCoordinator 的 `BCacheState.Modify` 新建时为 `-1`，完整值中省略该字段时解码为 ServerId `0`。生成的子 Bean 或 BeanKey 整个标签缺失时，按只有结束字节 `00` 的 Bean 体解码，递归应用各持久化字段的缺失规则。XML 初始值仍用于新建对象。复用解码时，子 Bean 原地更新并保留 `transient` 字段，BeanKey 解码到新对象后替换。

用动态字段的 `setBean` 替换载荷，用 `clear` 清空。向动态集合插入元素时，先调用生成的 `newDynamicBean_字段名()` 创建该字段的包装器。用生成的 `RegisterRocksTables(rocks)` 注册表及其日志工厂，再启动 Raft server。手写表模板也须在启动前完成相同的注册。

普通 RocksRaft 日志沿用原编码。启用动态字段写入前，先升级所有可能接收日志或恢复数据的节点，确保它们使用同一套字段映射。仍有日志、快照或表值使用旧映射期间，保留字段 ID 以及既有载荷编号和类型的对应关系。

## 快照机制

当日志数量超过 `snapshotLogCount`（默认 1,000,000）时，Raft 触发快照：

1. Leader 锁定状态机，将当前状态序列化到文件
2. 记录 `lastIncludedIndex` 和 `lastIncludedTerm`
3. 截断已快照的日志，释放磁盘空间
4. 对于落后较多的 Follower，Leader 通过 `InstallSnapshot` 发送完整快照

`snapshotCommitDelayed` 配置可以在快照后延时提交，用于保护日志不被过早截断。

### 应用水位恢复

Java `StateMachine` 提供 `apply(RaftLog)`、`readAppliedWatermark()` 和请求终态存根接口。支持原子应用的状态机须将业务修改、水位 `(index, term)` 与终态存根同批提交，并通过 `hasAtomicAppliedState()` 声明该能力；普通状态机保留原日志应用和日志库去重路径。RocksRaft 与 Dbh2 使用状态机库保存水位及终态存根。

Raft 启动时总是调用 `recover(snapshotFile)`，无已提交快照时参数为 `null`。水位校验通过后从该位置恢复 `lastApplied`，同时以水位恢复 `commitIndex` 的下界，防止已应用前缀被冲突日志截断。水位缺失、越界或与日志头不匹配时，状态机回退快照恢复或无快照 reset。收到的 InstallSnapshot 仍走快照装载；边界小于 `max(commitIndex, lastApplied)` 的旧快照成功忽略并清理接收文件，最终安装前再次检查。这样既保护已应用的数据，也保护后台 apply 尚未处理的已提交日志，避免分块接收期间进度推进造成状态回退或误触发致命错误。

## RaftConfig 配置

RaftConfig 通过 XML 文件加载，支持以下关键参数：

```xml
<raft Name="127.0.0.1_10004"
      DbHome="raft_data"
      AppendEntriesTimeout="2000"
      LeaderHeartbeatTimer="2200"
      ElectionRandomMax="300"
      MaxAppendEntriesCount="500"
      SnapshotLogCount="1000000"
      BackgroundApplyCount="500"
      UniqueRequestExpiredDays="7">
    <node Host="127.0.0.1" Port="10004" />
    <node Host="127.0.0.1" Port="10005" />
    <node Host="127.0.0.1" Port="10006" />
</raft>
```

| 参数 | 默认值 | 说明 |
|------|--------|------|
| `AppendEntriesTimeout` | 2000 | 日志复制超时（毫秒） |
| `LeaderHeartbeatTimer` | 2200 | 心跳间隔，须大于 AppendEntriesTimeout + 200 |
| `ElectionRandomMax` | 300 | 选举超时随机上限 |
| `MaxAppendEntriesCount` | 500 | 每次复制最大日志数 |
| `SnapshotLogCount` | 1000000 | 触发快照的日志数量阈值 |
| `SnapshotCommitDelayed` | false | 快照后是否延时提交 |
| `BackgroundApplyCount` | 500 | 后台应用日志的批量大小 |
| `UniqueRequestExpiredDays` | 7 | 重复请求检测过期天数 |

## 与其他组件的关系

- **ServiceManager**（[服务发现](./service-manager.md)）：ServiceManagerWithRaft 基于 Raft 实现高可用。
- **GlobalCoordinator**（[缓存同步](./global-coordinator.md)）：GlobalCoordinatorWithRaft 基于 Raft 实现持久化。

## 参考文档

可阅读 `zeze/Zeze/Raft/` 下的 `Raft.mhtml`、`raft.pdf`、`OngaroPhD.pdf`。

## RaftRpc ResultCode 含义

| ResultCode | 含义 |
|---|---|
| `RaftApplied` | Raft 发现请求是重发的，但已经成功处理过 |
| `RaftExpired` | 请求过期了，无法判断是否被成功处理 |
