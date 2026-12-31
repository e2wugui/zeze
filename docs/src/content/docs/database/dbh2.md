---
title: "Dbh2 分布式数据库"
sidebar:
  order: 5
---

## 概述

Dbh2 是 Zeze 专有的分布式 KV 数据库，基于 RocksDB 和 Raft 共识算法构建。它不支持冲突记录的并发写（由 Zeze 事务框架保护），支持并发读取。其设计目标是提供低成本、高可靠、高分布的存储系统。

## Java 模块接入

Dbh2 位于 `projects/Dbh2`，由 `ZezeJava/settings.gradle` 注册为 `:Dbh2`。核心 `:ZezeJava` 可以单独构建。已依赖核心的应用按需添加以下依赖。

```groovy
dependencies {
    runtimeOnly project(':Dbh2')
}
```

保持 `DatabaseType="Dbh2"` 和原有数据库地址。应用创建第一个 Dbh2 库时通过 Java `ServiceLoader` 加载后端。合并 JAR 时需保留 `META-INF/services/Zeze.Transaction.DatabaseProvider`。同一个应用的多个库共享一个代理管理器，由应用统一启停。

直接引用 Dbh2 类的应用改用 `implementation project(':Dbh2')`。原先调用 `Application.getDbh2AgentManager()` 或 `tryNewDbh2AgentManager()` 的代码可从已配置的库获取管理器，例如 `((Zeze.Dbh2.Database)app.getDatabase("")).getAgentManager()`。

在 `ZezeJava` 目录运行 `gradlew.bat :Dbh2:copyJar`，将 Dbh2、核心和运行时依赖打包到 `projects/Dbh2/lib`。手动组网、压测和清库脚本及配套 XML 位于 `projects/Dbh2/test/`。本机压测还需单独启动 CommitServer，步骤见下文启动脚本。独立部署时将上述 JAR 一并复制到启动脚本同级的 `lib/`。

协议定义在 `projects/Dbh2/solution.dbh2.xml`。仓库根目录的 `gen_use_publish.bat` 会将协议和 Bean 生成到该模块的 `Gen/`，将抽象类生成到 `src/main/java/`。

专项测试在 `projects/Dbh2/src/test/`，会在本机启动所需节点。在 `projects/Dbh2` 目录运行 `test.bat` 可依次执行快速测试、集成测试和事务吞吐基准。运行 `bash test_soak.sh 1 10` 可连续执行 10 轮，汇总保存在该目录的 `soak-<日期>-<时分>/master.log`。

也可从 `ZezeJava` 目录按需运行 `gradlew.bat :Dbh2:allFastTest :Dbh2:integrationTest` 或 `gradlew.bat :Dbh2:bench`。`ZezeJava` 目录的两个测试脚本只运行通用框架测试。

要让通用框架测试连接已有 Dbh2 集群，请运行 `gradlew.bat :ZezeJavaTest:integrationTest -PzezeTestDatabase=Dbh2`。此时测试框架通过 `TestSupport` 的 `harness.TestDatabaseProvider` 接口加载 Dbh2 测试扩展。客户端配置位于 `projects/Dbh2/src/testFixtures/resources/Zeze/Dbh2/dbh2.xml`，随测试扩展单独打包。默认使用本机 7788 端口的 CommitServer，扩展只关闭由它启动的实例。

## 主要特性

- 一个 Dbh2 集群支持多个 Database，每个 Database 包含多张表
- 每张表为 KV 表，按 Key 的顺序自动分段到多个桶（Bucket）内
- 每个桶由 Raft 节点组成，提供高可用性
- 支持自动分桶（Split）和整桶迁移（Move）
- 具有动态扩容能力，负载监控自动触发再平衡

## 架构组件

### Master

Master 维护数据库、表和桶的分布信息，提供建表、桶查询和事务 ID 分配服务。

一个集群使用一个 Master。应用、Manager 和所有 CommitServer 应指向同一 Master。Dbh2 自身无需启动 ServiceManager。

