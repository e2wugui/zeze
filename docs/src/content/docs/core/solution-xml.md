---
title: "Solution.xml 参考"
sidebar:
  order: 3
---

`solution.xml` 是 Zeze 框架的核心建模文件，用于定义数据结构（**Bean**）、存储表（**Table**）、网络协议（**Protocol**）、远程调用（**Rpc**）以及代码生成目标（**Project**）。框架的代码生成器读取此文件后，自动产出 Java / C++ / TypeScript 等语言的类型定义、序列化和协议处理框架代码。

## solution 根元素

```xml
<solution name="Game" ModuleIdAllowRanges="1-1000">
  ...
</solution>
```

| 属性 | 必填 | 说明 |
|------|------|------|
| **name** | 是 | 解决方案的根命名空间，支持单段名称和用点分隔的多层包名。例如 `name="com.acme.game"` 下的 `Login` 模块生成到 Java 包 `com.acme.game.Login`，目录为 `com/acme/game/Login/`。每段须为合法名称，不能使用保留字 |
| **ModuleIdAllowRanges** | 是 | 模块 ID 的合法范围。支持区间（`1-1000`）和离散值（`100`），支持逗号分隔多段（`1-5,100`）。当系统包含多个 solution 时，各范围不可重叠 |

已有项目更改 `solution.name` 会改变类型全名。请同步更新 XML 中的全名引用和手写代码，并核对按全名自动生成的 Bean TypeId、协议 ID 和表 ID，避免影响已有数据和客户端兼容性。

## import 引入其他文件

通过 `import` 将另一个 solution 文件引入当前文件，引入后可直接使用被引入文件中定义的 Bean。两个 solution 文件可以相互 import。

```xml
<import file="solution.linkd.xml"/>
<import file="../ZezeJava/solution.zeze.xml"/>
```

| 属性 | 必填 | 说明 |
|------|------|------|
| **file** | 是 | 相对当前文件的路径 |

## module 模块

**模块（Module）** 是 Zeze 组织 Bean、Table、Protocol、Rpc 的逻辑单元。模块在生成代码时提供命名空间。模块可以嵌套定义子模块。

```xml
<module name="Login" id="1">
  <bean name="BRole">...</bean>
  <table name="trole" key="long" value="BRole"/>
  <rpc name="CreateRole" argument="BCreateRole" result="BRole" handle="server"/>
</module>
```

| 属性 | 必填 | 说明 |
|------|------|------|
| **name** | 是 | 模块名称，作为生成代码中的类名或命名空间的一部分 |
| **id** | 是 | 模块 ID，在整个系统中必须唯一，且必须在 `ModuleIdAllowRanges` 范围内 |
| **DefaultTransactionLevel** | 否 | 该模块内协议/方法的默认事务级别，可选值：`None`、`Serializable` 等 |
| **UseData** | 否 | 设为 `"true"` 表示使用 Data 层（区分只读和读写数据视图） |

模块内可定义 `bean`、`beankey`、`table`、`protocol`、`rpc`、`enum` 等子元素。

## bean 数据结构

**Bean** 是 Zeze 的核心数据结构定义，对应生成代码中的类。Bean 内通过 `variable` 子元素声明字段。

```xml
<bean name="BRole">
  <variable id="1" name="Id" type="long"/>
  <variable id="2" name="Name" type="string"/>
</bean>
```

### bean 属性

| 属性 | 必填 | 说明 |
|------|------|------|
| **name** | 是 | Bean 名称。建议以 `B` 前缀命名，方便在编辑器中通过前缀提示查找 |
| **version** | 否 | 版本标记字段名，框架将自动维护该字段的版本号 |
| **equals** | 否 | 设为 `"true"` 后生成代码会自动生成 `equals()` 和 `hashCode()` 方法 |
| **interface** | 否 | 指定 Bean 实现的 Java 接口 |
| **UseData** | 否 | `"true"` 启用 Data 层；`"only"` 仅生成 Data 类（不生成可变 Bean） |
| **MappingClass** | 否 | 设为 `"true"` 后生成关系映射类 |
| **kind** | 否 | 特殊存储类型，如 `"rocks"` 表示使用 RocksDB 直接存储 |
| **comment** | 否 | Bean 的注释说明 |

### beankey

**beankey** 与 `bean` 类似，但语义上用于作为表或映射的复合键。它生成的代码支持作为 `key` 使用。

```xml
<beankey name="BFighterId">
  <variable id="1" name="Type" type="int"/>
  <variable id="2" name="InstanceId" type="long"/>
</beankey>
```

`beankey` 的属性与 `bean` 基本一致。`beankey` 可以为空（如 `<beankey name="EmptyKey"/>`），此时用作占位键类型。

Java 的生成键通过静态工厂 `KeyType.readFrom(buffer)` 或 `KeyType.readFromResultSet(parents, resultSet)` 解码。两个工厂都返回新键，表和集合会在读取成功后使用新对象。带标签的二进制字段由 `IByteBuffer` 处理标签后再调用工厂。持久化字段引用生成键并声明 `default` 构造参数时，生成器会为该键生成对应的初始化解码入口。

手写 `externalkey` 实现 `BeanKey`。构造 Bean 和调用 `reset()` 时，字段的 `default` 用作键的构造参数。二进制解码由 `readFrom(buffer)` 完成。字段缺失时，生成代码将只含结束标记 `0` 的空 Bean 体传给工厂，外部键应返回相应的缺失值。迁移原先用 `ZERO` 表示缺失值的手写键时，请让工厂读取空 Bean 体后返回同等值。SQL 解码使用 `readFromResultSet(parents, resultSet)`，不支持关系映射的外部键可以抛出 `UnsupportedOperationException`，例如 `Id128`。

