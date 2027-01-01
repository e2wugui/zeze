# Gradle 测试工作目录

从 ZezeJava 目录运行 Gradle。测试及 JMH 使用同级的 .zeze-test-runtime/，每次复制 ZezeJavaTest 的根目录 XML 和 web/。运行日志在 .zeze-test-runtime/log/，子进程失败现场仍在 ZezeJavaTest/build/forked-tests/，基准报告仍在 ZezeJavaTest/bench-results/。IDE 直跑需自行设置工作目录。

*.zeze.pal 和 autokeys 保存跨次运行的发号状态，不能随构建清空。首次切换已有环境时先停止相关进程，将原工作目录的水位和发号库一起迁入空的运行目录，避免覆盖已有状态。同一检出内的测试任务共享工作目录和端口，请勿同时启动多个 Gradle 测试进程。

# Dynamic 类型初始化

普通 JUnit 会话由 `TestEnvLauncherListener` 在并行执行前初始化 `harness.TestSchemas`，Fast 关闭服务环境时仍会初始化。新增测试候选统一在这里组合。`@ForkedJvm` 每个方法使用独立进程，需要开放 Dynamic 持久化或扩展的子进程自行显式 build。普通独立 main 也要在入口组合声明。JMH 中启动应用的基准在 Trial 准备阶段调用 `harness.TestSchemas.initialize()`。

# 自包含测试

在 `ZezeJava` 目录下选择一个任务。三个任务使用相同的 Fast 环境、并行度和断言设置。

| 命令 | 范围 |
| --- | --- |
| `.\gradlew.bat :ZezeJavaTest:test` | 日常反馈，`fast & !regression & !extra` |
| `.\gradlew.bat :ZezeJavaTest:regressionTest` | Fast 回归，`fast & regression & !extra` |
| `.\gradlew.bat :ZezeJavaTest:allFastTest` | 完整 Fast，`fast & !extra`，在一个测试 JVM 内执行两个子集 |

保留 `@Fast`，对需要真实故障恢复、跨进程退出或重启、长时间自然超时、容量及并发压力的场景加 `@Regression`。
混合测试类优先标记方法，让普通契约断言继续在 `test` 中执行。涉及这些场景的改动应直接运行 `allFastTest`。
例如，JsonWriter 的全部指数边界、哈希容器的扩容与清空复用、Raft 正常增量恢复及跨节点快照去重留在日常测试。
浮点位模式的大规模扫描、哈希容器的十万步随机对照、损坏库恢复和旧快照迁移放入回归测试。
仅为隔离全局状态而使用子 JVM 的测试仍可留在日常测试。分层时保留原始压力规模和断言，并核对两层清单互斥、合并后与完整 Fast 一致。

报告分别保存在 `ZezeJavaTest/build/reports/tests/<任务名>/`。单独运行两个子集会启动两次测试 JVM。
`check` 和 `build` 通过 `allFastTest` 保留完整 Fast 覆盖。

# 集成测试与基准

`integrationTest` 串行执行 `(!fast | extra) & !bench & !jdbc`。带有 `@Fast` 和 `@Extra` 的用例仍属于集成测试。
混合测试计划中只要有非 Fast 用例，测试 JVM 就按需启动进程内 SM/GlobalCoordinator 和所选数据库的配套服务。单独选中带 Fast 标签的 Extra 用例时，它沿用自包含环境。

跨用例共享的应用可调用 `demo.App.startInstance()`，该入口会登记 `TestEnvLauncherListener.closeWithSession(this::stop)`。多实例测试使用 `try (var app = App.create(config))` 管理实例并在块内调用 `app.start()`。独立实例使用系统分配的 HTTP 端口，启动后通过 `app.getHttpServer().getPort()` 读取。无参共享入口默认使用 10000 端口，测试 JVM 可设置 `-Dzeze.http.port=0` 让系统分配空闲端口。会话结束时按注册逆序释放资源，确保应用完成最后一次检查点后再关闭数据库服务、GlobalCoordinator 和 SM。

两个模块各有独立入口，依次执行本模块的 `allFastTest`、`integrationTest` 和 `bench`。以下命令从仓库根目录运行。