CommitServer 通过 `MasterAgent` 申请 `Dbh2.TransactionId` 号段，再逐个发放事务 ID。新库从 1 开始。Master 在 `__master__` 的 `autokey` 表中持久化预留上限，重启后可能跳号。**正常重启必须保留 Master 工作目录下的 `master` 数据，单独清空会导致事务 ID 重用。** 从旧发号机制切换到 Master 发号要求使用新的空集群。已有数据的故障恢复不能按新建集群处理。

#### Master 元数据发布结果未决时的恢复

首次建表、登记迁移计划（`BeginMigration`）、提交迁移或中止迁移（包括超时中止）时，如果元数据写入报错，当前 RocksDB 实例读到的状态可能与重启后回放预写日志（WAL）的结果不同。为避免误删已发布的桶或覆盖迁移计划，Master 会暂停该表的相关拓扑变更。后续请求若报 `Publication uncertain until Master restart`，可从异常信息中确认受影响的数据库和表。定时巡检和重复请求都不会解除未决状态。

1. 检查 Master 的写入异常并排除存储故障。**保留原 Master 数据目录，使用该目录重启 Master。** 不要手动删除目标桶、修改拓扑元数据或清空回收记录。
2. 重启后核对该表的拓扑或迁移计划。首次建表或登记计划已生效时，Master 会加载正式表或在途迁移计划并保留目标桶。若未生效，Master 会从 `pending_destroy_buckets` 加载回收任务，无需再次发起建表或迁移请求。
3. 对于提交或中止结果未决的迁移，重启前查询到的「进行中」仅表示 Master 保留了原计划。重启后，已提交的迁移按新拓扑收尾，Move 的旧源桶按 `retired_move_sources` 回收。已中止的迁移按 `pending_destroy_buckets` 回收目标桶。若提交或中止未生效，原计划继续按在途迁移恢复。

### Dbh2Manager

每个 Manager 承载多个桶副本，向 Master 注册并报告负载。重启时使用原来的 `home`，保留共享的 Raft 存储、各桶目录及其 `raft.xml`。每个桶有独立的 Raft 复制组，由该组自行选举 Leader。

**只支持 Manager 创建的标准桶目录布局。** 每个副本的配置文件位于 `<home>/<数据库名>/<表名>/<portId>/<节点目录>/raft.xml`。其中 `portId` 是 Raft 名称末尾的数字编号，节点目录名由 Raft 名称中的冒号替换为下划线得到。例如 `<home>/db1/table1/25501/127.0.0.1_25501/raft.xml`。

禁止手动移动或重命名桶目录、改变目录层级或单独迁移 `raft.xml`。备份和恢复时必须保留各副本相对于 `home` 的原始路径。Manager 启动时会递归查找 `raft.xml`，但处理 Master 的销毁请求时按标准路径定位桶目录。改变层级可能导致回收遗漏实际目录，重启时再次加载已退役的副本。Manager 自主回收时对非标准路径的保护仅用于防止误删父目录。

### Dbh2Agent

应用通过 `Dbh2AgentManager` 缓存表的分桶路由，按键定位桶，读取数据并将事务提交给 CommitServer。同一应用的多个数据库应使用同一集群。

### CommitServer

集群需要至少一个可用的 CommitServer 才能提交事务。可以部署多个实例分担新事务，每个实例独立保存所协调事务的决定。**固定的 `(ip, port)` 就是协调器的名字。** 桶会按事务中记录的地址回查。另一实例可以接收新事务，无法接管原协调器的待办事务。

## 配置方式

以下示例在同一台机器上运行。跨机部署时，应将回环地址换成各方可达的固定地址，特别要确保桶能回连 CommitServer。

### Master 配置

将以下内容保存为 `master.xml`。

```xml
<zeze ServiceManager="disable">
    <CustomizeConf Name="Dbh2Config" RaftClusterCount="3"/>
    <ServiceConf Name="Zeze.Dbh2.Master">
        <Acceptor Ip="127.0.0.1" Port="10999"/>
    </ServiceConf>
</zeze>
```

### Manager 配置

将以下内容保存为 `manager0.xml`。复制为 `manager1.xml` 和 `manager2.xml`，分别把代理监听端口改为 7781 和 7782，保持 Master 端口 10999 不变。各进程使用独立的存储目录。

