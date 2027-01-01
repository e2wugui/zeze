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
| 增量回放改为目标 Bean 驱动流式 `applyDelta`（移除 `LogRegistry`） | 2.1.4-SNAPSHOT | API、线格式（需重生成） | §3.3、§7 |
| GTable 动态单元格只接受 `DYNAMIC` 值类型 | 本次升级 | 旧数据读取 | [动态行迁移](#gtable-dynamic-row) |
| Java 完整值解码取消 `BEAN` 和 `DYNAMIC` 双向隐式转换 | 本次升级 | 字段类型变更 | [字段类型迁移](#bean-dynamic-tags) |
| Java 动态编号 0 保留给空值，字段映射方法改为 protected | 本次升级 | API、重生成 | [动态空值迁移](#dynamic-empty-id) |
| `GlobalCacheManager` 改名为 `GlobalCoordinator`（简称 `Global`，服务端去掉 `Async`） | 本次升级 | API、XML 配置、线格式（需重生成） | [GlobalCoordinator 改名迁移](#global-coordinator-rename) |

升级时请按目标版本核对下列事项。

<a id="gtable-dynamic-row"></a>

**GTable 动态行迁移**　v2.0.2 将动态单元格的类型误写为 `BEAN`，载荷中仍包含动态类型编号。新版按行校验内层 Map 的值类型，拒绝该格式。若有这类存量数据，升级前请先用 v2.0.3 读取并重新编码写回所有受影响的记录。仅升级运行库不会重写已有数据。普通 Bean 单元格和外层行包装仍使用 `BEAN`。

<a id="bean-dynamic-tags"></a>

**Java 字段类型迁移**　普通 Bean、Data 和 BeanKey 的完整值使用 `BEAN`，DynamicBean 和 DynamicData 的完整值使用 `DYNAMIC`。类型不匹配时默认抛出异常，不再跳过动态编号或用编号 0 选择默认类型。需要转换的旧数据应按原类型读取，显式选择目标类型并重新编码。动态字段的增量操作仍使用 `BEAN` 外层标记。

<a id="dynamic-empty-id"></a>

**Java 动态空值迁移**　请使用配套生成器重新生成并编译调用方。编号 0 由基类直接创建独立的 `EmptyBean` 或返回 `EmptyBean.Data.instance`。手写工厂只处理非零编号，业务值不得映射到 0，非零编号也不得返回空占位对象。若旧工厂用 0 表示业务类型，须先用旧代码读取并改写为非零编号。

生成类的 `toTypeId`、`toBean(long)` 和 `toData(long)` 改为 `protected`。外部调用方用 `specialTypeId(value)` 获取字段编号，用 `createValue(id)` 创建值而不替换当前内容（未知编号可能返回 null）。需要立即替换时用 `newBean(id)` 或 `newData(id)`。无参的 Bean 和 Data 转换方法不变。

`DynamicData` 已删除受保护的 `typeId` 字段。手写子类改用 `getTypeId()` 读取编号，通过 `setData(value)` 或 `newData(id)` 替换内容并重新编译。两种动态包装类都按当前字段映射计算编号。旧编号别名仍可由工厂接受，二进制和 JSON 写回时使用规范编号，升级前请确认接收方能识别它。JSON 中的 `typeId` 是虚拟字段，字段过滤器可按传入的基类和字段名识别它。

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
| `Game.Online.defaultInstance` / `Arch.Online.instance` | 2.0.0 | 从所属 Application/Provider 取 Online 实例 |
| `Application.getAppInstance(projectName)`、`Online.findOnline(String)`、`DelayLogout.logout(custom)` | 2.1.6-SNAPSHOT | 持有 Application 引用，改用 `Online.findOnline(app)`、`DelayLogout.logout(app, custom)`。定时器中取 `context.timer.getZeze()`，旧任务无需改写 |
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

增量跨进程回放由“全局 `LogRegistry` 脱离目标解码 + `followerApply`”重构为**目标 Bean 驱动的流式 `applyDelta(IByteBuffer)`**：

- 使用配套的新版 `Gen.exe` 重新生成相关表、Bean 和 BeanKey，并与 Java 运行库一起升级。
- **线格式变更**。字段按编号递增写原生 Tag，以 0 结束。集合、CollOne、DynamicBean 的增量统一使用 BEAN，删除了复合增量的 BYTES 长度外帧和日志 typeId。String、Binary、Decimal 仍使用原生 BYTES。
- **同步切换**。先停止产生旧格式记录，使用旧端排空待回放记录，或以一致的完整快照和对应偏移重建副本。再同时切换收发端和生成代码。没有新旧格式双读。
- 已移除 `Zeze.History.Helper`、`LogRegistry`、`LogRegistration`、`LogMeta`、`BeanKeyMeta`、`LogOneMeta`、`LogOneValue`、`LogDynamicValue` 以及全部 `Log*Value` 基类（合并回对应 `Log*` 类），同时移除生成的 `registerLogs` 和 `followerApply` 方法。

| 旧调用 | 新调用 |
|---|---|
| `Helper.register*` / `LogRegistry.register*` / `Bean.registerLogs` | 全部删除；流式 `applyDelta` 无需任何注册 |
| `var r = new Changes.Record(table); r.decode(bb); var v = r.apply(prev);` | `var v = table.applyChange(prev, bb);`（或 `Changes.Record.apply(table, prev, bb)`） |
| `bean.followerApply(LogBean.decode(0, bb))` | `bean.applyDelta(bb)` |
| `coll.followerApply(decodedLog)` | `coll.applyDelta(bb)`，已知复合字段从 `applyDeltaField` 调用 `coll.applyDelta(tag, bb)` 校验 BEAN 类型 |
| `new CollOne<>(value, LogOneMeta.get(V.class))` | `new CollOne<>(value, V::new)` |
| `DynamicField.declare(...)` / `BValue.newDynamicBean_Xxx()` / `List2Meta.createDynamic` 等 | 已移除；每个动态字段生成具体子类 `BValue.DynamicBean_<var>`（继承抽象基类 `DynamicBean`），直接 `new BValue.DynamicBean_<var>()`，容器统一走 `List2Meta.get` / `Map2Meta.get` / `SortedMap2Meta.get` / `GTable2.getFactory` |
| `LogIntValue` / `LogDynamicValue` / `LogOneValue` 等 | 直接使用合并后的 `LogInt` / `LogDynamic` / `LogOne` 等 |

`DynamicData.registerJsonParser(...)` 已移除。升级运行库时请删除手写调用，并用配套生成器重新生成、编译旧代码。每个 `Json` 实例在首次创建类型元数据时自动为 `DynamicBean` 和 `DynamicData` 子类选择默认解析器。需要自定义解析时，在对应实例上调用 `json.getClassMeta(MyDynamic.class).setParser(...)`。清空元数据缓存后会恢复默认解析器。

动态 JSON 默认先写 `typeId`，再写 `bean` 或 `data`，仍可读取内容在前的旧 JSON。按原始文本比较或签名的调用方需注意输出顺序变化。工厂无法识别的非零编号会抛出 `IllegalStateException`，请先更新对应的类型映射。重复的编号或内容字段会抛出 `IllegalArgumentException`。

`Bean.applyDelta` 的两个公开入口均为 `final`，仅允许回放到非受管对象。对受管对象直接回放会在读取增量前抛出 `IllegalStateException`。如需在副本上回放，先在可读事务中调用 `copy()`。

手写普通 `Bean` 子类覆写 `applyDeltaField(int varId, int tag, IByteBuffer bb)`（未知字段交由 `super.applyDeltaField` 返回 `false`，由 `Bean.applyDelta` 自动跳过）。使用专用增量格式的子类需将原有的 `applyDelta(IByteBuffer bb)` 覆写迁移到 `protected void applyDeltaImpl(IByteBuffer bb)` 并重新编译。
已删除 `Log.isFramedDelta()` 和 `Bean.applyFramedDelta()`。手写 Bean 和 BeanKey 按 BEAN 写出的完整值必须遵守标准 Tag、继承分隔符和结束符规则，确保已知解码和通用跳过消费相同范围。动态完整值使用 DYNAMIC。
未知业务字段可跳过，未知操作、非法结构和缺失目标会中断回放。失败时副本可能已部分修改，应丢弃并重新同步。
`DynamicBean` 的编辑增量携带目标 `expectedSpecialTypeId`，状态分歧时抛出 `IllegalStateException`。

### C# 客户端增量回放（conf+cs+net）

Java 发送端、C# 运行库和生成代码须配套升级。切换前用旧版本排空增量，或重新获取完整快照。新客户端不双读旧日志格式。

1. 移除 XML 的 `<FollowerApplyTables>` 和启动时的 `FollowerApplyTables.RegisterLog()`。生成器对旧配置给出警告。仅靠原注册配置引用的类型应显式声明 `<bean ref="..."/>`。用新版 Gen 重新生成项目和组件，清理旧的 `FollowerApplyTables.cs`。
2. 使用 `confcs.csproj` 或同步运行库源码，删除原 `Log`、`LogBean`、`LogConfDynamic`、集合日志及 `CollApply`。手写 Bean 覆写 `ApplyDeltaField`，未知字段交给基类。父子类的非瞬态字段编号须互不冲突。
3. 选择与当前读取位置匹配的入口。一次调用只消费一条变更。

| 输入起点 | 调用 |
|---|---|
| 表名、带长度的 Key、记录 | `ChangesRecord.Apply(bb, getTable)` |
| 已读表名与 Key，下一字节为记录状态 | `ChangesRecord.Apply(table, key, bb)` |
| 业务自行管理缓存，下一字节为记录状态 | `value = ChangesRecord.Apply(value, bb, () => new BValue())` |
| 已读 Edit 状态，下一字节为根字段 Tag | `value.ApplyDelta(bb)` |

Remove 返回 null，Put 完整解码后替换，Edit 原位修改已有对象。空 Edit 仍须消费结束符。缺少 Edit 目标、动态类型不匹配或操作非法时终止回放。流式回放失败时对象可能已经部分修改，须丢弃副本并重新同步。对于明确未加载的分页记录，可在读完 Edit 状态后调用 `bb.SkipUnknownField(ByteBuffer.BEAN)` 消费整个根增量。

动态值使用各字段自己的特殊编号映射，0 对应空值。生成字段和集合元素用 null 表示空，手写 `ConfDynamicBean` 使用 `ConfEmptyBean`。完整值的 BEAN 与 DYNAMIC 不再隐式互读。`conf+cs+net` 的 `array[byte]` 按 Java List 编码，二进制块使用 `binary`。Java BigDecimal 须限制在 C# decimal 可精确表示的范围内。

在 JDK 21 和 .NET 10 环境运行 `confcs/tests/confcs-dynamic-logs/run.ps1`，可用 Java 实际提交的记录和完整快照验证 C# 回放。

### 进程内变更 API 迁移

本次 Java API 调整需要重新编译调用方。完整 Bean、持久化和上述原生 Tag 增量格式均不变。

- 自定义事务日志实现 `TransactionLog`。监听器读取 `Change`，仅在同步回调中只读使用借用对象。
- `Changes.Record.getVariableLog` 和 `getLogBean` 改为 `getVariableChange` 和 `getBeanChange`。候选根索引只在收集期间使用，删除 `getLogBeans` / `getBeanChanges`。节点工厂改为 `createChange` 和 `getOrCreateChange`。
- `LogBean` 改为 `Zeze.Transaction.BeanChange`，从 Collections 包迁出。`getThis()` 改为 `getSource()`，返回借用的源 Bean，可能为 `null`。用 `getVariableChange(id)`、`getVariableCount()` 和 `forEachVariable(action)` 查询直接字段。
- List、Map、SortedMap 和 Set 的集合变更类构造函数改为包级可见。原先直接传入可变容器构造变更的外部代码需要迁移并重新编译。业务代码从监听器读取实际变更，框架通过集合的 `createChange` 构造变更，仓库内跨包测试通过 `ChangeFixture` 构造特殊载荷。
- List、Map、SortedMap、Set 采用 Change 后缀。List 用 `getOperationCount()` 和 `getOperation(i)` 读取原始操作。List2 用 `forEachChanged((child, index) -> ...)` 读取原位编辑。
- Map 和 SortedMap 用 `forEachModified(put, remove)` 读取结构变更，Set 用 `forEachModified(add, remove)`。Map2 和 SortedMap2 另用 `forEachChanged((key, value, child) -> ...)` 读取原位编辑的键、最终值和子变更。两个入口的键互斥，需要同步所有最终值时分别遍历两者。
- 删除 `Zeze.Transaction.Log`、`getTypeName()` 和通用值转换。用 `if (record.getVariableChange(id) instanceof LogInt field)` 判断后读取 `field.value`。字符串用 `LogString.stringValue()`，JSON 访问器用 `getValue()` 获取暂存对象。跨类型读取交给接收端 `IByteBuffer` 和 `applyDelta`。

### 3.4 Java 动态字段的类型编号

升级事务运行库时，用配套 Gen 重新生成并编译 Java 包装类。手写子类须将 `createEmpty()` 改为 `createCopy(Bean value)`，在新包装器的构造器中调用 `super(字段编号, value)`。传入的值已经深拷贝，无需再次复制。如使用了带初值的 `Typed` 构造器或重写了旧版 `createCopy`，移除末尾的 `long typeId` 参数。将 `copyForField()` 改为 `copy()`。旧包装类与新库不能混用。

二进制仍写字段编号和载荷，SQL JSON 仍写 `typeId` 和 `bean`。编号现在由事务可见的值推导。自定义 `toTypeId` 须稳定、无副作用，不能依赖可变业务字段或当前事务。检查每个合法编号在工厂创建、解包后能否映回原编号。若多个旧编号指向同一类型，重新编码会写入正向映射的规范编号。升级前应核实旧读端接受该编号，以及业务是否要求保留别名。需要透明转发未知载荷的开放映射可使用 `RawBean` 保存原编号和字节。

### 3.5 Java 事务映射值的定位键

升级 Java 运行库时，用配套的 Gen 重新生成映射值并重新编译调用方。映射值的泛型上界改为 `MapValueBean`，部分方法的 JVM 签名随之改变。持久化和增量的二进制编码保持不变。

- 手写的 `PMap2`、`PSortedMap2` 和 `GTable2` 值类型应继承 `Zeze.Transaction.Collections.MapValueBean`，删除原有定位键字段和两个 `mapKey` 方法。已有继承链时，在原来直接继承 `Bean` 的那一层调整基类。`DynamicBean` 已完成适配。
- `Bean` 不再声明 `mapKey()`。处理映射值的泛型方法改用 `V extends MapValueBean`。通用代码先用 `if (bean instanceof MapValueBean value)` 判断类型，再读 `value.mapKey()`。
- 移除 `value.mapKey(key)` 调用。通过 `map.put(key, value)` 或批量写入建立映射关系，仍可用 `value.mapKey()` 读取定位键。向另一个受管映射写入已有受管值时，先用 `copy()` 创建独立副本。

### 3.6 Java RocksRaft 映射值的定位键

手写的 `CollMap2` 和 `CollSortedMap2` 值类型改为继承 `Zeze.Raft.RocksRaft.MapValueBean`，删除自定义定位键字段和两个 `mapKey` 方法。对应的日志类型也收紧了泛型上界。用配套 Gen 重新生成 RocksRaft 代码并重新编译调用方，持久化和 Raft 日志格式保持不变。

通过 `put` 绑定定位键，用 `value.mapKey()` 读取。普通 `Bean` 不再提供定位键接口。RocksRaft 仍禁止将已受管的值放入另一个映射，即使目标映射未受管。需要复用时先调用 `copy()`。

## 4. 配置迁移（zeze.xml）

升级前必查：

- **`CheckpointPeriod` 必须 >0**（2.0.2，`31356d535`）：`<=0` 启动即抛 `IllegalStateException`（此前单核 100% 忙转）。各环境 zeze.xml 逐份检查。
- **`FastRedoWhenConflict` 缺省统一 false**（2.0.2，`2f40e963a`）：此前"有 zeze.xml 但未写该属性"隐式为 true；依赖旧行为的部署需显式写 `FastRedoWhenConflict="true"`。
- **`ServerVersion` 属性删除**（2.0.4）：SM Identify 上报、Takeover 梯队判据改用 `appVersion` 高 16 位，确保正确填写应用主版本。
- **Dbh2 统一由 CommitServer 协调提交**。删除根节点的 `Dbh2LocalCommit` 和 `Dbh2Config` 中的 `LocalCommit`。先部署 CommitServer 并确认已在同一 Master 注册。客户端通过 Master 发现服务，也可用 `CommitServerAddress` 指定初始地址。已有协调器须保留原地址及配套的 CommitRocks 数据，详见 [Dbh2 部署与恢复](src/content/docs/database/dbh2.md)。
- **`HotWorkingDir` / `HotDistributeDir` 属性删除**（2.1.0-SNAPSHOT）：`Config` 已移除相关字段与 getter/setter，zeze.xml 中可清理旧属性；solution.xml 中残留的 `hot` / `HotSrcDir` 属性将被 `Gen.exe` 静默忽略。

新增可选项（按需）：`Config.EnableGlobalFastFail`（2.0.0，默认 false）、`zeze.collections.backend=pcollections|kt|ktt|myktt`（2.0.4 起，默认 2.0.5 起为 myktt；启动时定型）、旧版 Onz 协调决策 sync WAL 开关（2.0.6 默认开，组件移除后不再适用）。

gen 脚本路径变化（2.0.5，`cda68600e`、`b7fffd1ff`）：根目录 `PublishGen.bat` → `Gen/PublishGen.bat`；`component.confcs.client.xml` → `confcs/`；`gen_use_*.bat` 不再生成 zoker。CI 中的旧路径引用需更新。

## 5. 安全默认值变化（运维必读）

- **RunClass / ReloadClass 端点强制 token 鉴权**（2.0.2，`1d2af7266`）：请求须携带 `X-Zeze-Token` 头或 `token` 查询参数，失配 403。无参构造自动生成随机 token 并打日志——使用这两个端点的运维工具必须改造取 token。
- **DbWeb 六个数据端点强制 token**（2.0.3，`96121919c`）：ListTable/WalkTable/GetValue/PutRecord/DeleteRecord/ClearTable 失配 403 并断连；同样无参构造自动生成随机 token。已有自动化脚本需携带。
- **DbWeb 二进制键**。升级后刷新内置页面。脚本若需回传列表中的 Binary 键，请在 WalkTable、GetValue、PutRecord 和 DeleteRecord 请求中统一指定 `binaryKey=hex`，分页游标和记录键均使用列表返回的完整字符串。例如字节 `0x41` 对应 `k=hex%3A41`，空键对应 `k=hex%3A`。未指定时仍按 UTF-8 解析输入，旧列表的显示文本不能用作二进制键。
- LoginQueue 令牌加密密钥/IV 改 SecureRandom（2.0.1）：升级后旧签发的排队令牌失效（一次性，重新排队即可）。

## 6. 行为与语义变化

### Java 持久任务恢复（2.1.6-SNAPSHOT）

`Application.endStart()` 已弃用。托管 App 删除该调用，在 `onStart()` 返回前注册全部 JobHandle。框架在启动检查通过后自动恢复 DelayRemove 历史任务，跳过本次启动已提交的新任务。独立 Application 在启动并注册全部处理器后、提交新任务前，在事务外调用 `resumePendingJobs()`。重复调用不会重复派发。

启动恢复保留处理器缺失的任务。显式调用 `DelayRemove.continueJobs()` 仍会重新派发并清除未注册的任务，不能和启动恢复混用。

### Java JSON 字段与嵌套事务

使用 `value="JSON_OBJECT"` 或 `value="JSON_ARRAY"` 的项目需同步升级 Java 框架和生成器，并重新生成 Bean。旧 getter 在嵌套事务中可能直接修改父保存点的 JSON，导致回滚后仍然保留修改。新 getter 在首次取得共享对象的可写引用时使用 Fastjson2 的 `JSON.copy` 和 `WriteNulls` 复制，数据库和增量流仍按原有字符串格式写入。

在每个保存点内通过 Bean 获取可写 JSON。跨嵌套事务调用时传 Bean，返回后重新获取 JSON，包括内部数组和子对象。直接使用外层传入的可变引用会绕过复制。

### 其他行为变化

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
11. **增量记录（`Changes.Record` / `BeanChange`）线格式不兼容**（2.1.4-SNAPSHOT）。复合增量改为原生 BEAN，旧的长度外帧和日志类型号均已删除。状态固定占一个字节，Edit 直接写根增量，删除根日志数量，空 Edit 为 `02 00`。Map1 和 SortedMap1 的增量字段号与 Map2 和 SortedMap2 对齐，1 删除、2 新增或替换。仅后两者允许字段 3 原位编辑。标准完整 Bean 格式及 Remove、Put、Edit 外层语义不变。切换前请用旧端消费完存量增量或从完整快照重建副本。通过 `ChangeListener` 跨进程传输增量的发送端与接收端须同步升级并重生成代码。
12. zeze.xml / solution.xml 格式无破坏性变化；solution 新能力（sortedmap、External.Depends、simplecs）为增量，旧定义兼容。

## 8. 推荐升级步骤

1. **环境**：确认 JDK 21；下游自带 netty 的同步升 4.2.18；用到 h2/rocketmq/rocksdb 的核对依赖声明（§2）。
2. **替换依赖**：zeze-java 升到 2.0.6。
3. **重新生成代码**：按仓库规则用 `Gen/PublishGen.bat` 构建 Gen.exe（如需），再跑根目录 `gen_use_publish.bat` 全量重生成。多个断点（Redirect 2.0.0、Meta sealed 2.0.2、JSpecify 2.0.4）都要求重生成，一次到位。
4. **编译修复**：按 §3.2 表逐项处理编译错误；随后按 §3.1 把 @Deprecated 调用迁到 Spec 家族（可分批）。
5. **配置检查**：按 §4 逐份检查各环境 zeze.xml（重点 CheckpointPeriod、FastRedoWhenConflict、ServerVersion、Dbh2 的 Master 地址、CommitServer 注册及持久化目录）。
6. **运维工具适配**：RunClass/ReloadClass/DbWeb 的 token（§5）。
7. **数据核对**：§7 第 3、4 项（超长 key、tbag 迁移）；如启用 gtable 按 §7 第 5 项整体切换。
8. **发布方式**：涉及 Redirect 双端、SM Identify 或跨进程增量回放的，同版本整体发布，不做跨版本滚动混跑（§7 第 1、2、11 项）。
9. **回归**：跑通业务全量测试；关注 §6 行为变化点（尤其 HasManagedException→Abort、Online 登录结果码、linkd 登出时序）。

## 9. 测试工程（参考 ZezeJavaTest 的项目）

- ZezeJavaTest 已从 JUnit3/4 迁移到 **JUnit 6（Jupiter）**：`@Before→@BeforeEach`、`Assert→Assertions`、JUnit3 命名约定的 `public void testXxx()` 在 Jupiter 下不会自动运行，需补 `@Test`。
- `gradlew test` 运行日常自包含测试，`regressionTest` 单独运行 Fast 回归，`allFastTest` 用一个 JVM 运行以前由 `test` 执行的完整 Fast。`check` 和 `build` 保留完整 Fast 覆盖。`integrationTest` 包括 `@Extra`。其余任务见 [测试说明](../ZezeJava/ZezeJavaTest/TESTING.md)。
- 测试 JVM 内由 TestEnvLauncherListener 自动启动 ServiceManager/GlobalCoordinator，不再需要手工 bat；test_all.bat 已删除。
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

<a id="global-coordinator-rename"></a>

## 11. `GlobalCacheManager` 改名为 `GlobalCoordinator`

`GlobalCacheManager` 改名为 `GlobalCoordinator`，简称 `Global`。本次为**破坏性改名**（不保留旧 XML 别名与旧协议号），请同批升级协调服务端与全部应用节点。

### 代码与类/包名迁移

将全名 `GlobalCacheManager` 替换为 `GlobalCoordinator`，服务端名称同时去掉 `Async`。原有的 `GlobalAgent`、`GlobalClient`、`IGlobalAgent`、`GlobalStateStore` 等名称保持不变。

| 旧符号 / 包 / 任务 | 新符号 / 包 / 任务 |
|---|---|
| `Zeze.Services.GlobalCacheManagerAsyncServer` | `Zeze.Services.GlobalCoordinatorServer` |
| `Zeze.Services.GlobalCacheManagerWithRaft` / `...Agent` | `Zeze.Services.GlobalCoordinatorWithRaft` / `...Agent` |
| `Zeze.Services.GlobalCacheManagerConst` / `...Perf` | `Zeze.Services.GlobalCoordinatorConst` / `...Perf` |
| `Zeze.Services.GlobalCacheManager.*`（非 Raft 协议包） | `Zeze.Services.GlobalCoordinator.*` |
| `Zeze.Builtin.GlobalCacheManagerWithRaft.*`（模块 `11001`） | `Zeze.Builtin.GlobalCoordinatorWithRaft.*`（模块 `11001`，需重生成） |
| `GlobalCacheManagerConst.CleanupErrorGlobalCacheManagerHashIndex` | `GlobalCoordinatorConst.CleanupErrorGlobalCoordinatorHashIndex` |
| `Config.get/setGlobalCacheManagerHostNameOrAddress` / `...Port` / `...LoginTimeout` / `GlobalCacheManagersConf` | `Config.get/setGlobalCoordinatorHostNameOrAddress` / `...Port` / `...LoginTimeout` / `GlobalCoordinatorsConf` |
| `IGlobalAgent.getGlobalCacheManagerHashIndex` | `IGlobalAgent.getGlobalCoordinatorHashIndex` |
| Gradle 任务 `startGlobalCacheManager` / `startGlobalCacheManagerAsync` | `startGlobalCoordinator` |

旧版还用 `GlobalCacheManager` 三个单词的首字母作缩写。按标识符的命名风格，将缩写替换为 `Global`、`global` 或 `GLOBAL`。

| 位置 | 迁移后的名称 |
|---|---|
| `Zeze.Services` 下的类 | `GlobalConfig`、`GlobalLeaseCoordinator`、`GlobalSessionManager`、`GlobalSpillDirectory` |
| `GlobalCoordinatorConst` 返回码 | `GlobalNotLeader`、`GlobalReclaiming` |
| `AchillesHeelConfig` 回收超时常量 | `DEFAULT_GLOBAL_LEASE_RECLAIM_MS` |
| 方法和字段 | `getGlobalConfig`、`getGlobalTerm`、`globalTerm`、`globalReclaimTimeoutMs` |

### XML 配置迁移（破坏性）

所有环境的 `zeze.xml` / `server.xml` 必须同步修改下列节点与属性名：

| 旧配置 | 新配置 |
|---|---|
| `GlobalCacheManagerHostNameOrAddress="..."` | `GlobalCoordinatorHostNameOrAddress="..."` |
| `GlobalCacheManagerHostNameOrAddress="GlobalCacheManagersConf"` | `GlobalCoordinatorHostNameOrAddress="GlobalCoordinatorsConf"` |
| `GlobalCacheManagerPort="..."` | `GlobalCoordinatorPort="..."` |
| `GlobalCacheManagerLoginTimeout="..."` | `GlobalCoordinatorLoginTimeout="..."` |
| `<GlobalCacheManagersConf>...</GlobalCacheManagersConf>` | `<GlobalCoordinatorsConf>...</GlobalCoordinatorsConf>` |
| `<CustomizeConf Name="GlobalCacheManager" .../>` | `<CustomizeConf Name="GlobalCoordinator" .../>` |
| `CustomizeConf` 中以旧缩写开头、以 `ReclaimTimeoutMs` 结尾的属性 | `GlobalReclaimTimeoutMs="..."` |
| `<ServiceConf Name="GlobalCacheManager" .../>` | `<ServiceConf Name="GlobalCoordinator" .../>` |

### 线格式、持久化与升级注意事项

1. **协议号变更（不支持跨版本混跑）**：非 Raft 协议（`Zeze.Services.GlobalCoordinator.*`）按类全名哈希计算 `ProtocolId_`，Raft 协议模块（`Zeze.Builtin.GlobalCoordinatorWithRaft.*`）改名重生成后 `ProtocolId_` / `TypeId_` 亦同步变化。客户端（GS）与协调服务端必须同步停机切换，不允许新旧版本混连。
2. **Raft 模式**：模块 `11001` 内部表名仍为 `Global` / `SessionLease`，但历史 Raft 日志中记录了旧 `RaftRpc` 的 `TypeId_`。升级前请先排空/停服并按需清理或重建协调器 Raft 日志目录，避免重放旧 `TypeId_` 日志失败。
3. **代码重生成**：如独立工程副本了 `solution.zeze.xml`（例如 `zezeboot`），同步将模块与组件名更新为 `GlobalCoordinatorWithRaft` / `GlobalCoordinatorWithRaftAgent` 并使用配套 `Gen.exe` 重新生成。
4. `GlobalSpillDirectory` 的**根锁文件和溢写目录**从 `.zeze-<旧缩写>.lock` 和 `<旧缩写>-s*`（缩写全小写）改为 `.zeze-global.lock` 和 `global-s*`。新版不会自动清理旧版异常退出后残留的溢写目录，升级停服后可手动清理。
5. 控制面仅接受 Zeze Bean Tag 格式，不再读取旧裸格式。升级前停掉全部应用与协调器，清空该部署的数据库和 Raft 数据目录，再以统一配置启动。普通版首次启动按 InputBufferMaxProtocolSize 固定部署的 Reclaim 单键上限。后续节点必须能容纳该上限，更大的接收缓冲区只增加批次容量。
