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

在 `ZezeJava` 目录运行 `gradlew.bat :Dbh2:copyJar`，将 Dbh2、核心和运行时依赖打包到 `projects/Dbh2/lib`。手动组网、压测和清库脚本及配套 XML 位于 `projects/Dbh2/test/`。运行其中的 `allServer.bat` 和 `client.bat` 可启动本地集群和压测客户端。独立部署时将上述 JAR 一并复制到启动脚本同级的 `lib/`。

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

一个 Dbh2 集群使用一个 Master。所有应用和独立 CommitServer 通过 `MasterAgent` 向该 Master 申请 `Dbh2.TransactionId` 号段，本地逐个发放。新库从 1 开始，Master 在 `__master__` 的 `autokey` 表中同步持久化预留上限。重启后可能跳号。Dbh2 自身无需启动 ServiceManager。

**切换到 Master 发号时使用空库。** 旧库作废。停掉应用和 Dbh2 各进程后，一并清理旧 Master、各 Manager 的桶数据和各协调器的 `CommitRocks<serverId>`。正常重启需保留这些目录，单独清空 Master 会导致事务 ID 重用。

### Dbh2Manager

桶运行容器，每个 Manager 包含多个桶（Bucket），是主要的数据负载实现点。Manager 启动时从本地 `raft.xml` 文件加载已有的桶，并向 Master 注册自身信息。

### Dbh2Agent

嵌入到 Zeze 应用中，作为 Dbh2 的客户端执行数据库操作。

### CommitServer

应用默认使用独立的 CommitServer 协调事务提交（`LocalCommit="false"`）。在客户端的 `Dbh2Config` 定制节配置 `CommitServerAddress`，缺少地址会在构造 `Dbh2AgentManager` 时立即报错。`CommitServer` 进程自身始终以服务端本地协调模式启动。

```xml
<zeze>
    <CustomizeConf Name="Dbh2Config" LocalCommit="false" CommitServerAddress="127.0.0.1:7788"/>
</zeze>
```

单实例语义：事务的 commitPoint/commitIndex 集中在该 CommitServer 的 `CommitRocks` 库中，多实例部署时事务状态分散在不同服务器上、没有统一的 redo 视角，因此本配置只支持一个 CommitServer 实例（换地址需修改配置并重启应用）。

本地提交复用开库时的 Master 连接。独立 CommitServer 从首个非空提交批次取得 Master 地址并建立连接。所有客户端的 `DatabaseUrl` 应使用相同的 Master 主机名和端口，且 CommitServer 必须能直连该地址。协调器会拒绝混用多个 Master 的提交。

单机/测试场景如需进程内协调提交，须显式配置 `LocalCommit="true"`。此时应用进程内的 `Dbh2AgentManager` 随 `Application.start()` 启动，其 Commit 服务监听 `Zeze.Dbh2.Commit` Acceptor，桶在 prepare 阶段持久化此地址并用它回查悬挂事务，因此该地址必须可达。`Port="0"` 时自动分配端口，绑定后发布实际端口，适用于同机多应用部署。多 GS 生产集群启用范式 D 租约栅栏时不应使用 `LocalCommit="true"`，以免 GS 崩溃丢失 2PC commitPoint/redo 能力。

## Bucket 分桶机制

Bucket 是 Dbh2 的核心数据单元，每个桶管理一张表在一个 Key 范围内的记录。

### 内部结构

- **data**: 主数据表，存储 KV 记录
- **trans**: 事务表，存储进行中的事务信息
- **meta**: 元数据表，存储桶的元信息（`BBucketMeta`）、分桶状态和事务 ID 分配器
- **batch**: 批量写入对象，复用以提高性能

### 桶的范围管理

每个桶维护一个 Key 范围 `[keyFirst, keyLast)`，通过 `inBucket(key)` 判断记录是否属于当前桶。`keyLast` 为空时表示范围无上界。

### 自动分桶流程

