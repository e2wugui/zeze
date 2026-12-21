# ZezeJava

Zeze 的 Java 实现:基于一致性缓存的分布式事务应用框架。框架的概念与设计见[主仓库 README](../README.md)与[文档站](https://e2wugui.github.io/zeze/),本文只介绍 ZezeJava 的使用。

## 目录

| 目录 | 说明 |
|---|---|
| `ZezeJava` | 框架本体(artifact: `com.zezeno:zeze-java`) |
| [`../projects/Dbh2`](../projects/Dbh2) | 可选的分布式数据库模块 `:Dbh2`，包含客户端、服务端和协议 |
| `TestSupport` | 两个测试模块共用的标签、serverId 登记和组网工具 |
| `ZezeJavaTest` | 测试与使用示例(`src/demo` 是完整的 App 示例) |
| `ZezexJava` | client / linkd / server 三进程示例工程 |
| `../projects/ZokerManager` | 日志查询与服务分发管理平台(独立构建,composite 消费本工程源码;含 LogService/Log4jQuery/LogAgent 日志服务栈与 Zoker/ZokerAgent/ZokerImpl 服务分发栈,自有 solution.zoker.xml 生成) |
| `test` | 手工测试场景脚本(bat) |
| `scripts/cue` | 监控配置 |

## 环境要求

- **JDK 21**(gradle toolchain,编译与测试均使用)
- Gradle 无需单独安装(用自带 `gradlew.bat`)
- 代码生成器 `Gen.exe` 仓库已带(根目录 `publish/Gen.exe`)

## 在自己的项目中使用

```xml
<!-- 版本以 https://mvnrepository.com/artifact/com.zezeno/zeze-java 为准 -->
<dependency>
    <groupId>com.zezeno</groupId>
    <artifactId>zeze-java</artifactId>
    <version>1.6.3</version>
</dependency>
```

新项目建议直接从官方模板开始:<https://gitee.com/dwing/zezeboot>

要使用自己编译的版本:在 `ZezeJava/`(框架模块,即 pom.xml 所在目录)运行 `mvn install -Dgpg.skip=true` 安装到本地 maven 仓库,然后依赖 `com.zezeno:zeze-java:1.7.0-SNAPSHOT`。

## 快速上手

使用 Zeze 的流程:**在 `solution.xml` 里定义数据 → `Gen.exe` 生成访问代码 → 在事务过程中读写数据**。内存与数据库的同步、并发控制、回滚重试都由框架完成。

**1. 定义数据**(`solution.xml`):

```xml
<solution name="demo" ModuleIdAllowRanges="1-100">
    <module name="Module1" id="1">
        <bean name="BValue">
            <variable id="1" name="Name"  type="string"/>
            <variable id="2" name="Money" type="long"/>
        </bean>
        <table name="tValue" key="long" value="BValue"/>
    </module>
</solution>
```

**2. 生成代码**:在该目录运行 `Gen.exe solution.xml`,生成 bean、table 访问与协议处理代码(建议挂到自己项目的构建流程里)。

**3. 启动并执行事务**:对 Zeze 数据的所有读写都必须放在事务过程中——异常自动回滚,冲突自动重试:

```java
var config = Zeze.Config.load("zeze.xml");
var zeze = new Zeze.Application("demo", config);
zeze.start();

long result = zeze.newProcedure(() -> {
    var v = demo_Module1.getTValue().getOrAdd(1L);
    v.setMoney(v.getMoney() + 100);
    return Zeze.Transaction.Procedure.Success; // 返回 0 表示成功,非 0 自动回滚
}, "AddMoney").call();
```

**4. 配置**(`zeze.xml`):数据库(`DatabaseType` 支持 Memory / RocksDB / MySql / PostgreSQL / SqlServer / MongoDB / Tikv)、GlobalCacheManager 地址、表缓存容量等;各项含义见 `ZezeJava/zeze.xml` 内的注释。

完整示例(含网络服务、模块绑定、多进程组网)见 `ZezeJavaTest/src/demo` 与 `ZezexJava`。

## 构建

在本目录(`ZezeJava/`)下:

```bat
gradlew.bat build              :: 构建所有模块
gradlew.bat :ZezeJava:copyJar  :: 把框架 jar 及依赖同步到 ZezeJava/lib
gradlew.bat :Dbh2:copyJar      :: 把 Dbh2、框架和运行时依赖同步到 ../projects/Dbh2/lib
```

使用 `DatabaseType="Dbh2"` 的应用在本构建内添加 `runtimeOnly project(':Dbh2')`。源码直接使用 Dbh2 类时改用 `implementation project(':Dbh2')`。详见 [Dbh2 接入说明](../docs/src/content/docs/database/dbh2.md)。

## 运行测试

在 `ZezeJava` 目录下运行以下命令。日常开发用 `test`，提交前用 `allFastTest` 一次覆盖两个自包含子集。Gradle 的 `check` 和 `build` 保留完整 Fast 验证。详见[测试说明](ZezeJavaTest/TESTING.md)。

```bat
gradlew.bat :ZezeJavaTest:test             :: 日常自包含测试
gradlew.bat :ZezeJavaTest:regressionTest   :: 单独运行 Fast 中的 Regression 回归场景
gradlew.bat :ZezeJavaTest:allFastTest      :: 完整自包含测试(@Fast 标注)
gradlew.bat :ZezeJavaTest:integrationTest  :: 完整集成功能测试（包含 Extra，自动启动进程内服务）
gradlew.bat :ZezeJavaTest:bench            :: 吞吐基准(打印 M/s 观察,不含功能断言)
gradlew.bat :Dbh2:allFastTest             :: Dbh2 完整 Fast
gradlew.bat :Dbh2:integrationTest         :: Dbh2 集成测试，自建组网
gradlew.bat :Dbh2:bench                   :: Dbh2 事务吞吐基准
```

- 本目录的 `test.bat` 和 `test_soak.sh` 只运行 `:ZezeJavaTest`。Dbh2 专项测试使用 [projects/Dbh2](../projects/Dbh2) 下的同名脚本。
- 默认测试任务使用本地环境。真实 JDBC 数据库契约通过 `jdbcTest` 显式运行。
- `:ZezeJavaTest:integrationTest` 在测试 JVM 内按需启动 ServiceManager（5001）和 GlobalCacheManagerAsyncServer（5002）。仅指定 `-PzezeTestDatabase=Dbh2` 时，Gradle 才会把 Dbh2 和它的测试扩展加入测试运行时。扩展按 [dbh2.xml](../projects/Dbh2/src/testFixtures/resources/Zeze/Dbh2/dbh2.xml) 配置测试应用连接已有集群，默认启动或复用本机 CommitServer（7788）。测试结束时只关闭本次启动的服务。
- IDEA:打开 `ZezeJava` 目录,右键 `ZezeJavaTest/src` → "Run 'All Tests'"。

## 代码生成

- `ZezeJava/gen.bat`:改了框架自带的 `solution.zeze.xml` 后运行,重新生成框架内置结构(协议、表等)。
- `ZezeJava/genRedirect.bat`:改了代码中 `@Redirect` 相关注解后运行。
- 仓库根目录 `gen_use_publish.bat`:全量重新生成(confcs、框架、ZezeJavaTest、ZezexJava、python),改了 `solution.xml`/`demo2.xml` 后使用。
- 生成的代码都已提交 git,日常使用方不需要运行这些脚本。

`test/` 下还有 raft / sync 等变体启动脚本,服务于对应的手工测试场景。单机跑测试时不需要手工启动(见上文"运行测试")。

## 更多文档

文档站:<https://e2wugui.github.io/zeze/>(源码在仓库 `docs/` 目录)。常用章节:

- [快速开始](https://e2wugui.github.io/zeze/getting-started/quick-start/) / [solution.xml](https://e2wugui.github.io/zeze/core/solution-xml/) / [事务](https://e2wugui.github.io/zeze/core/transaction/) / [表](https://e2wugui.github.io/zeze/core/table/)
- 架构:Online / Provider / Redirect / 服务管理
- 进阶:Raft / 数据库映射 / 性能与指标