### variable 字段定义

`variable` 是 `bean` / `beankey` 的子元素，定义一个字段。

```xml
<variable id="1" name="Name" type="string"/>
<variable id="2" name="Extra" type="SkillExtra"/>
<variable id="3" name="Items" type="map" key="int" value="BItem"/>
<variable id="4" name="Tags" type="set[long]"/>
```

| 属性 | 必填 | 说明 |
|------|------|------|
| **id** | 是 | 字段编号，在 Bean 内唯一。删除字段后 id 不可复用（除非新字段类型与被删字段兼容） |
| **name** | 是 | 字段名称 |
| **type** | 是 | 字段类型（见下方类型一览） |
| **key** | 条件必填 | 当 type 为 `map` 或 `set` 时需要，指定键类型 |
| **value** | 条件必填 | 当 type 为 `map`、`list`、`set` 时需要，指定值类型 |
| **default** | 否 | 字段默认值 |
| **AllowNegative** | 否 | 设为 `"true"` 允许该字段存储负数（默认整型不允许负数） |
| **transient** | 否 | 设为 `"true"` 表示该字段不参与持久化存储 |
| **javaType** | 否 | Java 平台特化的集合类型名，如 `IntList`、`LongHashMap` 等（详见下方 javaType 一节） |

### dynamic 动态 Bean

在 `solution` 或 `module` 中与 `bean` 并列声明 `dynamic`。多个字段可以按名称复用同一组候选类型。跨模块引用时使用限定名。名称不能是 `dynamic` 或内置类型名（如 `long`、`list`）。Java 包装类还要避开同包的其他生成文件，例如已有 `BItem` 生成的 `BItemReadOnly.java`。

```xml
<dynamic name="SkillExtra">
  <value bean="BSkillAttackExtra:1"/>
  <value bean="Game.Item.BHorseExtra:2"/>
</dynamic>
<bean name="BSkill">
  <variable id="3" name="Extra" type="SkillExtra"/>
  <variable id="4" name="History" type="list[SkillExtra]"/>
  <variable id="5" name="ById" type="map[long,SkillExtra]"/>
</bean>
```

同一个动态类型的候选项要么全部显式编号，要么全部使用 Bean 自身的 typeId。显式编号必须为正且唯一，0 表示空值。不同动态类型可各自使用相同的编号。

Java 生成器会合并同一次运行中写入同一文件的所有项目需求。若多个项目共用动态包装类，请在一次调用中生成这些项目。不同输出目录可以各自只生成所需的 Bean 或 Data。

Java 动态包装类必须使用合法的 Java 类型名，不能以数字开头，也不能使用 `class`、`record`、`var` 等保留名称或注解名 `Nullable`。同一动态类型中，候选 Bean 的全名将点替换为下划线后必须互不相同，否则会生成同名的 `TYPEID_` 常量。项目设置 `BuiltinNG="true"` 时，引用 `Zeze.Builtin` 下的动态类型不会在该项目中重复生成包装类。

需要生成内部类 `Data` 时，动态类型本身也不能命名为 `Data`。只要生成 Java 事务 Bean 包装类，所有显式候选都必须能创建事务 Bean。若候选项声明了 `UseData="only"`，可以改用 `UseData="true"` 同时生成 Bean 和 Data，或将该动态类型仅用于 Data。

#### 扩展具名动态类型

定义方用 `extensible="true"` 允许其他模块添加候选。可扩展类型使用 Bean 自身的 typeId。固定编号（如 `BWeapon:1`）请使用封闭的动态类型。

```xml
<dynamic name="TimerCustomData" extensible="true">
  <value bean="BOfflineRoleCustom"/>
  <value bean="BOfflineAccountCustom"/>
</dynamic>
```

应用导入框架的 `solution.zeze.xml` 后，在项目引用的业务模块内声明扩展。`ref` 指向具名动态类型，候选的短名在扩展所在模块解析。

```xml
<extend ref="Zeze.Builtin.Timer.TimerCustomData">
  <value bean="BActivityTimerData"/>
</extend>
```

可扩展字段只生成通用访问接口。以 Timer 为例，用 `timer.getCustomData().setBean(data)` 写入，用 `timer.getCustomData().getBean()` 读取。只读接口提供 `getCustomDataReadOnly()`。只有封闭类型生成逐候选的访问器和编号常量。

Java 元数据位于 `Zeze.Metadata` 包。生成的 `Schema` 声明描述类型，`SchemaAssembler` 从已注册的持久化表装配结构，`SchemaSnapshot` 保存某一时刻的不可变结构。项目不再生成 `demo.Schemas` 一类的汇总类。升级时请重新生成并编译框架、组件与应用，移除手动构造项目 `Schemas` 的代码。

Java 在生成的 Bean、BeanKey、动态包装类、参与检查的持久化表、模块和组件中提供 `public static final SCHEMA`。模块通过 `Schema.module().extend(TimerCustomData.SCHEMA, BTimerPayload.SCHEMA).build()` 构造不可变的 `ModuleDef`。局部声明可用 `include` 组合，声明本身不会改变类型关系。

由部署入口一次性组合所有应用和组件。以下示例包含两个应用、Provider 使用的 SafeBatch 组件和手写候选。手写候选需提供 `public static final Schema.BeanDef SCHEMA`。

