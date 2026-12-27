---
title: "通过监听器增量更新"
sidebar:
  order: 5
---

在发送端为需要同步的表注册 ChangeListener。应在表接收业务事务之前完成注册。回调收到记录的键和
本次变更，可以在回调内完成编码，然后把字节交给应用的传输队列。

```java
table.getChangeListenerMap().addListener((key, record) -> {
    var payload = ByteBuffer.Allocate();
    record.encode(payload);
    enqueue(table.getName(), table.encodeKey(key).Copy(), payload.Copy());
});
```

Java 接收端使用与发送端对应的表和 Bean 定义，**无需任何日志工厂注册**。增量流由目标表与目标 Bean
的 Schema 驱动，直接流式回放到目标副本上。

对于运行时额外加入的动态 Bean，只需保持应用自身的类型映射注册即可（例如 `Online.register(Order.class)`），
无需再单独注册日志解码器。

用表名找到对应的表后，直接调用 `table.applyChange(previous, bb)`（或通用入口
`Changes.Record.apply(table, previous, bb)`）把变更流式应用到接收端副本：

```java
var key = table.decodeKey(ByteBuffer.Wrap(keyBytes));
var previous = loadDetachedCopy(key);
var updated = table.applyChange(previous, ByteBuffer.Wrap(payloadBytes));
if (updated == null)
    delete(key);
else
    save(key, updated);
```

`Put` 返回解码后的完整值，`Remove` 返回 `null`，`Edit` 在传入的非托管 Bean（`previous`）上原地流式应用字段与集合增量并返回该实例。
`Edit` 要求传入变更前的非托管副本；如果流式回放中途抛错，目标对象可能处于部分修改状态，调用方应丢弃该副本而不要继续复用。

### 线格式和升级

**收发两端须同步升级 Java 运行库并重新生成代码。** 复合增量与旧的 BYTES 外帧格式不兼容。
切换前用旧端消费完存量记录，或从同一位置的完整快照重建副本，再接入新流。完整 Bean 序列化及
Changes.Record 的 Remove、Put、Edit 语义保持不变。

记录状态固定占一个字节。Remove（`00`）无载荷，Put（`01`）后接完整值，Edit（`02`）后直接写根增量。原先的根日志数量已删除，空 Edit 只写 `02 00`。含根日志数量的旧增量流不能与新流混用。

发送端按字段号递增直接向目标缓冲区写原生 Tag 和载荷，以 0 结束。标量和 BeanKey 采用各自的原生类型，
String、Binary、Decimal 仍使用 BYTES。集合、CollOne、DynamicBean 的增量统一为 BEAN。
完整动态值使用 DYNAMIC。动态编辑携带预期类型号，目标类型不一致时抛出异常。

- 遇到未知**业务字段**，接收端用 SkipUnknownField 递归跳过整个值，仍受 100 层深度上限约束。
- 遇到已知字段中的未知**操作**、非法类型或缺失的编辑目标，接收端停止回放。应丢弃本次副本并重新同步。
- List 先执行 clear 和有序结构操作，再按最终下标编辑元素。相邻的连续插入、连续替换和同下标删除只在线上合并，
  监听器仍能看到原始操作。四种 Map 都先删除（字段 1），再新增或替换（字段 2）。仅 Map2 和 SortedMap2 支持最后按键原位编辑（字段 3）。
- 每条消息的边界由传输层管理。若一个缓冲区只承载一条记录，可在保存副本前检查是否已读完。

### 手写 Bean

用作 Java 事务集合 `PMap2`、`PSortedMap2` 或 `GTable2` 的值时，继承
`Zeze.Transaction.Collections.MapValueBean`。集合在挂接时绑定定位键，用于把字段增量归到对应条目。
业务代码可通过 `value.mapKey()` 读取它。临时映射借用受管值时，该键仍属于原映射。
删除或替换条目后旧值仍保留定位键，判断成员身份时应检查 `map.get(key) == value`。

生成和手写的 Bean、BeanKey 承担相同的完整值编码责任。用 BEAN 表示的值必须按字段号递增写
Tag 和对应载荷，派生类以字节 1 分隔父类内容，最终写 0。自定义字节应放进 Binary 字段。
测试时在值后写一个已知哨兵字段，分别用 decode（键用 readFrom）和 SkipUnknownField(BEAN)
读取，验证两条路径都能紧接着读到哨兵。覆盖非零值、整数边界和嵌套值。

手写 `Bean` 子类若需支持增量回放，只需覆写 `applyDeltaField(int varId, int tag, IByteBuffer bb)`，
对自身字段按 `varId` 读取并在默认分支委托给 `super.applyDeltaField(varId, tag, bb)`：

```java
@Override
protected boolean applyDeltaField(int varId, int tag, IByteBuffer bb) {
    switch (varId) {
    case 1 -> count = bb.ReadInt(tag);
    case 2 -> order.applyDelta(tag, bb); // DynamicBean / CollOne / 容器字段
    default -> {
        return super.applyDeltaField(varId, tag, bb);
    }
    }
    return true;
}
```

对于手写动态字段，直接继承 `DynamicBean` 定义具体子类，声明字段号与类型映射即可：

```java
public static final class DynamicBean_order extends DynamicBean {
    public DynamicBean_order() { super(1); }
    private DynamicBean_order(Bean value) { super(1, value); }
    @Override public long toTypeId(Bean b) { return Host.getSpecialTypeId(b); }
    @Override public @Nullable Bean toBean(long id) { return Host.createBean(id); }
    @Override protected DynamicBean_order createCopy(Bean value) { return new DynamicBean_order(value); }
}
```

`Host.getSpecialTypeId` 在读取和编码时也会执行，必须是稳定、无副作用的类型映射。对非空类型，工厂按编号创建的实际 Bean 应能映回同一编号。替换日志按新值计算编号，编辑日志按被编辑的原对象计算编号。接收端在应用编辑前校验目标类型。

初始数据、消息顺序、重试去重以及副本落库的事务边界由接收端管理。
