# ZezeJava 迁移指南

本指南面向使用 zeze-java 的应用工程，覆盖 v1.6.3 至 v2.0.6 和部分后续变更。逐版本变更明细见 [CHANGELOG.md](CHANGELOG.md)。

按约定，Raft 领域的兼容性变化不在本指南范围。

## 1. 总览：断点在哪

v2.0.0 是主断点（JDK、依赖、API 家族、线格式），v2.0.x 各版本另有增量断点：

| 断点 | 引入版本 | 类型 | 章节 |
|---|---|---|---|
| 最低 JDK 21（Maven 口径） | 2.0.0 | 环境 | §2 |
| Netty 4.1 → 4.2（含 io_uring） | 2.0.4 | 依赖 | §2 |
| Redirect RPC 线格式不兼容 | 2.0.0 | 线格式 | §7 |
| Task/OneByOne/Timer/Online 旧 API 废弃 | 2.0.0 | API（编译告警） | §3.1 |
| 已删除 API / 模块一批 | 2.0.0–2.0.6 | API（编译失败） | §3.2 |
| KV key 上限收紧 2712→900 | 2.0.0/2.0.3 | 数据 | §7 |
| 内建 Bag（tbag）表键改造 | 2.0.1 | 数据迁移 | §7 |
| CheckpointPeriod 必须 >0 | 2.0.2 | 配置 | §4 |
| DbWeb / RunClass / ReloadClass 强制 token | 2.0.2/2.0.3 | 运维 | §5 |
| HasManagedException 改 Abort 语义 | 2.0.4 | 行为 | §6 |
| SM Identify wire 不兼容（SM 与 GS 须同版本） | 2.0.4 | 线格式 | §7 |
| Onz 协调决策默认 sync WAL | 2.0.6 | 行为 | §6 |
| 移除模块热更新子系统（Zeze.Hot / HotDistribute） | 2.1.0-SNAPSHOT | API / 配置（编译失败） | §3.2、§4 |
| 移除跨集群 Onz、Saga 编排和相关协议 | 2.1.3-SNAPSHOT | API、配置、线格式和旧事务处置 | [§10](#onz-removal) |

升级时请按目标版本核对下列事项。

## 2. 环境与依赖

**JDK**：构建与运行最低 21。Maven 消费口径从 11 升到 21（`2f88f5871`）；Gradle 工具链 v1.6.3 起本就要求 21，Gradle 消费者无额外动作。

**Netty 4.1 → 4.2.18**（2.0.4，`888937927`、`645204e85`）：

- 4.2 与 4.1 二进制不兼容（EventLoop 创建模型变更）。工程自带 netty 依赖必须同步升 4.2.x，混搭在 Linux 上会 `AbstractMethodError`。
- 自建 EventLoopGroup 的代码：`EpollEventLoopGroup` / `NioEventLoopGroup`（4.2 已废弃）改 `MultiThreadIoEventLoopGroup(nThreads, factory)`。
- Linux 传输自动按 io_uring > epoll > nio 三级回落（内核 5.1+，推荐 5.10+；Docker seccomp 阻断时自动回落 epoll），无需配置。

**其他依赖**：

| 依赖 | 变化 | 版本 | 说明 |
|---|---|---|---|
| netty-codec-http2 | 新增 compileOnly | 2.0.2 | 启用 h2/h2c 的下游需自行声明 |
| rocketmq-client | 4.9.8 → 5.5.1 | 2.0.3 | 4.x/5.x 混用会 `NoSuchMethodError` |
| rocksdbjni | compileOnly/provided，不传递 | —（一直如此） | 直接使用 `org.rocksdb` 类型的下游需自行声明（10.10.1.1） |
| jspecify | 成为传递依赖 | 2.0.4 | 生成代码携带 `@NullMarked`/`@Nullable`，开启空值检查的工程会出现新告警 |
| fastjson2 | 2.0.62 → 2.0.65 | 2.0.0 | — |
| log4j/postgresql/mongodb-driver/zstd-jni/thymeleaf 等 | 升级 | 2.0.4 | 见 CHANGELOG |

## 3. 代码迁移

### 3.1 API 家族换代（2.0.0，旧 API 已 @Deprecated 未删除）

旧重载仍可编译，建议随升级一次迁移完。四大家族的推荐写法：

**Task → TaskSpec**

```java
// v1.6.3
Task.call(this::doSomething, null);          // Action0 版；FuncLong 版返回 long

// v2.0.x
TaskSpec.ofAction(this::doSomething).call(); // ofFunc/ofProcedure/ofFunc0 同构
TaskSpec.ofAction(this::doSomething).run();  // 终结方法按需选择：call/run/runNow/schedule*
```

工厂：`ofAction / ofFunc / ofProcedure / ofFunc0`，可选参数链式 setter（name、mode(Critical)、timeout 等），终结方法 `call/run/runUnsafe/schedule*/...`。周期调度拆名为 `schedulePeriod(Now)` / `scheduleAtPeriod(Now)`，`period<=0` 显式抛错，周期版返回 `TimerFuture`。

**OneByOne 串行执行 → TaskSpec 终结方法**

```java
// v1.6.3
Application.getInstance().getTaskOneByOneByKey(key).execute(() -> doSomething(), null);

// v2.0.x —— 串行执行收敛为 TaskSpec 的终结方法（Object/int/long key 零装箱）
TaskSpec.ofAction(this::doSomething).executeOneByOne(key);                  // 全局队列
TaskSpec.ofAction(this::doSomething).executeOneByOne(key, Task.getOneByOne()); // 指定队列
```

`Application.getTaskOneByOneByKey` 已废弃，改 `Task.getOneByOne()`。

**Timer → TimerSpec / 门面**

```java
// v1.6.3
timer.schedule(delay, period, MyHandle.class, customData);

// v2.0.x
timer.schedule(TimerSpec.ofDelay(delay).period(period), MyHandle.class, customData);
// 角色在线定时器用门面（timer 为 application.getTimer()）：
timer.roles(roleId).online().schedule(TimerSpec.ofDelay(1000), MyHandle.class, custom);
```

行为收紧：`times(0)` 抛 `IllegalArgumentException`（原为触发一次即停）；`period<=0` 拒绝；`cancel` 返回是否真实取消；`loadTimer` 删除 serverId 参数。

**Online 发送 → OnlineSpec**

```java
// v1.6.3（Game.Online）
Game.Online.defaultInstance.send(roleId, new BSomeProtocol());

// v2.0.x —— online 实例从所属 App/Provider 获取（取代 defaultInstance）
OnlineSpec.ofRole(online, roleId).send(p);          // 自适应事务：事务内等 commit、事务外立即
OnlineSpec.ofRole(online, roleId).sendNow(p);       // 立即语义
OnlineSpec.ofRoles(online, List.of(id1, id2)).send(p); // 批量
```

注意：`sendRpcForWait` 在运行中的事务内改抛 `IllegalStateException`；`trying/trySend` 更名 `quietWhenAbsent`；`sendError` 改名 `onSendError`。

### 3.2 已删除 / 改名 API 一览（编译期发现）

| 删除项 | 版本 | 替代 |
|---|---|---|
| `Game.Online.defaultInstance` / `Arch.Online.instance` | 2.0.0 | `Application.getAppInstance(projectName)` 后从所属 App/Provider 取 Online 实例 |
| `AsyncSocket` 的 Closeable（try-with-resources） | 2.0.0 | 显式 `close(ex, gracefully)` / `closeGracefully()` |
| `Task.scheduleAtDelay` | 2.0.0 | `delayUntilNextDaily` |
| 内建模块 AccountOnline（11041）、DAG | 2.0.0 | 移除 solution 引用 |
| OfflineNotify/OfflineRegister/AnnounceServers/NormalClose | 2.0.0 | Takeover 租约（tTakeoverLease，自动） |
| `Protocol.encodeShared` / `TcpSocket.SendShared` | 2.0.1 | 常规 Send |
| `Application` stop→start 复用 | 2.0.1 | 五态状态机，重启须新建实例 |
| `AutoKey.invalidateRange` | 2.0.1 | `raiseWatermark`（越界 fail-fast） |
| ReliableUdp 组件 | 2.0.2 | TCP 或自建 |
| `Service.Start()/Stop()`（大写）、`Acceptor.Start/Stop` | 2.0.2 | 小写 `start()/stop()` |
| `Rpc.SendReturnVoid` | 2.0.2 | — |
| `IGlobalAgent` 的 Closeable / `AcquireResult` 类形态 | 2.0.2 | `stop()` / record 访问器 |
| `clearInUseAndIAmSureAppStopped` 单 API 双语义 | 2.0.2 | `clearInUse(map)` / `clearInUseAndIAmSureAppStopped(zeze)` |
| binlogger | 2.0.2 | — |
| Meta1/Meta2 以基类构造容器 | 2.0.2 | sealed 家族子类型；用新 Gen.exe 重新生成 |
| Zoker / LogService / Log4jQuery（主库内） | 2.0.3 | `projects/ZokerManager` 独立工程 |
| `ZezeCounter.addTaskRunTime` | 2.0.3 | `getRunTimeObserver(key)` |
| `RankTotal.setTableValue(BRankList)` | 2.0.3 | 传 `BRankListReadOnly` |
| util 原子写 `replace` | 2.0.3 | `writeAtomically(Path, byte[])` |
| `PList2ReadOnly.copyTo`/`toArray` 签名 | 2.0.3 | 返回 `VReadOnly[]` |
| Rpc 回调 `FailCallback` | 2.0.3 | `FailSend`；新增 `sendCallbackBrokenTimeout/Always` |
| Zeze.MQ 模块（11039/11040） | 2.0.4 | RocketMQ 组件（11023）或移除引用 |
| `Config.serverVersion` | 2.0.4 | `appVersion` 高 16 位（`getAppMainVersion()`） |
| `Transaction.getTransactionId()` / tid / TransactionIdAutoKey | 2.0.5 | 自有 id 体系（如全局 AutoKey 表） |
| `IByteBuffer.SkipUnknownField` 签名 | 2.0.5 | 增加显式深度参数 |
| Cube 六件 | 2.0.5 | — |
| `ThreadDiagnosable` | 2.0.6 | `TimeoutDiagnosable`（+`getDispatchMode()`） |
| Task 部分 `tryInitThreadPool` 重载 | 2.0.6 | 保留签名 |
| `Zeze.Hot.*`、`Zeze.Builtin.HotDistribute`（11033） | 2.1.0-SNAPSHOT | 彻底移除；紧急类修复改用 `ClassReloader` / `ReloadClassServer` |
| `Bean`/`BeanKey`/`*ReadOnly.variables()` 返回 `BVariable.Data` | 2.1.0-SNAPSHOT | 改返回 `ArrayList<Zeze.Transaction.VariableMeta>`；用新 Gen.exe 重生成 |
| `EventDispatcher(Application, String)` / `addHot` | 2.1.0-SNAPSHOT | 改为 `EventDispatcher(String)` / `add(mode, handle)` |
| `TimerRole`/`TimerAccount` `scheduleOnline*Hot`、`onlineHot()` | 2.1.0-SNAPSHOT | 改用 `scheduleOnline` / `scheduleOnlineNamed` / `online()` |
| `Application.getHotManager`/`getHotHandle`/`replaceTable`/`verifyCallerCold`、`Database.replaceTable`、`Table.open(Table, Application)`/`disable`/`__direct_put_cache__`、`BeanFactory.setApplication`/`resetHot`/`reloadClassesFromJar`/`registerWatch`/`unregisterWatch`、`GenModule.RedirectClassSink`、`Task.hotGuard`、`ProviderService.addHotModule` | 2.1.0-SNAPSHOT | 移除调用；常规表注册走 `addTable`/`removeTable` |

### 3.3 Java 增量更新接收端（2.1.4-SNAPSHOT）

使用配套的 Gen 重新生成相关表、Bean 和 BeanKey，并一起升级 Java 运行库。
增量记录格式不变。`Zeze.History.Helper` 已移除。事务包的 `DynamicField.declare` 已删除
末尾的可变参数。`LogRegistration.register(meta)` 的各类型重载合并为 `register(LogMeta)`。
即使源码调用形式没变，也要重新编译调用方，否则会出现 `NoSuchMethodError`。

| 旧调用 | 新调用 |
|---|---|
| `Helper.registerLogs()` | 删除此调用，固定日志随注册表初始化 |
| `Helper.registerAllTableLogs(app)` | `LogRegistry.registerTables(app)` |
| `Helper.registerTableLogs(tables)` | `LogRegistry.registerTables(tables)` |
| `Helper.registerTableLogs(table)` | `LogRegistry.registerTable(table)` |
| `Helper.registerRuntimeBeanLogs(List.of(Order.class))` | `LogRegistry.register(Order::registerLogs)` |
| `Helper.registerRuntimeBeanLogs(classes)` | `LogRegistry.register(r -> classes.forEach(r::includeBean))` |
| `Helper.registerLogBeanKey(Key.class)` | `LogRegistry.register(r -> r.register(BeanKeyMeta.get(Key.class)))` |
| `Helper.registerLogMap2Meta(meta)` 等手写声明 | `LogRegistry.register(r -> r.register(meta))` |
| `LogRegistry.register(typeId, typeName, decoder)` | 独立注册用 `LogRegistry.register(r -> r.register(typeId, typeName, decoder))`。在 `registerLogs(r)` 中直接用 `r.register(typeId, typeName, decoder)` |
| `LogRegistry.registerDynamicFields(Order.class, declaredField, dependency)` | 注册日志用 `LogRegistry.register(Order::registerLogs)`。原有的字段 ID 和依赖枚举回调已移除 |
| `DynamicField.declare(Host.class, TYPEID, 1, get, create, Order.class)` | 改用 `DynamicField.declare(Host.class, TYPEID, 1, get, create)`，在 `Host.registerLogs(r)` 中调用 `r.register(field)` 和 `Order.registerLogs(r)` |

注册运行时 Bean 仍需应用提供动态类型映射。动态集合和动态 GTable 的两层 Meta 只能随所属字段注册。
继承生成类注册方法的子类如果用作 `CollOne` 的声明类型，使用
`LogRegistry.register(r -> r.includeBean(SubOrder.class))` 同时注册子类工厂和父类依赖。
子类新增日志依赖时，需在自己的 `registerLogs` 中显式调用父类的 `registerLogs` 并注册新增依赖。
`includeBean` 会检查注册方法的返回类型和 `enter` 调用。方法须为 `public static void`，
并用声明该方法的类调用 `enter`。新入口不声明受检异常。

已移除 `LogRegistry.register` 的三参数重载。注册时会检查批次内及与全局注册表的冲突。
同号同名保留第一个解码器。同号异名或同一动态字段身份绑定不同描述符时，
注册会抛出 `IllegalStateException`，整个批次都不会发布。

Meta 现在直接提供日志解码器。手写泛型封装需与对应的日志类型使用一致的类型约束。
`BeanKeyMeta<V>` 要求 `V extends Encodable`，`LogOneMeta<V>` 和 `List2Meta<V>` 要求
`V extends Bean`，`SortedMap1Meta` 和 `SortedMap2Meta` 的键要求 `K extends Comparable<K>`。

生成的 Bean 直接注册自身 BeanKey 字段的日志工厂。表键、集合中的键和值以及复合键的内部字段
由各自的值解码器读取。手写代码如果依赖旧版扫描这些类型时顺带注册的工厂，
请显式注册实际写入的 `LogBeanKey` 对应的 `BeanKeyMeta`。

## 4. 配置迁移（zeze.xml）

升级前必查：

- **`CheckpointPeriod` 必须 >0**（2.0.2，`31356d535`）：`<=0` 启动即抛 `IllegalStateException`（此前单核 100% 忙转）。各环境 zeze.xml 逐份检查。
- **`FastRedoWhenConflict` 缺省统一 false**（2.0.2，`2f40e963a`）：此前"有 zeze.xml 但未写该属性"隐式为 true；依赖旧行为的部署需显式写 `FastRedoWhenConflict="true"`。
- **`ServerVersion` 属性删除**（2.0.4）：SM Identify 上报、Takeover 梯队判据改用 `appVersion` 高 16 位，确保正确填写应用主版本。
- **Dbh2：`Dbh2LocalCommit="false"` 时必须配 `CommitServerAddress`**（2.0.3），否则构造期 fail-fast。
- **`HotWorkingDir` / `HotDistributeDir` 属性删除**（2.1.0-SNAPSHOT）：`Config` 已移除相关字段与 getter/setter，zeze.xml 中可清理旧属性；solution.xml 中残留的 `hot` / `HotSrcDir` 属性将被 `Gen.exe` 静默忽略。

新增可选项（按需）：`Config.EnableGlobalFastFail`（2.0.0，默认 false）、`zeze.collections.backend=pcollections|kt|ktt|myktt`（2.0.4 起，默认 2.0.5 起为 myktt；启动时定型）、旧版 Onz 协调决策 sync WAL 开关（2.0.6 默认开，组件移除后不再适用）。

gen 脚本路径变化（2.0.5，`cda68600e`、`b7fffd1ff`）：根目录 `PublishGen.bat` → `Gen/PublishGen.bat`；`component.confcs.client.xml` → `confcs/`；`gen_use_*.bat` 不再生成 zoker。CI 中的旧路径引用需更新。

## 5. 安全默认值变化（运维必读）

- **RunClass / ReloadClass 端点强制 token 鉴权**（2.0.2，`1d2af7266`）：请求须携带 `X-Zeze-Token` 头或 `token` 查询参数，失配 403。无参构造自动生成随机 token 并打日志——使用这两个端点的运维工具必须改造取 token。
- **DbWeb 六个数据端点强制 token**（2.0.3，`96121919c`）：ListTable/WalkTable/GetValue/PutRecord/DeleteRecord/ClearTable 失配 403 并断连；同样无参构造自动生成随机 token。已有自动化脚本需携带。
- LoginQueue 令牌加密密钥/IV 改 SecureRandom（2.0.1）：升级后旧签发的排队令牌失效（一次性，重新排队即可）。

## 6. 行为与语义变化

升级后行为不同但无需改代码的点，按影响排序：

- **`HasManagedException` → Abort**（2.0.4，`277e6e501`）：向事务重复挂接已受管 bean 从"可捕获继续"改为整体中止事务（perform 返回 -8）。catch 该异常后继续提交的写法失效——改为避免重复挂接或接受整体回滚。
- **RocksDb 主库 commit 改 WAL sync 写**（2.0.0，`95d511254`）：兑现掉电承诺，写吞吐可能下降。
- **Online 登录**（2.0.5，`89ddb7d5c`）：两阶段登录以 LoginVersion 约束，被取代方收到新结果码 `ResultCodeLoginSuperseded`；已有事务上下文中调用登录入口抛错。
- **linkd 断链登出**（2.0.2，`86f45c299`）：推送失败不再立即登出，改 eLinkBroken 标记 + `OnlineLogoutDelay` 宽限钟，期间 `isOnline` 报 false。
- **提交失败也执行已注册回滚动作**（2.0.1，`29c13fc42`）：runWhileRollback/savepoint 注册的回调在提交失败路径同样执行。
- **2 系容器 `copy()` 浅拷贝改深拷贝**（2.0.3，`f386f1550`）；受管容器与 JDK 集合 `equals` 恒为 false（2.0.3，`6d0657b2b`）。
- **Task 线程池默认统一**（2.0.5，`4f74b3e11`）：`useUnlimitedVirtualThread` 默认 true（无界虚拟线程）；需要有限池显式传参。
- **Rpc 重发契约收紧**（2.0.1，`71026dfd6`）：同实例二次 Send 入口即抛。
- **Connector.Ready 等待超时 5s→30s**（2.0.3，`55f8b283a`）；TimeoutManager 时基改 nanoTime 单调钟且 schedule 有一年上界（2.0.6，`821fb7698`）。
- **dbh2 事务暂存所有权**（2.0.6，`681190f1e`）：key/value 传入暂存接口后不得再修改缓冲（框架直接引用，不再拷贝）。
- **`Rank.getRankTotal` 返回共享只读快照**（2.0.6，`c0ad66d98`）：需要可写副本自行拷贝。
- **`DatabaseMemory.clear()`** 清数据不删表实例（2.0.0，`1570ce649`）。
- **BoolList.clearAll / DbWeb.clearTable 失败抛异常**（2.0.2，`8c6844e24`），调用方按幂等重跑收敛处理。
- **PostgreSQL string key >256 前置拒绝**（2.0.2，`df550898b`）；**Character 键 JSON 输出改码点数值**（2.0.2，`725b71df0`）。

## 7. 数据与线格式兼容性

升级前必须逐项核对：

1. **Redirect RPC 线格式不兼容**（2.0.0，`7e75be5a3`）：`@Redirect` 方法参数/返回值支持 null 导致生成代码大改。**必须用新版 Gen.exe 重新生成全部代码，且调用双方同时升级**，新旧版本互发 Redirect 会解析失败。
2. **SM Identify 协议（BIdentify）wire 不兼容**（2.0.4，`c1237d74c`）：ServiceManager 与 GS/Agent 必须同版本发布，不支持跨版本滚动混跑。集群升级用停机窗口或整体替换。
3. **KV 表 key 长度预算 2712→900**（2.0.0 `e86e24c3c`；2.0.3 `d927ef715` 分档）：写入 >900 拒绝（新表 DDL 收紧为 VARBINARY(900)）；存量 901..2712 的旧 key 自 2.0.3 起可读/删/游标（按存量档 2712），但**不可再写回**。存量超长 key 需迁移（读旧写新）或治理。
4. **内建 Bag（tbag）表键改造**（2.0.1，`abe342ca7`）：`tbag` 的 key 从 String（bagName）改为 `BBagKey`（RoleId + BagName），并修复越权漏洞、新增 ResultCodeNotLogin=7。**存量 tbag 数据需迁移**；直接以 String key 访问的代码改为构造 BBagKey。
5. **GTable 外层 logTypeId 身份化**（2.0.2，`1cbf2fdd1`）：typeId 由 (row,col,val) 完整身份参与；跨版本混布不在支持范围，启用 gtable 的集群整体切换。
6. **Meta sealed 家族**（2.0.2，`0b7aa7329`）：线上 typeId 零漂移，但以基类 Meta 构造容器的自定义代码需改；用新 Gen.exe 重新生成。
7. **LinkedMap SerialNo**（2.0.0，`a27191d64`）：旧数据零迁移兼容；但 clear 后跨事务持有的旧 NodeId 一律视为不存在——依赖旧 NodeId 长期有效性的逻辑需复查。
8. **持久化容器 decode 负长度抛 ISE**（2.0.0，`4227d73a6`）：损坏数据显式报错而非静默清空——升级后若启动报 ISE，说明此前已有静默损坏数据。
9. **集合持久化后端三代演进**（pcollections→ktt→myktt，2.0.4–2.0.5）：磁盘序列化格式不变，无需数据动作；`zeze.collections.backend` 可回退。
10. **Onz BFlushReady 新增 Participant 字段**（2.0.3，`3f004c282`）：该兼容性说明仅适用于仍含 Onz 的旧版。
11. zeze.xml / solution.xml 格式无破坏性变化；solution 新能力（sortedmap、External.Depends、simplecs）为增量，旧定义兼容。

## 8. 推荐升级步骤

1. **环境**：确认 JDK 21；下游自带 netty 的同步升 4.2.18；用到 h2/rocketmq/rocksdb 的核对依赖声明（§2）。
2. **替换依赖**：zeze-java 升到 2.0.6。
3. **重新生成代码**：按仓库规则用 `Gen/PublishGen.bat` 构建 Gen.exe（如需），再跑根目录 `gen_use_publish.bat` 全量重生成。多个断点（Redirect 2.0.0、Meta sealed 2.0.2、JSpecify 2.0.4）都要求重生成，一次到位。
4. **编译修复**：按 §3.2 表逐项处理编译错误；随后按 §3.1 把 @Deprecated 调用迁到 Spec 家族（可分批）。
5. **配置检查**：按 §4 逐份检查各环境 zeze.xml（重点 CheckpointPeriod、FastRedoWhenConflict、ServerVersion、Dbh2 CommitServerAddress）。
6. **运维工具适配**：RunClass/ReloadClass/DbWeb 的 token（§5）。
7. **数据核对**：§7 第 3、4 项（超长 key、tbag 迁移）；如启用 gtable 按 §7 第 5 项整体切换。
8. **发布方式**：涉及 Redirect 双端与 SM Identify 的，同版本整体发布，不做跨版本滚动混跑（§7 第 1、2 项）。
9. **回归**：跑通业务全量测试；关注 §6 行为变化点（尤其 HasManagedException→Abort、Online 登录结果码、linkd 登出时序）。

## 9. 测试工程（参考 ZezeJavaTest 的项目）

- ZezeJavaTest 已从 JUnit3/4 迁移到 **JUnit 6（Jupiter）**：`@Before→@BeforeEach`、`Assert→Assertions`、JUnit3 命名约定的 `public void testXxx()` 在 Jupiter 下不会自动运行，需补 `@Test`。
- 测试三车道：`gradlew test`（仅 @Fast，类级并行）/ `integrationTest`（排除 fast/bench）/ `bench`（仅 @Bench）。
- 测试 JVM 内由 TestEnvLauncherListener 自动启动 ServiceManager/GlobalCacheManager，不再需要手工 bat；test_all.bat 已删除。
- 测试后端可用 `-PzezeTestDatabase=MySql|PostgreSQL|RocksDb|MongoDb` 重定向（默认 Memory）。

<a id="onz-removal"></a>

## 10. 升级到移除 Onz 的版本（2.1.3-SNAPSHOT）

移除范围包括跨集群 Procedure 两阶段提交、Saga 编排与补偿、协调者恢复和内建协议。模块编号 `11038` 保留。普通事务和 Dbh2 自有的两阶段提交不受影响。

### 修改调用方

| 旧版使用方式 | 升级操作 |
|---|---|
| `Application.getOnz()`、`Transaction.setOnzProcedure(...)`、`OnzServer`、`OnzAgent`、`registerSaga` 或跨集群调用 | 停用相关业务或先验证替代方案的提交、失败恢复、补偿和幂等语义。单个本地事务、RPC 或消息投递无法单独保证跨集群原子性 |
| `Checkpoint.flush(txn, null)`、`Checkpoint.flush(records, null)` 或第二参数为空集合 | 分别使用 `flush(txn)`、`flush(records)`。已有的 `flush(RelativeRecordSet)` 不变。曾传入实际参与方的调用需先迁移协调语义 |
| 自定义框架扩展引用 `RelativeRecordSet` 的参与方存取方法或提交入口 | 移除参与方绑定。包内提交入口改为 `tryUpdateAndCheckpoint(trans, procedure, commit, changes)` |
| `Zeze.Onz.Server`、自定义注册名和协议副本 | 切换时移除专用监听、注册和订阅，更新协议定义并重生成。保留其他组件仍依赖的服务发现和数据库配置 |

即使旧调用只传了空参数，旧字节码仍依赖原方法签名。请清理构建输出并重新编译应用、插件、工具和测试。核对仓外依赖、服务注册、配置、业务流水和存量目录，确认从未启用 Onz 的部署可按常规流程发布。

### 处理已启用或无法排除使用的部署

1. **在旧版本封住新入口。** 停止本地和远程发起、后台任务及外部新请求重试。保留旧协调者、原参与进程、服务发现与决策投递链路。记录发号域、工作目录、serverId、注册名、地址和进程启动批次。不要在同一笔事务中混用新旧节点。
2. **先保全证据。** 保存各方流水、分歧告警、异步续作以及 Saga 正向步骤和补偿记录。准备状态写入前就可能已有在途请求。Ready、分歧标记和 Saga 上下文依赖进程内存，重启、切换路由或等待清理超时可能丢失依据。
3. **用旧版完成恢复。** 对每个协调者的 `CommitOnzServer<serverId>` 做一致快照，在离线副本上双向比对 `CommitPoint` 和 `CommitIndex` 的键。由旧版按已有决策处理准备状态的回滚或补偿、提交状态的提交或结束。禁止另开写进程检查原库。旧协调者启动时会立即执行恢复，停止不会自动排空。
4. **逐笔确认终态。** 按业务单号、发号域和 tid 对照原参与方的实际提交、回滚、补偿及后端持久值。确认已接收的请求和续作均已结束，没有待投递决策或待刷数据。协调表为空或 RPC 应答成功仍可能伴随本地回滚。遇到单边记录、状态不明、`eDivergence`、`eSagaNotFound`、未知 tid 或证据不足时暂停切换，保留旧链路并进行业务核销。
5. **切换与回退。** 排空后先停旧协调者，确认没有迟到请求再停参与方，同批更新依赖方。保留旧制品、配置、最终一致快照、发号水位及核销记录。不要删除业务表、协调目录或重置 `OnzServerTidAutoKey`。如需回退，保持入口关闭，核对切换后的新写入和最新决策，恢复服务发现及参与方后再启动旧协调者。禁止用过期快照覆盖业务数据或重复执行提交和补偿。