1. `loadMonitor` 定时检查各桶负载
2. 负载超过 `splitLoad` 阈值时触发 `tryStartSplit(false)`（分桶）
3. 未达分桶条件但总负载较高时触发 `tryStartSplit(true)`（迁移）
4. 分桶过程：定位中间 Key -> 创建新桶 -> 数据复制 -> 原子切换元数据
5. 分桶期间新事务写入会同步到目标桶（`onCommitBatch`）

## Raft 集成

### Dbh2StateMachine

`Dbh2StateMachine` 继承自 `Zeze.Raft.StateMachine`，是 Dbh2 的 Raft 状态机实现。主要职责：

- **日志应用**: 处理 `LogPrepareBatch`、`LogCommitBatch`、`LogUndoBatch` 等日志类型
- **分桶日志**: 处理 `LogEndSplit`、`LogSetSplittingMeta`、`LogSplitPut`、`LogEndMove`
- **快照管理**: 通过 RocksDB Checkpoint 实现快照的创建与恢复
- **事务管理**: 维护进行中的事务集合，超时且协调者未决定提交（不存在/准备中）的事务自动回滚；协调者已决定提交（eCommitting）的事务只告警不自动终局（见「Commit 服务」的悬挂事务恢复语义）
- **负载统计**: 实时统计 Get/Put/Delete 等操作的 QPS，供负载监控使用

### 重启与应用水位

Java Dbh2 将一条 Raft 日志的业务数据、事务 blob/墓碑、桶元数据、分桶同步队列、请求终态存根和应用水位 `(index, term)` 写入同一个 RocksDB WriteBatch。心跳也推进水位；Tid 区间发布和分桶投递唤醒在批次提交成功后执行。快照边界读取持久水位，使快照内容与边界对应。

启动时先打开本地桶库，重建存活事务的键锁和自主 undo 墓碑，再校验水位是否落在现存 Raft 日志范围内、是否与该日志的索引及任期一致。校验通过时保留本地库，以水位恢复 `lastApplied` 和 `commitIndex` 下界，不再应用已落盘的日志前缀；水位之后的日志仍按 Raft 提交流程应用。首次快照之前也可使用此路径。

旧库无水位或校验失败时回退已提交快照；无快照则清空状态机库，从日志恢复。快照替换会清理旧事务、墓碑和回调状态，重新打开数据库时保留同步写选项，并使旧分桶队列的在途 ACK 失效。请求终态存根随快照传递，重试可返回原结果，按 Raft 的请求有效期清理。

这保证跳过已原子提交的应用前缀；崩溃发生在 WriteBatch 提交前时仍需应用该条日志。Dbh2 在运行时 RaftConfig 上启用延迟一代提交快照，保留相应恢复日志。

### 请求调度

- **查询请求**（Get、Walk、WalkKey）: 允许并发执行
- **Prepare 请求**: 分桶期间放入队列顺序执行，避免数据不一致
- **其他请求**: 在 Raft UserThread 中串行执行

## 配置方式

### 客户端配置

在 `zeze.xml` 中配置 Dbh2 数据库连接：

```xml
<DatabaseConf Name=""
    DatabaseType="Dbh2"
    DatabaseUrl="dbh2://127.0.0.1:10999/dbh2_database"/>
```

- **DatabaseUrl 格式**: `dbh2://<master_host>:<master_port>/<database_name>`
- `master_host:master_port`: Master 服务的地址和端口
- `database_name`: 数据库名称

### Master 配置

```xml
<?xml version="1.0" encoding="utf-8"?>
<zeze
    GlobalCacheManagerHostNameOrAddress=""
    GlobalCacheManagerPort="5002"
    CheckpointPeriod="60000" ServerId="0"
    CheckpointMode="Table" CheckpointFlushMode="SingleThread"
    CheckpointModeTableFlushConcurrent="4"
    ServiceManager="disable">
    <DatabaseConf Name="" DatabaseType="Memory" DatabaseUrl=""/>
    <ServiceConf Name="Zeze.Dbh2.Master">
        <Acceptor Ip="127.0.0.1" Port="10999"/>
    </ServiceConf>
    <ServiceConf Name="Zeze.Dbh2.Master.Agent">
        <Connector HostNameOrAddress="127.0.0.1" Port="10999"/>
    </ServiceConf>
    <ServiceConf Name="Zeze.Raft.ProxyServer">
        <Acceptor Ip="127.0.0.1" Port="0"/>
    </ServiceConf>
    <ServiceConf Name="Zeze.Dbh2.Commit">
        <Acceptor Ip="127.0.0.1" Port="7788"/>
    </ServiceConf>
</zeze>
```

