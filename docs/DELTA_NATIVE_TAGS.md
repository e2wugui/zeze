# ZezeJava 增量原生 Tag 协议

相对 `598d1e6c4`，复合增量已切换到原生 BEAN。发送端按字段顺序向最终 ByteBuffer 写入，接收端由目标类型驱动，从 IByteBuffer 单遍回放。不增加 wireType、日志注册表、临时长度帧、预编码或接收端日志树。String、Binary、Decimal 数据本身仍用 BYTES。

## 已决定的 Bean 编码契约

标准 Tag 编码是 [Zeze.Transaction.Bean](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/Bean.java) 的基本契约，生成和手写实现承担相同责任。按 BEAN 写出的完整值必须遵守[生成器的字段编码规则](../Gen/Gen/java/Encode.cs)，包括字段号、载荷类型、继承分隔符和结束符。嵌套值递归遵守各自声明的类型，例如 [DynamicBean](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/DynamicBean.java) 按 DYNAMIC 写出类型号和 Bean。自定义二进制内容可放入显式的 Binary 字段。增量协议不为非标准实现增加标记接口或专用兜底帧。

验收手写实现时，在完整值后追加一个已知字段。从同一起点分别调用目标类型的 decode 和通用的 SkipUnknownField(BEAN)，两条路径都必须恰好停在该字段之前，并能读出其值。另检查解码后的业务值，覆盖默认值、非默认值、边界值和嵌套值。只测零值可能漏掉裸整数编码，因为单字节 0 也表示空 Bean。该契约由实现和测试落实，Java 方法签名本身无法保证。

## 编码与回放边界

[Changes.Record](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/Changes.java) 以单字节状态开头。Remove（`00`）无载荷，Put（`01`）后接完整值，Edit（`02`）后直接写根增量，不写根日志数量。空 Edit 为 `02 00`，其中第二个字节是根增量结束符。字段 1 修改为整数 7 的 Edit 为 `02 10 07 00`。每次回放消费一条记录。

[BeanChange.encodeChild](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/Collections/BeanChange.java) 按字段号递增写子项原生 Tag，然后直接调用子项 encode。原来的每层缓冲区分配和 WriteBytes 复制均已移除。多业务字段的排序、事务日志收集和监听器视图仍保留。

[Bean.applyDelta](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/Bean.java) 拒绝零字段号差值和累加溢出。生成的 applyDeltaField 将复合字段交给 `child.applyDelta(tag, bb)` 校验 BEAN 类型，再就地回放。未知业务字段通过 [IByteBuffer.SkipUnknownField](../ZezeJava/ZezeJava/src/main/java/Zeze/Serialize/IByteBuffer.java) 递归跳过，保留 `MAX_SKIP_UNKNOWN_FIELD_DEPTH = 100`。LIST 带元素类型和数量，MAP 带键值类型和数量，DYNAMIC 为有符号 long 和 BEAN。扩展字段号、LIST 长度和 MAP 数量在窄化为 int 前检查溢出。

已识别的复合增量内，操作字段按固定编号递增。非法操作、重复字段、类型不匹配、缺少结束符、越界、缺键或动态类型分歧都会中止回放。解码失败时目标可能已部分修改，应丢弃副本。无独立长度边界，传输层仍须保证消息完整性。若每个缓冲区有且仅有一条记录，还应检查消费后是否为空。

## 复合增量布局

沿用 [ByteBuffer.WriteTag、WriteListType、WriteMapType](../ZezeJava/ZezeJava/src/main/java/Zeze/Serialize/ByteBuffer.java)。下表的复合字段统一写成 BEAN，数字为内部字段 ID，末尾写 0。空集合段可省略。T、K、V 使用实际值的原生类型，完整动态值用 DYNAMIC，动态编辑日志自身用下表的 BEAN。表中链接指向现有操作语义。