```java
Schema.builder()
    .modules(AppA.moduleClasses())
    .modules(AppB.moduleClasses())
    .include(SafeBatch.SCHEMA)
    .extend(TimerCustomData.SCHEMA, MyPayload.SCHEMA)
    .build();
```

旧的应用、装配器和 Registry 注册调用都应移到入口。通常在创建 App 前链接。手工装配可传入 `app.getModules().values()`，此时构造、注册和初始化阶段只能使用静态候选。独立编解码和无 Application 的客户端也遵循同一规则。默认有数据库的应用会安装 Queue，其表包含开放 Dynamic，即使没有扩展也需要在启动前执行 `Schema.builder().build()`。

同一 Builder 内的重复声明会去重。全部校验成功后逐个安装候选索引，校验失败可以修正重试。需要跨多个动态类型使用扩展的调用方应等到 `build()` 成功返回。定义名称和 typeId 冲突分别在本次链接和各应用的装配范围内检查。并发、重入或再次构建会报错。应用停止不会注销类型。共享父加载器中定义的 `Zeze.Metadata.Schema` 的应用也共享类型。需要不同版本时使用独立进程，或隔离包括框架在内的类加载器。

`TimerCustomData.SCHEMA` 的运行时查找和 V4 装配使用相同的候选索引。每个应用仅从已注册持久化表遍历可达定义。跨进程共享持久化表时，各入口也应组合一致的候选集合。离线检查可调用 `SchemaCompatibility.checkAndMerge(previous, current, allowReuse)`，返回值的 `snapshot()` 包含已删除字段及缺席表的历史依赖，输入保持不变。

删除 XML 的 `preserveUnknown` 属性。原来显式设置为 `false` 的开放类型也会保留未知值。Java 的 Bean 和 Data 在完整二进制读取或整体替换时保留未知编号和原始内容，支持复制、互转和原样编码。用 `isUnknown()` 和 `getTypeId()` 判断状态。访问未知内容会抛出 `UnknownDynamicTypeException`，不能主动写入未知编号或 `RawBean`。无法解释的增量编辑需要重新加载完整值。封闭类型拒绝未知编号。JSON 和 SQL 的 JSON 字段不能透明转发未知二进制内容，遇到未知类型会失败。此二进制保留约定仅适用于 Java 普通事务 Bean 及其 Data。C++、TypeScript、Python 和 confcs 读取未声明的非零编号时会报错，调用方应保留原始消息，升级后再读取。

Queue 和 LinkedMap 在返回或移除元素前校验载荷。Rank 不允许未知载荷参与比较和截断。Timer 装载时保留未知任务和索引，继续处理同节点的其他任务。具备相应扩展的实例下次装载时再处理这些任务。在线定时器遇到未知本地数据时暂停本次调度，不循环重试。

应用和组件都从已注册的持久化表出发收集 Schema。内存表、`noSchema="true"`、RocksRaft 表和未提供描述的手写表不进入普通数据库检查。只声明扩展不会启用组件表。

#### 装配、读取与升级

离线工具也在入口完成一次全局链接。下面的 `previous` 是从数据库读取的历史快照，首次运行时传入 `null`。

```java
var assembler = new SchemaAssembler();
var current = assembler.assemble(zeze.getTables().values());
var result = SchemaCompatibility.checkAndMerge(previous, current, allowReuse);
var bytes = SchemaCodecV4.encode(result.snapshot());
var restored = SchemaCodecV4.decode(bytes);
var table = RelationalSchema.build(current, previous, mapping, tableName);
```

应用在启动前注册表。`Application` 持有默认数据库锁，`SchemaManager` 在开表前预检并备份。已注册的持久化表在实际注册库中备份，内存表跳过备份。DDL 成功后再合并历史并发布。发布结果可包含当前应用没有打开的表。`result.changed()` 表示合并后的完整内容是否与数据库记录不同。内容相同会跳过写入，CAS 冲突时重新读取、校验和合并。

框架开表时用 `getSchemaSnapshot()` 读取当前装配，用 `getStoredSchema()` 读取最近一次预检或发布时读到的历史结构。两者都可能为 `null`。已移除旧别名 `getSchemas()`。

检查主键兼容性时，框架会追踪表主键、容器键和嵌套字段。历史表暂时缺席时，其仍在使用的键也受保护。仍承担键角色的类型不能删除字段或改变 BeanKey 标记。仅作为普通值使用的 BeanKey 遵循值字段的兼容规则。

动态开表请调用 `zeze.openDynamicTable(...)`。每个 `SchemaAssembler.Assembly` 保留独立的定义索引和快照缓存，动态开表和首次装配使用相同的全局候选。同一运行时若有开表操作正在进行，并发或重入的 `openTable` 会抛出 `IllegalStateException`。开表回调收到本次增量，回调成功后才安装它。之前取得的快照始终保持原样，需要新表时请重新取得快照。

#### 手写结构迁移

`Application.setSchemas` 已收为包内测试入口。旧工程升级时请重新生成代码，移除应用中的 `setSchemas` 调用。手写持久化表需声明静态 `SCHEMA`，在启动前注册表。验证移除扩展的升级时，请启动独立 JVM，以新声明读取旧库或保存的 V4 快照。

离线装配可用 `SchemaSnapshot.Builder` 构造手写定义，再传给 `new SchemaAssembler(manual)`。字段、Bean、表和所有索引均只读。用 `snapshot.toBuilder()` 追加定义不会改变原快照。