| 测试范围 | Windows 单轮 | Bash 浸泡示例 | 浸泡日志目录 |
| --- | --- | --- | --- |
| `:ZezeJavaTest` | `.\ZezeJava\test.bat` | `bash ZezeJava/test_soak.sh 1 10` | `soak-<日期>-<时分>/` |
| `:Dbh2` | `.\projects\Dbh2\test.bat` | `bash projects/Dbh2/test_soak.sh 1 10` | `projects/Dbh2/soak-<日期>-<时分>/` |

浸泡脚本的两个参数是起始轮和结束轮，默认从第 1 轮跑到第 10 轮。每轮仅清理和汇总对应模块的测试 XML。设置 `SOAK_EXTRA_ARGS=-PzezeTestDatabase=Dbh2` 只会切换通用测试的数据库，Dbh2 专项测试仍需单独运行。

Dbh2 专项测试和事务基准在 `projects/Dbh2/src/test`。Gradle 将组网 XML 复制到 `projects/Dbh2/.zeze-test-runtime/`，测试自建 Master、Manager 和提交服务。测试报告位于 `projects/Dbh2/build/reports/tests/<任务名>/`。直接运行以下任务可覆盖 Dbh2 全部专项用例，包括位于 Raft 和 Transaction 包的测试。

```powershell
.\gradlew.bat :Dbh2:allFastTest
.\gradlew.bat :Dbh2:integrationTest
.\gradlew.bat :Dbh2:bench
```

Dbh2 同样提供 `:Dbh2:test` 和 `:Dbh2:regressionTest` 两个 Fast 子集。测量 Dbh2 生成 Bean 的 `nested` 和 `twoChildren` 复制开销时，运行 `.\gradlew.bat :Dbh2:jmh -PjmhFilter=Dbh2GeneratedBeanCopyBench`。

RocketMQ 专项使用 `.\gradlew.bat :ZezeJavaTest:integrationTest --tests "*.RocketMQ.*"`。

`bench` 运行 `@Bench` 场景吞吐基准，`benchCore`、`benchCorePlatform` 和 `benchGame` 提供专项入口，`jmh` 运行 JMH 微基准。

## Schema 索引基准

`SchemaIndexBench` 每次操作处理整批 V4 表记录。它分别比较 TreeMap、Map.copyOf、只读 HashMap 和预排序 LinkedHashMap 的解码建索引、查询、内容相等及有序写出成本。查询使用打乱顺序的等值键，相等判断比较两次独立解码的结果。记录只包含表名、键值类型和版本，结果不能直接推算应用启动耗时。

在 JDK 21 下从 `ZezeJava` 运行。第二条命令延长预热并固定堆大小，复测两个规模的解码分配和耗时。

```powershell
.\gradlew.bat :ZezeJavaTest:jmh -PjmhFilter=SchemaIndexBench -PjmhFork=2 -PjmhWi=3 -PjmhI=4 -PjmhW=300ms -PjmhR=300ms '-PjmhExtraArgs=-prof gc' -PbenchTag=schema-index
.\gradlew.bat :ZezeJavaTest:jmh '-PjmhFilter=SchemaIndexBench.decode' -PjmhFork=2 -PjmhWi=5 -PjmhI=6 -PjmhW=500ms -PjmhR=500ms '-PjmhExtraArgs=-prof gc -p count=16,1024' -PbenchTag=schema-decode '-PjmhJvmArgsAppend=-Xms512m -Xmx512m'
```

结果写入 `ZezeJavaTest/bench-results/jmh-schema-index.json` 和 `jmh-schema-decode.json`。对比相同 count 下的 us/op 与 gc.alloc.rate.norm，后一项以每批分配字节数计。

# 测试数据库选择

默认使用测试 XML 中的 Memory 配置。`:ZezeJavaTest` 编译时不依赖 Dbh2，只有指定 `-PzezeTestDatabase=Dbh2` 时，Gradle 才会把 `:Dbh2` 和它的测试扩展加入测试运行时。连接已有 Dbh2 集群时，在 `ZezeJava` 目录运行以下命令。

```powershell
.\gradlew.bat :ZezeJavaTest:integrationTest --tests "*TestDatabaseSelection" -PzezeTestDatabase=Dbh2
```

