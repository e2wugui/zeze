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

Java 接收端使用与发送端对应的表和 Bean 定义。开始接收前，调用
`Zeze.History.Helper.registerTableLogs(table)` 注册日志解码工厂。对于运行时注册的动态 Bean，
还要按应用的动态类型注册方式注册该类型，并调用 `Helper.registerRuntimeBeanLogs(List.of(beanClass))`。

用表名找到对应的表后，解码记录并应用到接收端副本。

```java
var key = table.decodeKey(ByteBuffer.Wrap(keyBytes));
var record = new Changes.Record(table);
record.decode(ByteBuffer.Wrap(payloadBytes));
var previous = loadDetachedCopy(key);
var updated = record.apply(previous);
if (updated == null)
    delete(key);
else
    save(key, updated);
```

Put 返回解码后的完整值，Remove 返回 null，Edit 在传入的非托管 Bean 上应用字段和集合日志。
Edit 需要该键应用变更前的值。记录必须成功解码后才能应用。
初始数据、消息顺序、重试去重以及副本落库的事务边界由接收端管理。
