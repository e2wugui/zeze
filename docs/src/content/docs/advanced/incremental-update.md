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

### 前向兼容与帧边界

增量线格式复用 Zeze 原生 `WriteTag(varId, wireType)` + `0` 结束标记：

- 标量与 `BeanKey` 直接使用原生 wire type；
- 容器、嵌套 `CollOne`、`DynamicBean` 增量使用 `BYTES` 长度前缀帧编码；
- 接收端遇到未知字段号时按 wire type（或 `BYTES` 帧长度）自动跳过，旧版接收端可安全忽略新版发送端新增的字段。

### 手写 Bean

手写 `Bean` 子类若需支持增量回放，只需覆写 `applyDeltaField(int varId, int tag, IByteBuffer bb)`，
对自身字段按 `varId` 读取并在默认分支委托给 `super.applyDeltaField(varId, tag, bb)`：

```java
@Override
protected boolean applyDeltaField(int varId, int tag, IByteBuffer bb) {
    switch (varId) {
    case 1 -> count = bb.ReadInt(tag);
    case 2 -> order.applyFramedDelta(tag, bb); // DynamicBean / CollOne / 容器字段
    default -> {
        return super.applyDeltaField(varId, tag, bb);
    }
    }
    return true;
}
```

对于手写 `DynamicField`，直接声明字段号与类型映射函数即可：

```java
private static final DynamicField ORDER = DynamicField.declare(
        1, Host::getSpecialTypeId, Host::createBean);
```

初始数据、消息顺序、重试去重以及副本落库的事务边界由接收端管理。