```java
var amount = new SchemaSnapshot.Field(1, "amount", "long");
var manual = new SchemaSnapshot.Builder()
        .addBean(new SchemaSnapshot.Bean("Value", false, amount))
        .addTable(new SchemaSnapshot.Table("items", "long", "Value"))
        .build();
var value = manual.beans().get("Value");
var type = value.fields().get(1).typeName();
```

`SchemaSnapshot`、`Table`、`Bean` 和 `Field` 都是 Java record。请重新编译使用旧接口的项目。构造器复制索引，拒绝与表名、Bean 名或字段 ID 不一致的键。可用 `equals()` 比较完整内容，索引遍历顺序不属于公开契约。

| 原调用 | 迁移方式 |
| --- | --- |
| `SchemaRuntime` | `assembleRuntime(...)` 返回 `SchemaAssembler.Assembly`，请更新显式类型并重新编译调用方 |
| `DynamicRegistry`、`Payload.REGISTRY` | 重新生成 Java 包装类，改用 `Schema.DynamicDef` 和 `Payload.SCHEMA`。手写子类请将 `registry()` 覆写改为 `schema()`，返回类型为 `Schema.DynamicDef` |
| `SchemaSnapshot.Variable`、`addVariable` | 构造 `SchemaSnapshot.Field`，传入 Bean 构造器 |
| `snapshot.tables`、`snapshot.beans`、`getAppVersion()` | `snapshot.tables()`、`snapshot.beans()`、`snapshot.appVersion()` |
| `getVariables()`、`getDeletedVars()` | 读取 `bean.fields()`、`bean.deletedFields()`。动态映射键为 `Long`，例如 `field.dynamicBeans().get(7L)` |
| `snapshot.encode(bb)`、`snapshot.decode(bb)` | `SchemaCodecV4.encode(snapshot)` 返回新缓冲区，`SchemaCodecV4.decode(bb)` 读取一条完整记录并返回新快照 |
| `snapshot.newRelationalTable(mapping, name, previous)` | `RelationalSchema.build(snapshot, previous, mapping, name)`，通过 `current` 和 `currentKeyColumns` 读取列和主键 |

V4 存储键 `zeze.Schemas.V4.<serverId>` 和二进制布局保持不变。新写入按表名、Bean 名、字段 ID 和有符号 wireId 的自然顺序编码。旧记录可使用任意顺序，缺失的应用版本按 0 读取。

关系映射的列和表类型移至 `RelationalSchema.Column` 和 `RelationalSchema.RelationalTable`。列按 `RelationalSchema.COLUMN_ORDER` 排序。遍历 `table.change` 时，每项都是 `RelationalSchema.ColumnChange`，通过 `previous()` 和 `current()` 读取旧列和新列。原先的 `column.change` 已移除。运行时使用 `RelationalSchema.build(snapshot, previous, table)`。

V4 解码会拒绝重复的表名、Bean 名、字段 ID 和同一字段的动态候选编号。已删除字段和活动字段不能占用同一个 ID。手写定义用 Builder 的 `addTable` 和 `addBean` 注册，字段在 Bean 构造时传入。重复注册会保留原定义并抛出异常。

缺席表的历史结构及其可达依赖保留在 V4 发布快照内，不参与当前运行时注册。恢复表时仍会检查旧候选。已经丢失的映射无法自动恢复。动态打开有描述的表（包括 HTTP 会话表及通过生成模板创建的 `TableDynamic`）会按实际表名先检查，再开表、执行 DDL 并发布。手写模板未提供静态 `SCHEMA` 时，由调用方保证兼容。

Redirect 使用抽象 `Bean` 或 `Data` 参数时可分别提供 `protected static final Zeze.Metadata.Schema.DynamicDef beanRegistry` / `dataRegistry`，指向具名动态包装类的 `SCHEMA`。

#### 迁移已有字段

生成器不再接受匿名声明。旧的三个工厂回调已移除。将已落库和可能写入的 Bean 全部列在具名定义或扩展中。保留原字段 ID、候选 Bean 和编号映射，尤其不要给原本使用全局 typeId 的候选项重新编号。合并定义前应确认编号映射相同。

`bean` 和 `dynamic` 不再接受 `base` 属性。原先自动收集的每个候选都要显式列出。原来依赖 Bean 继承的字段需要改用组合或直接声明，注意为同一 Bean 的字段分配唯一编号。旧 confcs 继承编码包含单独的父类字段段落，不能靠删除属性直接迁移。若存在这类历史数据，应先用旧模型读取，再按新模型转换并写回。

具名类型沿用原有的 dynamic 编码和 Schema 类型名，存储中不会增加包装类型的编号。Java 普通事务 Bean 的动态包装类改为独立类，例如 `SkillExtra`。若同时生成 Data，对应类型为 `SkillExtra.Data`。显式引用旧内部类和编号常量的代码需要更新并重新编译。

## 支持的类型一览

variable 的 `type` 属性支持以下类型：

### 基本类型

| type | Java 类型 | C# 类型 | Lua 类型 | TypeScript 类型 |
|------|-----------|---------|----------|----------------|
| `bool` | `boolean` | `bool` | `boolean` | `boolean` |
| `byte` | `byte` | `byte` | `number(int64)` | `number` |
| `short` | `short` | `short` | `number(int64)` | `number` |
| `int` | `int` | `int` | `number(int64)` | `number` |
| `long` | `long` | `long` | `number(int64)` | `bigint` |
| `float` | `float` | `float` | `number(double)` | `number` |
| `double` | `double` | `double` | `number(double)` | `number` |
| `string` | `String` | `string` | `string` | `string` |
| `binary` | `Zeze.Net.Binary` | `Zeze.Net.Binary` | `string` | `Uint8Array` |

