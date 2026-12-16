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
`Zeze.Transaction.LogRegistry.registerTables(app)` 注册现有表的日志解码工厂。
也可以用 `LogRegistry.registerTables(tables)` 注册一批表，或用
`LogRegistry.registerTable(table)` 注册单表。后开的动态表需要单独注册。
应等注册成功后再放行对应的增量消息。

生成的表和 Bean 已声明静态依赖及动态字段允许的类型。对于运行时额外加入的动态 Bean，
还要注册应用的类型映射和该类型的日志依赖。例如，使用 Online 的应用可以这样注册。

```java
Online.register(Order.class);
LogRegistry.register(Order::registerLogs);
```

只有 Class 时可以使用 `LogRegistry.register(r -> r.includeBean(beanClass))`。
多个类型可在同一批次注册，例如 `LogRegistry.register(r -> classes.forEach(r::includeBean))`。
如果 `CollOne` 声明的是继承生成类的子类，请用这个入口传入子类的 Class。
直接引用继承的静态方法只会注册父类。

手写 Bean 在 `registerLogs` 中分别注册动态字段和该字段允许的 Bean 类型。
例如，`Host` 的动态字段只允许 `Order`，并使用 `Host` 提供的两个类型映射方法。

```java
private static final DynamicField ORDER = DynamicField.declare(
        Host.class, TYPEID, 1, Host::getSpecialTypeId, Host::createBean);

public static void registerLogs(LogRegistration batch) {
    if (!batch.enter(Host.class))
        return;
    batch.register(ORDER);
    Order.registerLogs(batch);
}
```

先调用 `enter` 可以避免循环依赖。只有运行时 Class 时，在同一批次调用 `batch.includeBean(beanClass)`。
子类新增日志依赖时，在 `enter` 成功后调用父类的 `registerLogs(batch)`，再注册自己的依赖。
`enter` 已登记当前类的 `LogOneMeta`，普通 Bean 字段只需调用该字段类型的 `registerLogs(batch)`。
普通集合用 `batch.register(meta)` 注册。动态集合的解码器由所属字段绑定，不能将其 Meta 注册为全局工厂。

手写 Bean 有自定义日志时，在 `registerLogs` 中调用 `batch.register(MyLog.TYPE_ID, "MyLog", MyLog::decode)`。
这样当其他依赖发生冲突时，该解码器也不会发布。需要独立注册时，在外层调用
`LogRegistry.register(r -> r.register(MyLog.TYPE_ID, "MyLog", MyLog::decode))`。
同号同名的日志保留第一个解码器，同号异名会抛出异常。

BeanKey 字段按整值回放。生成代码会注册直接字段的 `BeanKeyMeta`，
表键、集合元素和嵌套键无需另行注册。手写 Bean 如果写入 `LogBeanKey<Key>`，
在该 Bean 的 `registerLogs` 中调用 `batch.register(BeanKeyMeta.get(Key.class))`。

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