```xml
<zeze ServiceManager="disable">
    <ServiceConf Name="Zeze.Dbh2.Master.Agent">
        <Connector HostNameOrAddress="127.0.0.1" Port="10999" IsAutoReconnect="true"/>
    </ServiceConf>
    <ServiceConf Name="Zeze.Raft.ProxyServer">
        <Acceptor Ip="127.0.0.1" Port="7780"/>
    </ServiceConf>
</zeze>
```

### CommitServer 配置

将以下内容保存为 `commit0.xml`。配置 Master 连接后，协调器启动时即可注册，客户端可以通过 Master 发现它。若省略连接，协调器需等首次提交提供 Master 地址，客户端此时需要初始地址才能发起提交。

```xml
<zeze ServiceManager="disable" ServerId="100">
    <CustomizeConf Name="Dbh2Config" CommitRocksHome="commit0" CommitSyncWrite="true"/>
    <ServiceConf Name="Zeze.Dbh2.Master.Agent">
        <Connector HostNameOrAddress="127.0.0.1" Port="10999" IsAutoReconnect="true"/>
    </ServiceConf>
    <ServiceConf Name="Zeze.Dbh2.Commit">
        <Acceptor Ip="127.0.0.1" Port="7788"/>
    </ServiceConf>
</zeze>
```

每个实例使用独立的 `ServerId`、监听地址和持久化目录。非空的 `CommitRocksHome` 直接指定目录，不追加编号。留空时使用 JVM 属性 `-DDbh2CommitRocksHome` 指定的前缀（默认 `CommitRocks`）拼接 `ServerId`，例如 `CommitRocks100`。重启前核对实际路径，相对路径受工作目录影响。

### 客户端配置

```xml
<zeze ServiceManager="disable">
    <DatabaseConf Name="" DatabaseType="Dbh2" DatabaseUrl="dbh2://127.0.0.1:10999/dbh2_database"/>
</zeze>
```

`DatabaseUrl` 指向 Master。客户端订阅可接收新事务的 CommitServer 列表。需要预置地址时，可在 `zeze` 下添加以下定制节，多个地址用逗号分隔。只填写实际部署的实例。

```xml
<CustomizeConf Name="Dbh2Config" CommitServerAddress="127.0.0.1:7788"/>
```

首次收到非空列表前保留预置地址，之后以 Master 发布的列表为准。此后版本大于 0 的空列表会清空候选。Master 重启后短暂返回版本 0 的空列表时，客户端保留候选，直到连接 Master 已满 30 秒且所有候选均已断开才按该空列表清空。

### 超时与持久化

各进程读取各自的 `Dbh2Config`，时间单位为毫秒。调整事务超时时需同时核对协调器和桶的配置。

| 属性 | 默认值 | 作用 |
| --- | ---: | --- |
| `CommitConnectTimeoutMs` | 3000 | 客户端连接协调器的等待时间，最小 500 |
| `RpcTimeout` | 60000 | RPC 超时 |
| `PrepareMaxTime` | 80000 | 准备阶段时限，至少为 `RpcTimeout + 1000` |
| `BucketMaxTime` | 140000 | 桶回查悬挂事务的阈值，须至少比调整后的 `PrepareMaxTime` 大 60000 |
| `MigrationTimeoutMs` | 600000 | 迁移无有效进展的超时，持续推进的迁移允许超过该时长 |
| `CommitSyncWrite` | false | CommitRocks 默认使用普通写。突然掉电可能丢失已确认的提交决定，影响跨桶事务恢复。需要同步刷盘时，在 CommitServer 的 `Dbh2Config` 中显式设置 `CommitSyncWrite="true"`。 |

新桶默认按操作系统级持久化确认日志。如需同步写，在启动 Master 时设置 `-DZeze.Dbh2.Master.SyncWrite=true`。该选项写入新桶的 `raft.xml`，控制 Raft 和桶状态机的写选项。已有桶的配置和 CommitRocks 的同步写开关保持不变。

## 启动脚本

在包含 `lib/` 和上述配置文件的目录中，按顺序在独立终端运行以下命令。默认三副本配置下，等三个 Manager 就绪、CommitServer 注册后再启动应用。