### 集合类型（跨语言映射）

| type | Java | C# | Lua | TypeScript |
|------|------|----|-----|------------|
| `map` | `CollMap2<Bean>`, `CollMap1<Integer>` | `PMap2<Bean>`, `PMap1<int>` | `table` | `Map` |
| `list` | `CollList2<Bean>`, `CollList1<Integer>` | `PList2<Bean>`, `PList1<int>` | `table` | `Array` |
| `set` | `CollSet1<Integer>` | `PSet1<int>` | `table` | `Set` |
| `dynamic` | `DynamicBean` | `DynamicBean` | `table` | `DynamicBean` |

### 数学向量类型

| type | Java 类型 | 说明 |
|------|-----------|------|
| `vector2` | `Zeze.Serialize.Vector2` | 二维浮点向量 (x, y) |
| `vector2int` | `Zeze.Serialize.Vector2Int` | 二维整数向量 (x, y) |
| `vector3` | `Zeze.Serialize.Vector3` | 三维浮点向量 (x, y, z) |
| `vector3int` | `Zeze.Serialize.Vector3Int` | 三维整数向量 (x, y, z) |
| `vector4` | `Zeze.Serialize.Vector4` | 四维浮点向量 (x, y, z, w) |
| `quaternion` | `Zeze.Serialize.Quaternion` | 四元数 (x, y, z, w) |

### 集合类型

| type | Java 类型 | 说明 |
|------|-----------|------|
| `list` | `CollList1` / `CollList2` | 有序列表。使用 `value` 属性指定元素类型 |
| `map` | `CollMap1` / `CollMap2` | 键值映射。使用 `key` 和 `value` 属性 |
| `set` | `CollSet1` | 无序集合。使用 `value` 属性指定元素类型 |
| `array` | 原生数组 | 固定类型数组。如 `type="array[float]"` |
| `gtable` | `GTable` | 通用表格（稀疏二维表）。如 `type="gtable[int, int, Bean1]"` |

集合类型支持方括号简写语法：

```xml
<variable id="1" name="Roles" type="set[long]"/>
<variable id="2" name="Attrs" type="map[int,float]"/>
<variable id="3" name="Names" type="list[string]"/>
```

### 引用类型