可选数据库在与 `zezeTestDatabase` 同名的 Gradle 子项目中提供 `test-database.gradle`。选用 Dbh2 时，`:ZezeJavaTest` 应用 [Dbh2 的依赖脚本](../../projects/Dbh2/test-database.gradle)，测试 JVM 再通过 `ServiceLoader` 加载 `TestSupport` 中 [TestDatabaseProvider](../TestSupport/src/main/java/harness/TestDatabaseProvider.java) 的实现。

Dbh2 扩展从类路径读取 [dbh2.xml](../../projects/Dbh2/src/testFixtures/resources/Zeze/Dbh2/dbh2.xml)。要调整 Master 地址或 `Dbh2Config`，请修改这份资源。工作目录中的同名文件不会生效，Dbh2 也不接受 `-PzezeTestDatabaseUrl`。

随附的客户端配置使用 `LocalCommit="false"` 和 `CommitServerAddress="127.0.0.1:7788"`。测试环境启用时，扩展使用独立配置启动本机 CommitServer，已有服务则直接复用。会话结束只关闭本次启动的服务。改为其他地址时，请自行提供对应的 CommitServer。改用 `LocalCommit="true"` 时，每个测试应用使用独立的动态监听端口。

直接启动测试 JVM 时，可先运行 `gradlew.bat :ZezeJavaTest:writeTestClasspath -PzezeTestDatabase=Dbh2` 生成 `ZezeJavaTest/build/test-runtime-classpath.args`，再通过 `java @ZezeJavaTest/build/test-runtime-classpath.args -Dzeze.test.database=Dbh2 ...` 启动（或直接运行 `gradlew.bat :ZezeJavaTest:runTestMain -PmainClass=... -PzezeTestDatabase=Dbh2 -PjvmArgs="-Dzeze.test.database=Dbh2"`）。运行时类路径需包含 Dbh2 主 JAR 和 `-test-fixtures.jar`。

MongoDB 普通表的单键 `find` 默认使用主节点 `MAJORITY` 读。若需在主节点切换或网络分区时避免旧主返回较旧的已提交版本，可按库设置 `MongoFindReadConcern="LINEARIZABLE"`，代价是每次点查都需要额外确认。此选项不影响 global 控制记录的线性一致读、遍历与计数的多数派读以及事务的快照读。

```xml
<DatabaseConf Name="" DatabaseType="MongoDB" DatabaseUrl="mongodb://127.0.0.1:27017/?replicaSet=rs0"
              MongoFindReadConcern="LINEARIZABLE"/>
```

需要让共享测试应用改用 JDBC 数据库时，可运行以下命令。

```powershell
.\gradlew.bat :ZezeJavaTest:integrationTest --tests "*TestOnline" -PzezeTestDatabase=MySql '-PzezeTestDatabaseUrl=jdbc:mysql://localhost:3306/devtest?user=dev&password=...'
.\gradlew.bat :ZezeJavaTest:integrationTest --tests "*TestOnline" -PzezeTestDatabase=PostgreSQL '-PzezeTestDatabaseUrl=jdbc:postgresql://localhost:5432/devtest?user=dev&password=...'
```

`build.gradle` 将两个参数传入测试 JVM 的 `zeze.test.database` 和 `zeze.test.database.url`。IDEA 或直接运行测试程序时，也可以用同名 `-D` 参数。

后端选择由测试工程的 `harness.TestDatabaseConfig.apply(config)` 完成，必须在创建 `Application` 之前调用。`demo.App.create`、`demo.SimpleApp` 和 `ZezexTestEnv` 已接入，使用这些入口的集成测试和基准测试沿用同一开关。`ZezexTestEnv` 向 `Game.App.create(Config, ...)`、`Zezex.App.create(Config, ...)` 传入准备好的配置；这些工厂方法接受普通配置，不读取测试属性。

助手仅切换空 URL 的 Memory 配置，保留数据库名、分布式事务和 `DisableOperates` 等原配置，同时设置 JDBC 驱动和测试连接池参数。独立 Memory 桶及其他后端保持原配置。选择了 JDBC 后端但未提供 URL 时立即报错。

