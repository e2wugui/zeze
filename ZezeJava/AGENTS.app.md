# ZezeJava 应用开发

Zeze 是限定应用框架：沿既定入口填写业务逻辑，不把所有公开 API 当作可任意组合的应用接口。

## 常规路径

- 在 XML 定义 bean、protocol、table，生成代码，在业务源码实现模块与 `Process*`；不手改生成文件。
- 保持默认事务和派发方式，在当前事务内通过生成的 table 访问数据。
- 当遍历表或规模不可控的容器，并根据遍历项访问其他表记录时，必须主动审视事务边界。除非业务明确要求跨项原子性或一致性，否则优先拆分为每项一个独立事务，包括只读操作。业务语义不明确时，先与用户讨论。
- 设计或修改会被多节点高频并发写入的全局单点数据（如排行榜、全服计数/汇总、活动池、热门共享记录等）时，必须主动审视是否可以 **Rank 化**（参照 `Zeze.Game.Rank` 模式）：避免将高频写集中到同一条表记录引发跨服 `GlobalCoordinator` 锁竞争、频繁 Reduce 与事务重试。若业务允许可分片/可聚合写入（按可控 `concurrentLevel` 分段存储，并结合 `RedirectHash` 将同分段写路由到固定节点本地串行）且读侧接受合并分段快照与短时缓存的最终一致性，优先采用分片写 + 读时聚合方案；若业务需要强一致实时互斥或精确扣减（如严格不超卖库存），或语义不明确，先与用户讨论权衡。
- 事务可能重试或回滚；任务、消息等副作用使用事务感知入口。
- 异步任务优先用 `TaskSpec`，在线通知优先用 `OnlineSpec.send`；`Now` 入口会立即执行。
- 持久定时器在事务内调用 `Timer.schedule`；框架已处理提交后安装，无需再包一层 `whileCommit`。
- 不跨事务或异步边界持有托管 Bean；传主键并重新读取，或传独立快照。
- 运行中可以动态开表。所有已打开的表（包括内存表）由 Application 在最终检查点后统一关闭。模块先停业务，等 Application.stop() 返回后再反注册表。

## 扩展边界

常规业务逻辑和普通 Java 工具自主实现；已有扩展规则覆盖或任务明确授权的能力，按适用条件使用。

改变事务/派发方式、采用弱一致性读取、绕过提交时机立即执行副作用，或修改框架时，先核对扩展规则；规则未覆盖且无明确授权，说明必要性与语义变化并确认。

## Dynamic 类型组合

部署入口通常在创建 App 前调用一次全局 Builder。同一进程内的多个应用一起组合，使用同一持久化表的不同进程也要采用一致的候选声明。

```java
Schema.builder()
    .modules(AppA.moduleClasses())
    .modules(AppB.moduleClasses())
    .include(SafeBatch.SCHEMA)
    .extend(TimerCustomData.SCHEMA, TestBean.SCHEMA)
    .build();
```

- XML 的 `extend` 生成模块或组件的静态 `SCHEMA`。`Schema.module().include(...).extend(...).build()` 只组合局部声明。使用带数据库的 Provider 时记得包含 `SafeBatch.SCHEMA`。
- 具名动态包装类统一使用 `SCHEMA`（`Schema.DynamicDef`）声明扩展、查找类型和创建实例。旧代码的 `Payload.REGISTRY` 改为 `Payload.SCHEMA`，重新生成并编译。
- 旧的 `Application.registerExtensions` 和 `DynamicRegistry.register` 调用移到入口。无 Application 的客户端也遵循相同规则。启动、停止、重新创建 App 都不会改变类型关系。
- 手工装配可用 `.modules(app.getModules().values())`，前提是构造、Register、Initialize 都不使用待链接的扩展。缺少 SCHEMA 的普通模块会被跳过。
- 静态候选可提前编解码。持久化表首次触及开放 Dynamic 前必须完成链接，包括预检和动态开表。有数据库的 Application 默认安装 Queue，其持久化表也会触及开放 Dynamic。没有扩展时可用 `Schema.builder().build()` 显式确认空集合。每个应用只持久化从其表可达的定义。
- 共享边界由定义 `Zeze.Metadata.Schema` 的类加载器决定。共享父加载器中的框架类时，子加载器也共享链接结果。重复、并发或重入 build 会报错。校验失败后可以用修正的声明重试。候选工厂应无副作用，校验期间只能查询静态候选。校验完成后逐个安装索引，依赖扩展的代码应等到 build 成功返回。