| 类型与实现 | 内部字段 |
| --- | --- |
| [CollOne](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/Collections/LogOne.java) | 1 完整 BEAN 替换，2 增量 BEAN 编辑。两者互斥，空操作仅写结束符 |
| [DynamicBean](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/LogDynamic.java) | 1 DYNAMIC 含新 specialTypeId 和完整值，2 DYNAMIC 含预期 specialTypeId 和子增量。互斥，空操作同上 |
| [List1](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/Collections/List1Change.java)、[List2](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/Collections/List2Change.java) | 1 清空，2 有序结构操作，3 按最终下标原位编辑（仅 List2） |
| [Set1](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/Collections/SetDeltaCodec.java) | 1 新增、2 删除，均为 `LIST<T>` |
| [Map1、SortedMap1、Map2、SortedMap2](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/Collections/MapDeltaCodec.java) | 1 删除 `LIST<K>`，2 新增或替换 `MAP<K,V>`，3 原位编辑 `MAP<K,BEAN>`。仅 Map2 和 SortedMap2 接受字段 3 |
| GTable | 外层复用 Map2。行的 [BeanMap1](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/GTable/BeanMap1.java) 和 [BeanMap2](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/GTable/BeanMap2.java) 通过手写的 `applyDeltaField` 回放内层 Map。即使单元格是动态值，完整行的类型仍然是 BEAN |

[标量日志](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/Logs) 和 [ApplyDelta](../Gen/Gen/java/ApplyDelta.cs) 的标量分支无需改变。bool、byte、short、int、long 用 INTEGER，float、double 和各向量沿用各自类型，Quaternion 用 VECTOR4，BeanKey 用 BEAN。String、Binary 和按字符串写入的 Decimal 用 BYTES。集合元素可参考 [SerializeHelper.CodecFuncs](../ZezeJava/ZezeJava/src/main/java/Zeze/Serialize/SerializeHelper.java)。索引和删除数量作为 INTEGER 应按有符号整数写入，不能照搬裸 `WriteUInt`。显式写出 0 索引和操作所需的默认值，避免与缺失字段混淆。

集合事务状态使用 `*TxnLog`，采集变更时使用 `Tracked*TxnLog`，Bean 元素或值使用 `TrackedBean*TxnLog`。监听器接收 `List1Change`、`Map2Change` 等变更日志。列表通过 `getOperations()` 返回原始 `ListOp` 序列，批量合并只发生在编码时。

## ListDelta 定稿

List1 与 List2 由 [ListDeltaCodec](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/Collections/ListDeltaCodec.java) 统一编码和回放。操作字段号与监听器的 `ListOp` 操作码分别定义。两个 BEAN 都是逻辑结构，编码时直接写入目标 ByteBuffer，无需创建 Operation 对象。字段编号固定，Tag 差值沿用常规压缩规则。省略未使用的字段，按编号升序编码，每个 BEAN 以 0 结束。

```text
ListDelta<T> (BEAN)
    1  clear        INTEGER (bool)
    2  operations   LIST<Operation<T>>
    3  changed      MAP<INTEGER, BEAN>  仅 List2

Operation<T> (BEAN)
    1  addIndex     INTEGER
    2  modifyIndex  INTEGER
    3  removeIndex  INTEGER
    4  value        T
    5  values       LIST<T>
    6  count        INTEGER
```

[TrackedListTxnLog.clear 和 merge](../ZezeJava/ZezeJava/src/main/java/Zeze/Transaction/Collections/TrackedListTxnLog.java) 已清除 CLEAR 之前的操作，故可将开头的 CLEAR 提取为 clear=true。接收端依次执行清空、结构操作和原位编辑。changed 的键是结构操作完成后的最终下标，值是对应元素的增量。完整动态元素用 DYNAMIC，动态编辑用 BEAN。

每个 Operation 必须恰有一个索引字段。下表列出全部合法组合，不另写操作码。

| 操作 | 字段编号 | 编码时可合并的相邻操作 |
| --- | --- | --- |
| 插入 | 1 + 4 | 下标依次加一时用 1 + 5，按顺序插入 |
| 替换 | 2 + 4 | 下标依次加一时用 2 + 5，按顺序替换 |
| 删除 | 3 | 下标相同时用 3 + 6，在同一位置连续删除 |

保持现有 ListOp、Savepoint 和 ChangeListener 视图。仅编码时合并相邻同类操作，禁止跨操作重排。预扫操作码和下标得到合并后的 LIST 元素数，再顺序写入，值只编码一次。接收端单遍回放。索引为 0、值为默认值也必须显式编码。校验字段类型、互斥和必填组合、非空批量值、正删除数和下标范围。未知业务字段可整体跳过，已识别的增量内遇到未知操作应中止回放。

### 设计阶段的手工字节流实验