Memory 语义测试直接创建 `Config`，不调用该助手；使用共享测试应用但需要独立 Memory 存储时，应在启动前设置独立的 Memory URL。同一部署的多个应用须使用一致的后端和 URL。

生产 `Config.createDatabase` 始终按传入配置创建数据库，不读取测试系统属性。`setDatabaseType` 仅设置类型，不记录调用历史。

## Schema 与具名 dynamic 升级测试

在仓库根目录运行 `Gen\PublishGen.bat` 和 `gen_use_publish.bat` 后，使用 JDK 21 执行以下命令。

```powershell
python -B -m unittest discover -s Gen/tests
Push-Location ZezeJava
.\gradlew.bat :ZezeJavaTest:allFastTest
.\gradlew.bat :ZezeJava:copyJar
Pop-Location
python -B Gen/tests/schema_upgrade.py
```

升级脚本在临时目录生成多个 demo 版本，分别编译各版本的 Game 模块声明和候选类型。框架、组件表和应用分开编译。各版本在独立 JVM 中链接一次并依次启动，使用相同的 serverId，通过文件传递真实 V4 快照并恢复到 Memory 数据库。验证 Timer 表和独立跨模块表的升级结果，包括增加候选、保留候选、移除唯一候选、只删除一个候选以及修改候选内部的嵌套字段。拒绝升级时对比 V4 快照原始字节。可设置 `ZEZE_TEST_CLASSPATH` 指向已构建的框架和依赖，路径中不能包含 demo 业务类。

## JDBC 适配器集成测试

`TestDatabaseMySql`、`TestDatabasePostgreSQL`、`TestDatabaseSqlServer` 使用同一组真实数据库契约，
在独立的 `jdbcTest` 任务中显式运行，不进入默认 `integrationTest`，也不启动 SM/GlobalCoordinator：

```powershell
.\gradlew.bat :ZezeJavaTest:jdbcTest -PzezeTestDatabase=MySql '-PzezeTestDatabaseUrl=jdbc:mysql://localhost:3306/devtest?user=...&password=...&connectTimeout=5000&socketTimeout=10000'
.\gradlew.bat :ZezeJavaTest:jdbcTest -PzezeTestDatabase=PostgreSQL '-PzezeTestDatabaseUrl=jdbc:postgresql://localhost:5432/devtest?user=...&password=...&connectTimeout=5&socketTimeout=10'
.\gradlew.bat :ZezeJavaTest:jdbcTest -PzezeTestDatabase=SqlServer '-PzezeTestDatabaseUrl=jdbc:sqlserver://localhost:1433;databaseName=devtest;user=...;password=...;encrypt=true;loginTimeout=5;socketTimeout=10000'
```

共享测试应用的数据库选择也支持 `SqlServer`。三个驱动由测试运行时依赖提供；SQL Server 本地自签名证书
环境可在测试连接串中显式设置 `trustServerCertificate=true`。连接串通过命令行或 IDE 的同名系统属性传入，
不再根据开发者主机名选择地址，也没有内置账号密码。

未配置后端或未选中该后端时，用例显示为跳过；选择了后端但缺少 URL、URL 类型不匹配、驱动缺失、
连接失败时均报失败，不能通过静默 return 假装通过。只提供 URL 而不指定后端同样报配置错误。

每个用例创建独立的 `zeze_jdbc_<随机值>` 表，验证提交后查询及遍历内容、覆盖已有值、回滚新增/更新/删除、
提交删除和超长键拒绝。结束时删除本用例的表并关闭连接池；运行账号需要测试库中的建表、读写及删表权限。
测试不创建 Application，禁用共享的 `_Zeze*` 元数据初始化，只验证 KV 适配器契约。
SQL Server 的存储过程调用占位符检查保留为 `@Fast` 测试，由默认 `test` 任务执行。

## RocketMQ 联调

`Zeze.Misc.TestRocketMQ` 默认 `@Disabled`，需要 RocketMQ broker 和持久数据库。手动启用该类后，可通过上面的数据库参数准备共享 demo 应用，再运行：

```powershell
.\gradlew.bat :ZezeJavaTest:integrationTest --tests "*TestRocketMQ" -PzezeTestDatabase=PostgreSQL '-PzezeTestDatabaseUrl=jdbc:postgresql://localhost:5432/devtest?user=dev&password=...'
```