## 应用生命周期

- 使用 `try (var app = App.create(config)) { app.start(); ... }`。客户端在创建时传入 `Transport`，启动统一无参。停止或启动失败后重新创建实例。
- 构造函数只建立对象关系。模块可以保存 `App`，此时其他字段可能尚未赋值。生成的 App 通过 `createModules()` 批量创建模块，手工构造模块的 App 改用 `setModules(...)` 提供实例。两种入口只能选一个。装配后通过 `getModule(fullName)` 或只读的 `getModules()` 查询固定模块集合。Provider 内置模块单独参与绑定。HttpSession 由 HttpServer 启停，同一 Application 只允许一个活动实例。在手写 App 构造函数中完成 Provider 等依赖装配，最后调用一次 AppBase 的 `wireModules()`。所有模块先登记并绑定 Redirect，再全量 `Register` 和全量 `Initialize()`。模块在无参 `Initialize()` 中通过构造时保存的 `App` 访问依赖。兄弟模块可查找，但未必已初始化。装配期间仅操作实例内的表、协议和元数据。
- 应用重写 `onStart()`，框架已启动 Zeze。按依赖顺序调用 `startModules()`、`startComponent(start, stop)`、`startService()`，需要时在服务就绪后调用 `startLastModules()`。有受管模块时，`onStart()` 返回前必须完成 `startModules()`。两个模块启动方法各最多调用一次，禁止重入，且 `startLastModules()` 只能在 `startModules()` 成功后调用。模块启动失败应直接传播异常，由框架回滚。生成器将 `ModuleStartOrder` 中的模块按配置顺序放在最前，其余按原定义顺序追加。创建、装配和启动共用这一顺序，停止前通知和停止按逆序执行。模块按需覆盖无参 `Start()` 和 `Stop()`，直接使用 `App` 字段。旧模块须移除这两个方法的 App 参数并加上 `@Override`，否则框架会调用接口默认实现。`Start` 与 `Stop` 配对，`StartLast` 与 `StopBefore` 配对。每次调用启动方法前登记对应清理，清理须能处理部分启动。停机或启动失败时先逆序执行已登记的 `StopBefore`，再逆序清理组件。需要多服协调时，由具体 App 公开 `prepareStop()`，内部调用受保护的 `stopBeforeModules()`。各服先准备，再逐一停机，已执行的通知不会重复。没有调用 `StartLast` 的模块不会收到 `StopBefore`。
- 托管应用在 `onStart()` 成功且模块启动检查通过后自动恢复 DelayRemove 历史任务。在 `onStart()` 返回前注册全部 JobHandle，无需调用 `endStart()`。启动中新提交的任务沿用提交回调，未知处理器的历史任务保留。独立 Application 在启动和处理器注册完成后、提交新任务前显式调用一次 `resumePendingJobs()`，在事务外执行。
- 定时器回调从 `context.timer.getZeze()` 取得本次执行的 Application。项目名不能区分同 JVM 的同名实例，接管后也不代表当前执行者。
- 用 `registerCleanup(cleanup)` 登记逆序清理动作。构造期间的 `registerCleanup` 仅用于取消 Future 等逻辑通知。连接、线程池、定时器、外部注册均在启动时取得。停机在事务及回调之外执行，所有清理都尝试后报告首个异常，其余见 `getSuppressed()`。
- 创建服务前用 `AcceptorConf`、`ConnectorConf`、`WebsocketConf` 声明端点。允许多个服务复用同一份配置，使用期间不要修改定义。动态增删连接和查询实际端口直接调用 `Service` 的方法。启动前用 `service.forEachWebsocket(ws -> ws.setHttpServer(httpServer))` 绑定 HTTP 服务。有效选项用 `service.getSocketOptions()` 和 `service.getHandshakeOptions()`。自定义连接可重写 `ConnectorConf.create()`，每次返回新实例。
