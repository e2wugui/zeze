# Util 与 Component 阶段归属

同文件含多个目标时，以首要目标分组。编号由 3.tsv 关联原始 action_items.csv 数据序号。全部仅静态复核，运行待验证。

- 第一阶段，误绿与可观察判据。U1、U2、U3、U038、U046、U111、U130、M1、M2、C4、U016、U040、U059、U068、U091、U178、U186、U195、U197、U204、U207、U209、D11。U091 同文件删除重叠 testF，主会话需同步记录。
- 第二阶段，隔离与资源。U010、U022、U029、U030、U036、U043、U053（含新增 TestMonitorDeadlockDetection）、U057、U151–154、U196。
- 第三阶段，U2 旧排期观测替代固定间隔，M2 迟到应答显式放行，U043 不再反复遍历 LRU 队列，均随其有效性或隔离性修改提交。预期收益待验证。
- 第四阶段，行为合并。B109、U012、U031、U037、U039、U4、U056、U058、U082、U128、U137、U144、U169、U171、U179、U181、U184、U188、U191、U218、U221。承接方包括 U014、U138。请连同原文件的移除、保留和新增一起审阅。

- 后续第一阶段。U5、U6、U8、C2–4、U002、U009、U011、U015、U020、U032、U035、U042、U045、U047、U049、U051、U052、U061–065、U071、U073–078、U084、U089、U090、U093–095、U097、U100、U101、U102、U106、U108、U109、U113、U122、U133。关联 TimerTestEnv、AtomicFileFaults、KeyedQueueRig；U013 随 AtomicFileFaults 一同复核。U035 去除仅重复执行 testAll 100 次的非 JUnit 临时目录泄漏 main，testAll 保留真实格式和签名正反验证。U045 删除无断言的本地可选语料统计，保留百万有效节点检查并新增迁移验证。
- 后续第二阶段。C1、U008、U024–027、U034、U044、U069、U070、U112。后续第三阶段 U7 由父 JVM 探测子进程锁，U9 版本合批，U083 避免持续自旋。
- 疑点 U122。JsonReader.skipVar 遇输入耗尽返回虚拟闭合符，parseArray0 仍执行 pos++，例如 [1 的 pos 可能变为 3；end/next 可安全读到耗尽。物理游标是否需限定在长度内尚无明确约定，待独立验证，未改生产。

- 后续第一阶段。U135、U143、U145、U146、U149、U155、U158、U162、U168、U173、U176、U185、U190、U192–194、U199、U203、U205、U217。U143 zeroAdditionReturnsAMutableValueAndSelfRemovalClears 分拆 zeroAdditionReturnsAMutableValue 及 selfRemovalClearsIdentitySet，保留两组断言。
- 第二阶段。U147、U159、U170、U201。第三阶段 U210 注入时钟替换固定 1.2 秒等待。第五阶段 U174 按索引逐项删除，U092、U098、U099 降低共享状态、顺序及样例维护成本。

- 后续第一及第二阶段。B106、B111、B120、B121、B126、B129、B131、B140、B142、B145、B147、B159、B166、B170–173。新增 TokenTestServer，真实 RPC 探针通过 PalTestFiles 清理持久编号。B120 原夹具未调用 Timer.initializeOnlineTimer，角色和账号 OfflineHandle 在查找计时器组件时会先异常，用户回调未进入也会触发清理。B129 原对象重启保留内存计数，现换全新实例。两项均属测试缺陷。
- 第三及第五阶段。B113、B116、M8、B123–125、B127、B137、B139、B143、B144、B146、B155、B160–161、B163、B174。B155 三类计时器并行等待真实提交，取消后用真实第四周期事件作边界。B146 真实应答后传回结果，消除每次约100ms等候。预期未测量。
- 第五阶段。U110、U117、U120、U123、U126、U131、U134、U142、U148、U150、U156、U216、U222。新增 LruTestActions，U043、U142 共用轮转。U123 拆出 booleanMapKeysKeepTheirValues、untypedObjectsPreserveMixedValues，U134 拆出 sortedDynamicAmountsRoundTrip、dynamicDataMapRoundTrips，U150 改称 oldAndNewTableHandlesContributeAfterReset，U216 每方法分五形状。U108 复检保留原单字节步长并增加等宽唯一值。全部结论仅静态，待验证。

- 主会话追加分配 Zezex B307/B310，1449、1450、1454–1457。两个 Isolated 类保留单服双客户端共享环境及失败重建，提交后信号取代轮询和固定等待，验证未到期旧会话及离线注册清理、终值和跨事务重复注册，关联 TestRoleTimer.java 中的 RoleTimerChecks。保留 TCP 与 WebSocket、真实 cron 及 endTime。预期省去 B307 两段各 200ms 的固定等待和轮询误差，额外事务/退出成本未测。待运行独立方法和同类整组，关注提交后立即同名重建及异步登录清理。
- 第三轮复核 B155。Timer.fireSimple 用户回调位于事务内，TestBean 普通字段不会随 redo 回滚。改用 context.happenTimes 决定第六次断线，并将 addValue、loseConnection 和对应事件发布置于 whileCommit；下一次回调仍实读连接状态并在事务内取消，主线程检查断线和最终次数。
