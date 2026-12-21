# ZezeJava

- 不要自动更新 `BENCHMARK.md`；基准跑法与结论以它为准。
- 测试使用 JDK 21。在 ZezeJava 目录运行 [测试任务](ZezeJavaTest/TESTING.md)。
  - 日常修改默认只运行 `gradlew.bat :ZezeJavaTest:test`，以缩短验证时间。
  - `gradlew.bat :ZezeJavaTest:regressionTest` 单独运行 Fast 回归。
  - `gradlew.bat :ZezeJavaTest:allFastTest` 在同一 JVM 内运行完整 Fast，也是 `check` 和 `build` 的测试覆盖。
  - `gradlew.bat :ZezeJavaTest:integrationTest` 串行运行集成功能测试，包含 `@Extra`，按需启动进程内服务。
  - `gradlew.bat :ZezeJavaTest:jdbcTest` 运行真实 JDBC 数据库契约。
  - `gradlew.bat :ZezeJavaTest:bench`：仅 `@Bench`。
- `--tests` 用简单类名或通配符，如 `--tests "*TestToken.testToken"`；按包筛选时用通配符，如 `--tests "*.Dbh2.*"`。测试用例的标签须匹配任务。
- `@Fast` 须支持类级并行；serverId 与固定内存库 url 按 `harness/FastServerIds` 登记，禁止共享默认空 url。
- 所有 ChangeListener 须在业务事务开始前注册，运行期间不得新增。
- 测试类名使用描述性行为名，不带 bug、审计或轮次编号。
- 同一部署的所有 Application 与 GCM 必须共用同一后端数据库；多 app/GCM/持久化测试也须显式同库。
- 空安全统一使用 JSpecify：包级 `@NullMarked`，可空项用 `org.jspecify.annotations.Nullable`；不得为消除告警改变空值语义或机械添加 `Objects.requireNonNull`。
- 修改 Gen 后运行 `Gen/PublishGen.bat` 和根目录 `gen_use_publish.bat`，不要手改生成文件。
- 提交标题使用“小写模块标志: 中文标题”，例如 `net: 修复连接关闭竞态`；标题说明和正文使用中文，代码标识符、命令及专有名词可保留原文。
- 一个 bug 一个提交；提交信息简述问题证据、关键修复和实际验证，未执行的不写。
