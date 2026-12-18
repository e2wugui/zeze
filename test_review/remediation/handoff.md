# 历史工作交接（阶段快照）

以下为执行期间的分工与历史状态。最终归属及范围以 tracker.csv、report.md 为准。

用户后续指令要求每阶段提交，进一步明确已经混合的修改不必刻意拆出第一阶段。主会话统一管理暂存和提交。六阶段为有效性、确定性隔离、性能、删除合并、简化、分层规范。禁测试、禁 Gradle、禁重采基线，所有结果待验证。禁止修改生产、配置、生成物、AGENTS。起点 270b61182，既有改动 publish/Gen.exe、storage_review.md、test_review 原始目录不得暂存。仅手写测试与 test_review/remediation 本次材料。已读 ZezeJava 规则、十份总报告和索引。原 action_items、investigate、consolidation 逐行加载并比对。原始报告未跟踪，不能用原目录重建脚本。

## 互斥范围

- 0 主会话，Arch（从 1 交接）、Game、Misc、Benchmark、GameSim、Temp、Infinite、Zeze 顶层、harness。其余各组按 tracker.owner。公共基建只由主会话修改。
- 1 network，2 storage，3 util 并行。各自独占 N.tsv 和 N-phases.md，主会话用 assemble.py 汇总。行号从 1 起不含表头。每批复查 git diff、未跟踪文件和调用点。尚未完成全部主审。不得将分组结论等同运行验证。
- 初期 1 组阶段一 604 599 645–647 557 694 699–702 709–711 717 385 与 SmRaftTestCluster。二 391 393 394 1451。三 479–482 697 698 704 705 和新增 TestServiceManagerRaftAgentSessionName。四 419–421 526–527 592–594 633–636 721 和 TestRpcSendAdmission。五 398 517–520 529 530。
- 初期 2 组阶段一 TestByteBuffer、TestFlushFailureDiagnosticsKeepCause、TestListenerCollectionFailureAfterApply、TestSafeBatch、TestGlobalAgentSetActiveTimeNoDaemon、TestJsonVar、TestSortedMap、TestTableNest、Dbh2/TestRocksDb、TestProcedure、TestProcedureRedo、TestGTable、TestCheckpointModeTable、TestClearTableCacheTimers。二 TestStopCommitGate、TestStopGateBeforeGlobalAgentStop、TestDaemonShutdownKeepsUnregistered、TestMemoryEmptyValueReplace、TestMemoryDbStaticLock 及 FastServerIds、TestApplicationInUseOwnership、TestAlwaysReleaseLockWhenRedo。三 TestAchillesHeelDaemonReleaseRange。四 MERGED/DELETED 及 TestDatabaseBufferWindows、TestLateEndMoveSettleGuard、TestLinkedMap、TestQueue。
- 初期 3 组 3.tsv 至 1198 有效性，1200–1203 死锁隔离含新增 TestMonitorDeadlockDetection。第四阶段见合并删除总表。
- 主会话阶段一优先 D1、D4、D5、D8、B273、B263、Z1、B010、B011、B027 及各基准假绿。二 TestRankLocale 新类与 TestRankWeekKey、TestRankCacheEvict、TestBag、TestMemoryTable、TestBigInt。三 LoadBase、GameOnlineSendRpcCleanup、BenchDbh2FullTransaction。四删除合并需核 54 条及额外承接。五 B311/B312、B064、B028 等。六 A1、A2 及准入文档。混合文件按主因并保持可独立检出。

## 复核边界与进度

0 组已登记所有原始建议，其他组随时以 assemble.py 更新。首轮独立 Desktop Thread 01a28a22-b837-73a2-b032-9de74a3fcba1 只读，覆盖至 395 个已跟踪、7 个新增文件的快照。独立首轮检查所有 91 条合并、11 条删除和关键问题，未逐行深审全部文件。主会话负责重要改动、删并证明、跨组静态检查与增量，避免重复普通抽查。
新增项维护 additional.tsv，使用 NEW- 前缀，原始分母固定 1457。未运行任何测试或编译，收益待测。

主会话接手 D9、T128、T129、T145、T158、T162、T168、T170、T173、T186–188，含新增 TestJdbcSetInUseRace。组内 1、2、3 继续独占其余文件。独立审核 Thread 已启动第二轮，按最新增量读取反馈。