```bash
java -cp "lib/*" Zeze.Dbh2.Master.Main master.xml
java -cp "lib/*" Zeze.Dbh2.Dbh2Manager manager0 manager0.xml
java -cp "lib/*" Zeze.Dbh2.Dbh2Manager manager1 manager1.xml
java -cp "lib/*" Zeze.Dbh2.Dbh2Manager manager2 manager2.xml
java -cp "lib/*" Zeze.Dbh2.CommitServer commit0.xml
```

Manager 参数为 `Dbh2Manager <home> <configXml> [-selector <n>]`。本机脚本 `allServer.bat` 已启动 Master 和三个 Manager。使用该脚本时，在 `projects/Dbh2/test/` 保存上述 `commit0.xml`，另开终端运行 `java -cp "../lib/*" Zeze.Dbh2.CommitServer commit0.xml`，注册成功后运行 `client.bat`。

## Commit 服务

客户端在发送前连接失败或收到明确的排空拒绝时，可以改选其他协调器。没有可用候选时，提交可能返回 `PreCommitConflict`。**请求发出后若结果未知，不能据此认定回滚，也不能盲目换节点重提。**

### 事务决定与重试

1. 协调器先在 CommitRocks 写入 `ePreparing`，再向参与桶发送 Prepare。桶保存事务及协调器地址，并持有相关键锁。
2. 准备成功后，协调器按事务 ID 互斥地将决定持久化为 `eCommitting`，随后向各桶投递 Commit。回滚路径将准备中的事务转为 `eAborted`，再投递 Undo。
3. 协调器通过 `CommitPoint` 保存事务状态，通过 `CommitIndex` 跟踪待处理事务。启动恢复和后台扫描会重试未完成的工作，恢复时遗留的 `ePreparing` 转为 `eAborted`。投递已确认但本地记录删除失败时，保留原提交或回滚结果，交给同一重试机制清理。

各协调器独立重试，没有跨协调器的全局投递队列。冲突键由桶的事务锁保护。带有顺序约束的事务先完成业务桶投递，最后处理栅栏或下界记录。多个桶不保证在同一时刻对读者可见。

### 悬挂事务（eCommitting）的恢复语义

超过 `BucketMaxTime` 后，桶 Leader 向原协调器调用 `Resolve(tid)`。超时只触发回查，桶不会据此自行释放锁。

| 原协调器上的状态 | 回查结果及处理 |
| --- | --- |
| 无记录或 `eAborted` | 返回 `ABORT`，桶通过 Raft 日志回滚 |
| `ePreparing` | 与提交决定互斥地转为 `eAborted`，返回 `ABORT` |
| `eCommitting` 且仍有顺序约束 | 返回 `PENDING`，协调器推进有序重试，桶保留事务并等待 |
| `eCommitting` 且无待满足的顺序约束 | 返回 `COMMIT`，桶通过 Raft 日志提交 |
| 协调器不可达 | 保留事务，退避后重试。相关键的写入和桶迁移可能受阻 |

`eCommitting` 表示提交决定已持久化，不能因重试超时而放弃。`eAborted` 与无记录的回查结果相同，失败至少 6 次且距首次失败已达 `BucketMaxTime` 后才可按失败过期策略清理。

### 排空与故障恢复

CommitServer 的 `drain()` 用于临时停机和重启。当前不支持协调器永久退役或更换地址。

- **停机前**，先调用 `drain()`。排空期间协调器拒绝新提交，继续响应 Resolve 并加快重试。返回 `true` 仅表示本协调器已无活跃提交请求和前台在途事务，且 `CommitIndex` 为空。
- **停机期间**，即使排空成功，桶仍可能因 Abort 记录已过期或 Prepare 迟到而回查历史事务。等待回查的事务可能继续持有键锁，阻塞相关键的写入和桶迁移。
- **重启时**，无论排空是否成功或进程是否异常退出，都必须使用原地址和对应的完整 CommitRocks 目录。桶会自动重试 Resolve。检查协调器注册、事务重试和桶回查是否恢复。仅启动另一个 CommitServer 无法消除原事务的悬挂状态。
- **CommitRocks 丢失或损坏时，隔离故障实例并停止相关写入，禁止用空库在原地址提供服务。** 空库会把可能已决定提交的事务回答为 `ABORT`。保留现场，核对与桶状态一致的备份和事务决定。无法确认决定时，不能靠猜测执行提交或回滚。

