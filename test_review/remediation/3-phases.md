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