| type | 说明 |
|------|------|
| Bean 名称 | 引用另一个 Bean，如 `type="BRole"` |
| 具名 dynamic 类型 | 动态 Bean，运行时多态。参见 [dynamic 动态 Bean](#dynamic-动态-bean) |
| beankey 名称 | 引用一个 beankey 作为字段类型，如 `type="BFighterId"` |

### JSON 类型

通过 `value` 属性标记 JSON 语义：

```xml
<variable id="44" name="jsonObject" type="string" value="JSON_OBJECT"/>
<variable id="45" name="jsonArray" type="string" value="JSON_ARRAY"/>
```

Java 的 `getJsonObject_JSON_OBJECT()` 和 `getJsonArray_JSON_ARRAY()` 返回当前保存点的可写对象，修改随事务自动提交。只需要文本时，使用普通字符串 getter，如 `getJsonObject()`。

空字符串会初始化为空对象或空数组。顶层 JSON 文本 `"null"` 无法提供可写对象，重新生成 Bean 后，可写 getter 会在写入事务日志前抛出 `IllegalArgumentException`。对象字段或数组元素仍可为 `null`。

子事务第一次通过可写 getter 访问父保存点暂存的 JSON 时会复制对象，后续访问复用当前副本。子事务回滚会丢弃副本，成功则把修改合并给父事务。

**进入或退出嵌套事务后，重新通过 Bean 获取 JSON。** 不要跨保存点传递或继续修改已取得的对象、数组及其子对象。直接修改外层引用会绕过保存点隔离，子事务成功后外层旧引用也可能失效。

### javaType 集合特化

对于 Java 平台，可通过 `javaType` 属性指定更高效的集合实现：

```xml
<variable id="30" name="list30" type="list[int]"     javaType="IntList"/>
<variable id="38" name="set38"  type="set[int]"       javaType="IntHashSet"/>
<variable id="40" name="map40"  type="map[int,int]"   javaType="IntHashMap"/>
<variable id="41" name="map41"  type="map[long,BSimple]" javaType="LongHashMap"/>
```

常用 javaType 值包括：`IntList`、`LongList`、`FloatList`、`Vector2List`、`Vector3List`、`Vector4List`、`Vector2IntList`、`Vector3IntList`、`IntHashSet`、`LongHashSet`、`IntHashMap`、`LongHashMap`。

## enum 枚举

`enum` 可定义在 `bean`、`rpc`、`module` 内部，用于定义常量或错误码。生成代码会产生对应的常量字段。

```xml
<!-- 在 bean 内定义 -->
<bean name="BValue">
  <enum name="Enum1" value="4" comment="枚举的注释"/>
  <variable id="1" name="State" type="int"/>
</bean>

<!-- 在 rpc 内定义错误码 -->
<rpc name="Auth" argument="BAuth" handle="server">
  <enum name="Success" value="0"/>
  <enum name="Error" value="1"/>
</rpc>

<!-- 在 module 内定义独立错误码 -->
<module name="Equip" id="7">
  <enum name="ResultCodeCannotEquip" value="1"/>
  <enum name="ResultCodeItemNotFound" value="2"/>
  <enum name="ResultCodeBagIsFull" value="3"/>
</module>
```

| 属性 | 必填 | 说明 |
|------|------|------|
| **name** | 是 | 枚举常量名称 |
| **value** | 是 | 枚举值（整数） |
| **comment** | 否 | 注释说明 |

## table 存储表

**Table** 定义 Key-Value 持久化存储表，是 Zeze 事务操作的核心载体。详见 → [transaction](./transaction)。

```xml
<table name="trole" key="long" value="BRole"/>
<table name="taccount" key="string" value="BAccount"/>
<table name="tbufs" key="long" value="BBufs"/>
```

| 属性 | 必填 | 说明 |
|------|------|------|
| **name** | 是 | 表名。建议以 `t` 前缀命名 |
| **key** | 是 | 键类型。可以是基本类型（`long`、`int`、`string`、`binary`）或 beankey 名称 |
| **value** | 是 | 值类型。必须是一个 Bean 名称 |
| **memory** | 否 | 设为 `"true"` 表示纯内存表，不持久化到数据库。默认 `"false"` |
| **autokey** | 否 | 设为 `"true"` 启用自动键生成；设为 `"random"` 启用随机键生成 |
| **RelationalMapping** | 否 | 设为 `"true"` 启用关系映射，生成额外的映射类，支持按 Bean 字段建索引 |
| **suffix** | 否 | 表名后缀模板，支持运行时变量替换。如 `"@AppMainVersion"` 或 `"@ServerId"` |
| **gen** | 否 | 指定在哪个 project 中生成此表的代码（配合 project 的 `GenTables` 使用） |
| **kind** | 否 | 特殊存储类型，如 `"rocks"` |
| **noSchema** | 否 | 设为 `"true"` 表示不使用 Schema 校验 |
| **comment** | 否 | 注释说明 |

### suffix 示例

```xml
<!-- Zeze.Builtin.Game.Online 是多实例模块，非零主版本号追加在实例后缀之后 -->
<table name="tOnline" suffix="@AppMainVersion" key="long" value="BOnline"/>
<!-- 表名在运行时展开为 tTestSchemas__{ServerId} -->
<table name="tTestSchemas" suffix="@ServerId" key="long" value="BTestSchemas"/>
```

## rpc 远程调用

**Rpc** 定义请求-响应式的远程过程调用。详见 → [arch](/architecture/arch)。

```xml
<rpc name="CreateRole" argument="BCreateRole" result="BRole" handle="server"/>
<rpc name="AreYouFight" handle="client"/>
<rpc name="Acquire" argument="BAcquireParam" result="BReduceParam"
     base="Zeze.Raft.RaftRpc" handle="server"/>
```

| 属性 | 必填 | 说明 |
|------|------|------|
| **name** | 是 | Rpc 名称 |
| **argument** | 否 | 请求参数 Bean。可省略（无参数） |
| **result** | 否 | 响应结果 Bean。可省略（无返回值） |
| **handle** | 是 | 处理方。可选值见下方 handle 说明 |
| **base** | 否 | 指定基类，如 `"Zeze.Raft.RaftRpc"` |
| **TransactionLevel** | 否 | 覆盖模块默认的事务级别。如 `"None"`、`"Serializable"` |
| **NoProcedure** | 否 | 设为 `"true"` 表示此 Rpc 不自动包装事务，由实现代码自行控制 |
| **CriticalLevel** | 否 | 关键级别，用于过载保护。数值越大越关键（0-3） |
| **UseData** | 否 | 设为 `"true"` 使用 Data 层 |
| **comment** | 否 | 注释说明 |

Rpc 的 result Bean 中，如果包含名为 `resultCode` 且类型为 `long` 的字段，该字段会被框架特殊处理，用于表示远程执行结果（0 为正常）。

## protocol 协议

**Protocol** 定义单向的网络协议消息。

```xml
<protocol name="SChanged" argument="BBufChanged" handle="client"/>
<protocol name="CEnterWorld" handle="server"/>
<protocol name="CEnterWorldDone" argument="BEnterWorldDone" handle="server"/>
```

| 属性 | 必填 | 说明 |
|------|------|------|
| **name** | 是 | 协议名称。建议以 `C`（Client 发往 Server）或 `S`（Server 发往 Client）前缀命名 |
| **argument** | 否 | 协议参数 Bean。可省略（无参数体） |
| **handle** | 是 | 处理方。见下方 handle 说明 |
| **TransactionLevel** | 否 | 覆盖模块默认的事务级别 |
| **NoProcedure** | 否 | 设为 `"true"` 不自动包装事务 |
| **CriticalLevel** | 否 | 关键级别，用于过载保护 |
| **UseData** | 否 | 设为 `"true"` 使用 Data 层 |
| **comment** | 否 | 注释说明 |

### handle 处理方

`handle` 属性标识协议/Rpc 的处理方，支持以下标签，可逗号分隔组合使用：

| 标签 | 说明 |
|------|------|
| `server` | 服务端处理 |
| `client` | 客户端处理 |
| `serverscript` | 服务端脚本处理 |
| `clientscript` | 客户端脚本处理 |

```xml
<protocol name="Protocol4" argument="BValue" handle="server,clientscript" CriticalLevel="0"/>
```

## project 项目

**Project** 定义一个代码生成目标，通常对应一个进程。一个 solution 可以有多个 project。

```xml
<project name="server" GenDir="server/Gen" SrcDir="server/src"
         platform="java" GenTables="">
  <service name="Server" handle="server" base="Zeze.Arch.ProviderService">
    <module ref="Login"/>
    <module ref="Equip"/>
  </service>
</project>
```

| 属性 | 必填 | 说明 |
|------|------|------|
| **name** | 是 | 项目名称 |
| **GenDir** | 否 | 生成代码的输出目录。默认为当前目录 |
| **SrcDir** | 否 | 源代码目录 |
| **platform** | 否 | 目标平台。可选值：`java`、`cs`、`cxx`、`ts` |
| **GenTables** | 否 | 指定生成哪些 Table。为空时生成未配置 `gen` 属性的表。逗号分隔多个表名 |
| **MappingClass** | 否 | 设为 `"true"` 生成关系映射类 |
| **ClientScript** | 否 | 设为 `"true"` 表示客户端脚本项目 |

典型项目划分：一个 `server` 项目负责服务端逻辑，一个 `client` 或 `cxx` / `ts` 项目负责客户端。

## service 服务

**Service** 定义网络服务，负责管理连接、注册协议、派发协议处理。详见 → [arch](/architecture/arch)。

```xml
<service name="Server" handle="server" base="Zeze.Arch.ProviderService">
  <module ref="Login"/>
  <module ref="Equip"/>
</service>

<service name="ServerDirect" handle="server,client"
         base="Zeze.Arch.ProviderDirectService">
</service>
```

| 属性 | 必填 | 说明 |
|------|------|------|
| **name** | 是 | 服务名称 |
| **handle** | 是 | 处理方标签，与 protocol/rpc 的 handle 对应。只有匹配的协议才会被注册到此服务 |
| **base** | 否 | 生成代码的基类全限定名 |

`service` 内通过 `<module ref="..."/>` 引用模块。被引用模块中 handle 匹配的 protocol 和 rpc 会自动注册到该服务中。

## external 外部 Bean 引用

当需要在 solution 中引用未在当前文件中定义的、由 Java 代码直接编写的 Bean 时，使用 `external` 声明。

```xml
<external bean="Zeze.Arch.Beans.BSend"/>
<external bean="Zeze.Services.ServiceManager.BServiceInfo"/>
<externalkey beankey="Zeze.Util.Id128"/>
```

| 元素 | 属性 | 说明 |
|------|------|------|
| `external` | `bean` | 声明一个外部 Bean 的全限定名 |
| `externalkey` | `beankey` | 声明一个外部 BeanKey 的全限定名 |

## servlet HTTP 服务

在模块内定义 HTTP 服务端点。

```xml
<module name="web" id="4">
  <servlet name="hellocount"/>
</module>
```

```xml
<servlet name="Index" TransactionLevel="None"/>
<servlet name="PutRecord" TransactionLevel="Serializable"/>
```

| 属性 | 必填 | 说明 |
|------|------|------|
| **name** | 是 | Servlet 名称，同时作为 URL 路径 |
| **TransactionLevel** | 否 | 事务级别 |

## ModuleStartOrder 模块启动顺序

在 `project` 内可通过 `ModuleStartOrder` 控制模块的启动顺序。

```xml
<project name="server" GenDir="server/Gen" platform="java">
  <ModuleStartOrder>
    <!-- 在此按顺序列出模块名，未列出的模块按默认顺序启动 -->
  </ModuleStartOrder>
  <service name="Server" handle="server">
    <module ref="Login"/>
  </service>
</project>
```

### Java 应用生命周期与旧工程迁移

Java 生成器在 Gen 目录生成 `AbstractApp.java`。已有的 `App.java` 会保留，升级时需要手动迁移。先重新生成并纳入新的基类，再让手写的 `App` 继承 `AbstractApp`，移除旧生成区和重复的模块、服务字段。框架基类 `AppBase` 负责启动和逆序清理。

```java
public static App create(Config config) throws Exception {
    return new App(config);
}

private App(Config config) throws Exception {
    super(config);
    // 在此创建 Provider 并完成自定义字段赋值。
    wireModules();
}

@Override
protected void onStart() throws Exception {
    startModules();
    startService();
}
```

- 生成的构造函数创建 Zeze、服务和强类型模块字段。模块构造时可保存 App，跨模块访问放在初始化阶段。在手写构造函数末尾调用一次 `wireModules()`。它先登记全部模块并绑定 Redirect，再全量调用 `Register()`，最后全量调用 `Initialize(app)`。此时可以查找兄弟模块，但它们未必已初始化。装配失败后应丢弃实例。
- 生成的 `new Application(projectName, config, this)` 在构造时确定归属。直接调用其 `start()` 或 `stop()` 会转交所属 App。独立使用时保留两参数构造。删除旧的 `Application.initialize(app)` 调用。每个 Application 最多在启动前附着一次 ProviderApp，有数据库时同时创建 Timer 和 SafeBatch。
- 构造、注册、初始化均不持有需要释放的资源。把启动逻辑移入 `onStart()`，框架会先启动 Application。自定义组件用 `startComponent(component::start, component::stop)`，停止动作先登记，须支持部分启动。构造期间的 `onStop` 只用于取消 Future 等逻辑通知。
- 直接使用数据库时，在构造后调用 `db.start()`，成功后用 `try (db) { ... }` 管理 DirectOperates、事务或开表操作。启动失败时数据库会自行释放已取得的资源。应用管理的数据库由 Application 统一启动和关闭。
- `ModuleStartOrder` 中的模块先启动，其余按定义顺序启动。启动失败和正常停机均逆序执行清理，保留首个错误，其余错误可通过 `getSuppressed()` 查看。多服环境可在逐台停止前统一调用 `stopBeforeModules()`，每个应用只通知一次。
- 用 `App.create(config)`、`app.start()`、`app.stop()` 替换旧的构造和 Start、Stop 调用。重复启动已运行实例和重复停止都安全。停止或启动失败后必须创建新实例。多实例业务始终使用模块所属的 App。创建多个应用时，用 `try (var first = App.create(c1); var second = App.create(c2))` 确保第二个应用构造失败时也能关闭第一个。
- 单例入口使用 `AppBase.Singleton<App>` 实现 `startInstance`、`getInstance` 和 `stopInstance`。启动成功后发布，直接调用实例的 `stop()` 或 `close()` 也会撤销发布。无参 `startInstance()` 幂等复用运行中实例；带参入口使用 `startFresh`，若实例已运行则抛出 `IllegalStateException`，避免静默忽略新参数。并发 `start` 与 `stop` 串行等待停机完成，不会返回正在关闭的实例。JVM 退出时由 Application 的关闭钩子调用所属应用的 `stop()`。
- 新项目包含 Servlet 时，生成器在 `App` 中生成 `httpServer` 字段并覆写 `getHttpServer()`，提供可编译的处理方法占位实现，使用前应补齐业务逻辑。默认监听回环地址的临时端口，用 `-Dzeze.http.port=8080` 指定固定端口。启动与回滚直接通过 `startComponent(() -> httpServer.start(host, port).sync(), httpServer::close)` 完成，`HttpServer` 自身托管可选的 `Netty` 线程组。
- Zezex 客户端通过 `ClientGame.App.create(ClientGame.App.Transport.TCP)` 或传入 `WEBSOCKET` 选择连接方式，再调用无参 `start()`，地址由登录队列下发。Linkd 使用 `-WebSocketPort` 设置监听端口，默认由系统分配。滚动升级时先升级 LoginQueue 和客户端，老客户端仍需固定端口为 TCP 端口加 10000。离线生成 Redirect 时可直接传入 App.class 和 moduleClasses()。

## 跨模块引用

Bean、Table 的 key/value 属性支持跨模块引用，使用完全限定名：

```xml
<!-- 引用其他模块的 Bean -->
<variable id="14" name="bean12" type="demo.Module2.BValue"/>
<variable id="11" name="map11" type="map" key="long" value="demo.Module2.BValue"/>

<!-- 引用顶级 Bean（不属于任何 module） -->
<variable id="9" name="list9" type="list" value="demo.Bean1"/>
```

格式为 `解决方案名.模块名.Bean名`（跨模块）或 `解决方案名.Bean名`（顶级 Bean）。同一模块内可直接使用 Bean 名称。

## 完整示例

以下展示一个典型 solution.xml 的骨架结构：

```xml
<?xml version="1.0" encoding="utf-8"?>
<solution name="Game" ModuleIdAllowRanges="1-1000">
  <!-- 引入其他 solution -->
  <import file="solution.linkd.xml"/>

  <!-- 模块定义 -->
  <module name="Login" id="1">
    <!-- 枚举 -->
    <enum name="ResultCodeDuplicateName" value="1"/>

    <!-- 数据结构 -->
    <bean name="BRole">
      <variable id="1" name="Id" type="long"/>
      <variable id="2" name="Name" type="string"/>
    </bean>

    <!-- 存储表 -->
    <table name="trole" key="long" value="BRole"/>

    <!-- 远程调用 -->
    <rpc name="CreateRole" argument="BCreateRole" result="BRole" handle="server"/>

    <!-- 协议 -->
    <protocol name="SRoleList" argument="BRoles" handle="client"/>
  </module>

  <!-- 项目与服务 -->
  <project name="server" GenDir="server/Gen" SrcDir="server/src" platform="java">
    <service name="Server" handle="server" base="Zeze.Arch.ProviderService">
      <module ref="Login"/>
    </service>
  </project>
</solution>
```

### Java 网络服务配置与实例

同一份 `Config` 可以创建多个服务。XML 的 `Acceptor`、`Connector` 和 `Websocket` 节点保持原有格式。代码配置使用端点定义，每个服务在构造时各自创建运行实例。

```java
var config = new Config();
var definition = new ServiceConf();
definition.addAcceptor(new AcceptorConf(0, "127.0.0.1"));
config.getServiceConfMap().put("Example", definition);
var service = new Service("Example", config);
try {
    service.start();
    int port = service.getOneAcceptorAddress().getValue();
} finally {
    service.stop();
}
```

- `service.getConfig()` 返回声明。服务创建后，通过 `service.getSocketOptions()` 和 `service.getHandshakeOptions()` 访问实例的有效选项。共享期间不要修改原始配置。
- 预设连接使用 `definition.addConnector(new ConnectorConf(host, port, true))`。自定义 `ConnectorConf.create()` 每次应返回未绑定的新实例。XML 的 `Class` 扩展仍使用接收 `Element` 的构造函数。
- 动态连接使用 `service.addConnector(connector)`。服务已启动时由调用方启动新连接，移除时负责停止它。查找和遍历使用 `service.findConnector(...)` 和 `service.forEachConnector(...)`。
- 预设 WebSocket 使用 `definition.addWebsocket(new WebsocketConf("/ws"))`，在启动前调用 `service.forEachWebsocket(ws -> ws.setHttpServer(httpServer))`。