## Bucket 分桶机制

### 内部结构

桶按键的字节顺序管理表的一段左闭右开区间，末桶的结束键为空，表示无上界。`data` 保存业务数据，`transaction` 保存事务，`meta` 保存桶描述符、迁移脏键和回滚墓碑等元数据。桶有六种状态，分别为 `UNINITIALIZED`、`IMPORTING`、`SERVING`、`MIGRATING`、`FROZEN` 和 `DEAD`。

### 自动分桶流程

负载监控优先尝试拆分超过 `SplitLoad`（默认 4000）的热点桶。没有迁移在途且 Manager 负载超过 `SplitMaxManagerLoad`（默认 16000）的 60% 时，可尝试自动 Move。自动 Move 排除发起搬迁的 Manager，要求新接收副本的节点预计负载低于源负载和配置上限，保留的副本不重复计入。显式 Move 不受自动均衡的收益检查限制。

1. Master 登记在途迁移。源桶通过 `LogBeginMigration` 进入 `MIGRATING`，目标桶以 `IMPORTING` 接收快照。源桶持续记录脏键，目标桶通过 `LogImportBatch` 导入数据。
2. 源桶通过 `LogFreezeMigration` 进入 `FROZEN`，拒绝新的 Prepare，等待已有事务结束。增量同步覆盖更新和删除，完成后通过 `LogActivateBucket` 激活目标桶。
3. Master 原子发布新拓扑并持久保存迁移提交历史，按表、源桶 ID 和源 epoch 确认迁移 ID。源桶通过 `LogFinalizeMigration` 收尾。Split 后源桶缩小范围并恢复服务。Move 后源桶退出主拓扑，Master 在发布拓扑的同一批次将旧源桶的完整副本配置写入 `retired_move_sources`。

恢复中先向 Master 核实发布结果，已发布的迁移继续收尾，确认中止的迁移通过 `LogAbortMigration` 恢复源桶。迁移结束时以 `DeleteRange` 清理脏键。Master 每 60 秒检查迁移进展，重启后重新给予观察时间。创建目标桶前先登记 `pending_destroy_buckets`，发布成功时原子移除登记。中止或超时时尝试销毁未发布的副本，离线节点就绪后重试，所有副本确认后清除回收记录。

### Move 后的旧副本回收

Manager 继续自主回收本地副本，从首次观察到桶处于 `DEAD` 且无存活事务时开始计时。Master 从 Move 提交时开始计时，重启后重新给予完整宽限期。两者各自取 30 分钟与本进程 `BucketMaxTime` 中的较大值。若 Manager 配置了超过 30 分钟的保留要求，Master 的 `BucketMaxTime` 也应至少达到该值。

宽限期结束后，Master 在原有的 60 秒巡检中按旧副本身份重试销毁，全部确认后清除退役记录。长期离线的副本即使错过最终日志、无法再组成旧 Raft 多数派，也能在重新注册就绪后被回收。升级前已完成的 Move 没有这条记录，仍依赖原有本地回收流程。

## Raft 集成

### 重启与应用水位

每条 Raft 日志涉及的业务数据、事务、墓碑、桶元数据、请求终态存根和应用水位 `(index, term)` 通过同一个 RocksDB WriteBatch 提交。心跳也推进水位。快照边界取自持久化水位。

启动时先打开本地桶库，重建存活事务的键锁并加载墓碑。若水位在现存日志范围内且索引、任期匹配，以该水位恢复 `lastApplied` 和 `commitIndex` 下界，跳过已落盘的前缀，后续日志按 Raft 提交流程应用。首次快照前也可使用此路径。

缺少水位或校验失败时，状态机回退到已提交快照。无快照时由恢复流程重建状态机库并回放日志。Dbh2 延迟一代提交快照以保留恢复日志。请求终态存根随快照传递，在请求有效期内用于返回原结果。此过程只用于桶的 Raft 状态机恢复，不能用于重建协调器的事务决定。