也可在测试 XML 中直接配置持久后端。生产 `Producer.start()` 始终拒绝把事务回查表 `tSent` 放在 Memory 库；真实启动的测试须遵守同一约束。

不连接 broker 的 RocketMQ 回归通过 `integrationTest --tests "*.RocketMQ.*"` 执行：仅构造包装器的测试继续使用隔离 Memory 桶；启动校验的正向用例由测试工程提供临时 RocksDB，并用 SDK 客户端替身验证校验通过后到达客户端启动边界。

## Takeover 致命退出

```powershell
.\gradlew.bat :ZezeJavaTest:allFastTest --tests "*TestTakeover*" --tests "*TestTimerTakeoverVersion"
.\gradlew.bat :ZezeJavaTest:integrationTest --tests "*TestTakeoverTimerDemoApp"
```

`TestTakeoverFence` 将 Queue、Timer 写路径 fencing、注册 scope 丢失租约和续租丢失租约分别放到独立子 JVM，调用生产代码固定的 `System.exit(-1)`。父测试同时校验准备完成标记、目标分支的致命日志、退出码和停机完成标记，子进程超时会被终止并回收，启动失败不能算作致命退出通过。

每个子进程独占临时工作目录、本地缓存和 Memory 桶，不需要外部数据库。测试专用的停机回调在应用关库前调用真实 `Takeover.release()` 并核对租约 epoch 和到期时间均未改变；Queue、Timer 场景还保留同 epoch 的租约，确保确实验证 `fenceFatal` 保护。此回调只观察停机，不替换退出动作。

正常 release/start 的重新登记和宽限期刷新由 `TestTakeoverLifecycle` 单独验证。墓碑复活和零 epoch 自愈也在子 JVM 中验证正常完成，以免回归导致整个 JUnit worker 退出。生产代码没有测试退出开关。

## Raft 致命退出与 SM/GlobalCoordinator 测试

```powershell
.\gradlew.bat :ZezeJavaTest:allFastTest --tests "*TestEndReceiveInstallSnapshot*" --tests "*TestLeaderApplyFatalKill" --tests "*TestInstallSnapshotDelayedOwner"
.\gradlew.bat :ZezeJavaTest:allFastTest --tests "*TestServiceManagerWithRaft*" --tests "*TestGlobalCoordinatorRaft*" --tests "*TestRaftUniqueNamesLimit" --tests "*TestSmRaftCleanupNotifyAfterCommit" --tests "*TestServiceManagerRaftSessionOwnership" --tests "*TestServiceManagerUnsubscribeOrdering"
.\gradlew.bat :ZezeJavaTest:integrationTest --tests "*TestRecoveredAppliedPrefixProtection"
```

原先替换 Raft 致命动作的测试现使用测试工程的 `@ForkedJvm`。父 JUnit 只负责启动、检查结果和回收子进程；每个测试方法及其原有 `BeforeAll/BeforeEach/AfterEach/AfterAll` 在独立子 JVM 中运行。工作目录、测试 XML 副本、数据库和临时文件位于 `build/forked-tests/` 下，成功后清理，失败时保留日志和数据。正常场景要求目标方法和完整生命周期通过且退出码为 0，任何意外 halt 都会使父测试失败。

`@ForkedJvm.ExpectHalt` 用于快照装载失败、leader apply 分歧和已提交日志冲突三个场景。测试在真实 `addAtFatalKill()` 回调中检查关键状态，父测试要求目标致命日志、回调断言完成标记和 `halt(-1)` 对应的退出码，同时检查致命调用没有继续返回、JVM shutdown hook 没有执行。已提交前缀冲突场景在 halt 后再启动验证子 JVM，重开同一临时持久库，核对业务数据、应用水位与日志前缀仍然完整。

SM/GlobalCoordinator 用例直接构造真实服务，不再通过反射替换退出动作。生产 `Raft.fatalKill()` 始终执行原有 fatal 回调、日志库关闭、日志系统关闭及 `Runtime.halt(-1)`；`addAtFatalKill()` 保留正常生产用途。子进程身份只由测试启动器内部状态识别，生产代码没有测试开关。