### Manager 配置

```xml
<?xml version="1.0" encoding="utf-8"?>
<zeze
    GlobalCacheManagerHostNameOrAddress=""
    GlobalCacheManagerPort="5002"
    CheckpointPeriod="60000" ServerId="0"
    CheckpointMode="Table" CheckpointFlushMode="SingleThread"
    CheckpointModeTableFlushConcurrent="4"
    ServiceManager="disable">
    <DatabaseConf Name="" DatabaseType="Memory" DatabaseUrl=""/>
    <ServiceConf Name="Zeze.Dbh2.Master">
        <Acceptor Ip="127.0.0.1" Port="10999"/>
    </ServiceConf>
    <ServiceConf Name="Zeze.Dbh2.Master.Agent">
        <Connector HostNameOrAddress="127.0.0.1" Port="10999"/>
    </ServiceConf>
    <ServiceConf Name="Zeze.Raft.ProxyServer">
        <Acceptor Ip="127.0.0.1" Port="7780"/>
    </ServiceConf>
    <ServiceConf Name="Zeze.Dbh2.Commit">
        <Acceptor Ip="127.0.0.1" Port="7788"/>
    </ServiceConf>
</zeze>
```

## 启动脚本

```bash
# 启动 Master
nohup java -Dlogname=master -Xmx4g -cp .:lib/* Zeze.Dbh2.Master.Main zeze.xml&

sleep 2

# 启动 Manager（需要 3 个组成 Raft 集群）
nohup java -Dlogname=manager0 -Xmx4g -cp .:lib/* Zeze.Dbh2.Dbh2Manager manager0 zeze0.xml &
nohup java -Dlogname=manager1 -Xmx4g -cp .:lib/* Zeze.Dbh2.Dbh2Manager manager1 zeze1.xml &
nohup java -Dlogname=manager2 -Xmx4g -cp .:lib/* Zeze.Dbh2.Dbh2Manager manager2 zeze2.xml &
```

Manager 启动参数：`Dbh2Manager <home> <configXml> [-selector <n>]`

- **home**: Manager 数据存储根目录
- **configXml**: 配置文件路径
- **-selector**: Netty Selector 线程数（默认 1）

## Commit 服务

Commit 服务是可选组件，负责处理分布式事务的提交确认。`Commit` 类内部使用 `CommitRocks`（基于 RocksDB）持久化事务状态，通过 `CommitService` 提供网络服务。

- `ProcessCommitRequest`: 提交事务
- `ProcessQueryRequest`: 查询事务状态（`Critical` 调度模式，保证查询时序）

### 悬挂事务（eCommitting）的恢复语义

Prepare 之后、协调者保存 commitPoint 之前，桶侧超时回查发现事务不存在或仍在准备中，会自动 undo。一旦进入 `eCommitting`（协调者已保存 commitPoint、已决定提交），桶侧不再有任何自动终局：误 undo 会造成跨桶部分提交（这正是 2PC 存在的理由）。此状态下事务的最终收敛**依赖协调者进程与其 `CommitRocks` 库存活**——redoDaemon 会持续把已决定的事务 redo 到各桶。灾难场景（`CommitRocks` 损坏、redo 永久失败）的处置是**重建协调者**（重建后 redo 自然清空残留）；悬挂期间桶侧对同一 tid 告警一次（年龄超过 `10×BucketMaxTime` 时 error 日志，带 tid/query 地址/年龄），受影响 key 只读且该桶无法分裂，但数据不会损坏。