JDK 21 手工构造根 Bean 的字段 1，字节数包含该字段的 Tag 和根结束符。ADD 从空列表连续插入整数 7，MODIFY 在下标 0、2、4 等位置写 7，EDIT 在连续下标编辑 Bean 的字段 1 为 7。差值方案以 Tag 差值表示操作，仅用于对比。

| 样例 | 基线 BYTES | 差值双 Tag | 定稿 |
| --- | ---: | ---: | ---: |
| CLEAR | 5 | 5 | 5 |
| ADD 1 次 | 7 | 7 | 10 |
| ADD 64 次 | 197 | 72 | 75 |
| ADD 1000 次 | 3878 | 1009 | 1012 |
| 零散 MODIFY 1 次 | 7 | 7 | 10 |
| 零散 MODIFY 64 次 | 197 | 291 | 358 |
| 零散 MODIFY 1000 次 | 3942 | 4971 | 5975 |
| List2 EDIT 1 次 | 9 | 9 | 10 |
| List2 EDIT 64 次 | 262 | 387 | 262 |
| List2 EDIT 1000 次 | 4879 | 6939 | 4943 |

10 组样例 × 3 种格式 × 2 种缓冲区，共 60 次未知字段跳过检查通过。定稿保留固定字段语义和独立 changed，接受零散操作的空间开销。实际运行库的验证见下节。

## 运行库实测

用 JDK 21.0.13 分别编译基线和新实现。临时 Java 探针构造相同的发送端日志，调用真实 BeanChange.encode 和目标 Bean.applyDelta。根字段号为 1，整数值为 7，Map 键为 1，动态类型号为 1。List 的 ADD 从空列表追加，零散 MODIFY 的下标为 0、2、4 等。复用预分配的 32 KiB 缓冲区，字节数含根字段 Tag 和结束符，不含 Changes.Record 头。回放复用目标，ADD 的计时含清空列表。

每版用 3 个独立 JVM（堆 512 MiB），交替运行。每个场景分别预热 15 轮、测量 7 轮，取轮次中位数再取 JVM 间中位数。分配量由 ThreadMXBean 获取当前线程分配字节数。各列均为基线 → 新版，每次操作对应整条增量。

| 场景 | 线格式 B | 编码 ns | 编码分配 B | 回放 ns | 回放分配 B |
| --- | ---: | ---: | ---: | ---: | ---: |
| 单个标量 | 3 → 3 | 10.4 → 9.7 | 0 → 0 | 11.9 → 10.1 | 0 → 0 |
| List ADD 1 | 7 → 10 | 56.2 → 38.2 | 56 → 0 | 63.5 → 72.0 | 104 → 104 |
| List MODIFY 1 | 7 → 10 | 50.9 → 32.3 | 56 → 0 | 33.1 → 39.8 | 24 → 24 |
| List 连续 ADD 1000 | 3878 → 1012 | 14543 → 6266 | 8344 → 0 | 78425 → 61200 | 287640 → 287640 |
| List 零散 MODIFY 1000 | 3942 → 5975 | 14101 → 21184 | 8344 → 0 | 23722 → 28741 | 24000 → 24000 |
| List2 原位 EDIT 1000 | 4879 → 4943 | 24494 → 33046 | 16552 → 0 | 14826 → 18528 | 0 → 0 |
| Map2 原位编辑 | 10 → 10 | 67.1 → 48.4 | 56 → 0 | 32.5 → 35.3 | 0 → 0 |
| Map2 → List2 → Map2 → Bean | 23 → 24 | 198.4 → 141.2 | 216 → 0 | 72.1 → 87.1 | 0 → 0 |
| DynamicBean 编辑 | 8 → 8 | 42.3 → 30.6 | 56 → 0 | 24.0 → 25.9 | 0 → 0 |

这些单字段样例在预热后未测到新版编码分配。真实事务中的日志构建、多字段排序、缓冲区扩容和传输不在测量范围。零散修改的体积和耗时上升，List2 大量原位编辑也有耗时回退。微测受 JIT 和负载影响，不能据此推断应用吞吐。

### 正确性验证

