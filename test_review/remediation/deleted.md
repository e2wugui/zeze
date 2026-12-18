# 删除与候选去向

以下按原始建议和新增发现列出，含承接方。条数不代表移除的方法数。运行验证均未执行。

- 22 B011 `Benchmark.BenchTaskOneByOne.testCondSignalLost` · DELETED。删除注释方法。testCondSignalLost 全体语句在注释内。无动作和契约，无需承接。风险为无执行损失。
- 380 D3 `Zeze.Misc.TestThreading.TestComputeIfPresent` · DELETED。删除 JDK 容器及许可示例。无 Zeze 锁或容器路径。无项目契约，TestThreading.testSemaphore 单独保护远端容量。风险为无 JDK 示例。
- 384 D2 `Zeze.Misc.TestTreeMap.testDescTail` · DELETED。移除纯 JDK 示例。只比较 TreeMap 视图文本，无项目调用。无项目契约，TestWalkPage.testWalkPageDesc_2 另验逆序分页。风险为失去示例。
- 721 X257 `Zeze.Services.TestTidCacheFutureTcpSelfHeal.testTcpPoisonSelfHeal` · DELETED。撤销单轮重复。同一初始 NoSendAgent 首次分配失败并重建 future。TestTidCacheFutureTcpSelfHeal.testTcpPoisonSelfHealRepeatable 首轮及后两轮均核异常、替换与缓存身份。风险为旧方法过滤名失效。
- 848 T049 `Zeze.Transaction.TestDatabaseCopyIfByteBuffer.testFastPathUnaffected` · DELETED。删除同形满数组检查。同为完整堆数组且三个字节，原仅验内容。TestDatabaseBufferWindows.completeAccessibleArrayKeepsTheSharingContract 验独立快照与共享身份。风险为常量不同，无值分支。
- 861 T053 `Zeze.Transaction.TestDatabaseTikv.testRawScan` · DELETED。移除禁用的纯 SDK 扫描打印。未建数据且空库也通过，无 Zeze 路径。无项目契约无需承接，TestDatabaseTikv.testTxn 另验有数据的事务扫描。风险为失去手工原生扫描示例，不计 fast 提速。
- 862 T053 `Zeze.Transaction.TestDatabaseTikv.testTxnScan` · DELETED。移除禁用的纯 SDK 扫描打印。未建数据且空库也通过，无 Zeze 路径。无项目契约无需承接，TestDatabaseTikv.testTxn 另验有数据的事务扫描。风险为失去手工原生扫描示例，不计 fast 提速。
- 907 T073 `Zeze.Transaction.TestGTableBeanDimensionRejected.testBeanKeyDimensionsStillLegal` · DELETED。删除重复合法构造。相同 Key、AutoKey、BValue 和 Integer 两组合法构造。TestMetaFactoryBeanRejected.testGTableBeanKeyDimensionsNotIntercepted 构造两表并读写，两维拒绝负例保留。风险为接收方先查工厂，非冷启动承诺。
- 919 T082 `Zeze.Transaction.TestGTableJsonFactoryInit.testPartialInitStateMustNotBreakParse` · DELETED。删除无效半初始化反射。当前 final 字段使方法直接返回，反射还会污染共享工厂。TestGTableJsonFactoryInit.testFieldsAreFinalLockingInSafePublication 及 testConcurrentFirstParseGTable1、testConcurrentFirstParseGTable2。风险为改回惰性初始化须重设确定性交错。
- 942 T104 `Zeze.Transaction.TestLock.testRwlock` · DELETED。移除 JDK 读锁示例。读锁一次加解锁无 Zeze 调用且无断言。无项目契约无需承接，TestLock.testEqualTableKeysShareLock 另守锁池。风险为仅失去 JDK 示例。
- 962 T117 `Zeze.Transaction.TestMemorySize.testMemoryRollback` · MERGED。保留无预读缺键行。原矩阵 8L 已预读，不能直接替代 9L。TestMemorySize.testMemoryCache 先删除 9L 后直接 getOrAdd，核回滚码 1 和大小不变。风险为冷行失败会阻断后续矩阵。
- 1259 U091 `Zeze.Util.TestJson.testF` · DELETED。移除重复入口及 main 调用。相同 reader 输入、ArrayList 类型及五元素判据。TestJson.testE 保留正负无穷、NaN、十六进制 long 和负值。风险为仅少一次相同读取，无跨次状态判据。