- [原生边界测试](../ZezeJava/ZezeJavaTest/src/Zeze/Transaction/TestNativeDeltaBoundaries.java) 在 ByteBuffer 和 NioByteBuffer 上分别走已知解码与通用跳过，检查后续哨兵、手写键、继承、动态 GTable 行和多层嵌套编辑。
- [真实事务差分](../ZezeJava/ZezeJavaTest/src/Zeze/Transaction/TestCollectionChangeCapture.java) 用固定种子执行 64 轮混合操作，监听器编码 Changes.Record，在提交前副本上调用 table.applyChange，与提交后快照比较。另有 Savepoint、等价键、缺失目标、类型和数量校验等定向用例。
- 首次完整 Fast 共 2789 项，1 项暴露 List2 在越界编辑前过早发布清空结果。修复后保留原持久化向量直到列表增量读完，原位编辑仍不保证回滚。JDK 21 定向复测 35 类 158 项全部通过，含原失败用例。未复跑完整 Fast。

## 早期原型实验（非定稿布局）

使用仓库已有编译类，在临时 Java 程序中分别按基线源码和早期原型手工写入字节流。未调用完整事务收集链。每个候选结构放进字段 20（BEAN），随后写字段 21（INTEGER，值 777）和结束符。分别用 [ByteBuffer](../ZezeJava/ZezeJava/src/main/java/Zeze/Serialize/ByteBuffer.java) 和 [NioByteBuffer](../ZezeJava/ZezeJava/src/main/java/Zeze/Serialize/NioByteBuffer.java) 读取首个 tag 和扩展字段号，调用原有 SkipUnknownField，核对结束位置、字段 21、值、结束符和剩余长度。19 组输入 × 两种实现共 38 次通过。输入覆盖空操作、CollOne 和 Dynamic 的两种操作、带浮点列表和动态值的混合结构、嵌套编辑、逐项及连续批量插入。另测纯 BEAN 嵌套，深度 100 通过，101 抛异常。

以下为根 Bean 增量字节数，含根结束符，排除测试包裹、哨兵和 Changes.Record 头。每层业务字段号均为 1。

| 样例 | 基线 BYTES 帧 | 原生逐项 | 原生连续批量 |
| --- | ---: | ---: | ---: |
| Map2 编辑键 1 → List2 编辑下标 0 → Map2 编辑键 1 → 叶子 INTEGER 置 7 | 23 | 24 | 不适用 |
| List1 依次 ADD 1 个整数 | 7 | 12 | 13 |
| 同上 64 个 | 197 | 454 | 77 |
| 同上 128 个 | 390 | 966 | 141 |
| 同上 1000 个 | 3878 | 7943 | 1014 |

List1 样例从空表开始，索引依次为 0 至 n−1，值均为 7。逐项格式每项显式写 3 个 tag 和结束符。批量变体把这一段编码为一个操作，字段 1 是 ADD，2 是起始下标，3 是 LIST<INTEGER>，接收方依次插入。定稿改用索引字段和参数字段组合表达批量操作。仅当相邻 ADD 的下标依次加一时才能直接合并，不可重排相同下标的插入或跨过其他操作。发送端需要提前知道批次数量，定稿选择编码时预扫操作列表。无需预编码值或回填字节长度。

三层样例中，原生每层需要外部 BEAN tag、编辑字段 MAP tag、键值类型、条目数、键或下标、结束符及父 Bean 结束符，共 7 字节。叶子 3 字节，合计 24。基线两个 Map 层各 7 字节，List 层 6 字节，叶子 3 字节。对更深的同类编辑链，测试外层 BEAN 算一层，每次编辑再进入操作 BEAN、MAP、值 BEAN，最后是 INTEGER，深度为 3n + 2。实测 32 层编辑可跳过，33 层超限。实际限制取决于从哪个未知字段开始跳过。

以上早期原型数据只反映手工字节流大小和跳过结果。原型中逐项操作的独立操作码已弃用。

## 取舍与迁移

- 新增业务字段可按类型跳过。与旧版的按长度跳过相比，递归跳过成本取决于内容和嵌套深度。增加新操作时须协调读写版本。
- [手写动态值](../ZezeJava/ZezeJavaTest/src/Zeze/Transaction/TestGTable2Dynamic.java) 旧实现只写一个 long，非零时无法按 BEAN 跳过。相关测试值和 BeanKey 已改为标准 Tag。独立的 Raft 消息、集合独立编解码等使用各自协议，不应作为裸 BEAN 字段载荷。
- **本次增量线格式不兼容**。按[迁移指南 §3.3](MIGRATION.md) 更新运行库和生成器，重新生成代码并同步切换两端。旧记录由旧端排空，或用完整快照及对应位置重新建立副本。无旧外帧双读分支。标准完整 Bean 编码保持不变。未验证其他语言的增量互通。
