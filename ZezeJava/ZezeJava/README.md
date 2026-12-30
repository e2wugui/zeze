## 开发期 build 准备

1. 运行```gen.bat```生成内置的结构，协议、数据库表等访问代码，在```solution.zeze.xml```改变时运行。
2. 运行```genRedirect.bat```生成内置的redirect相关代码，在代码中@Redirct相关注解改变时运行。

- 以上脚本生成的代码都已提交git，所以主要在开发期间运行这些脚本
- 发布jar前也可以运行以上脚本，来检验```solution.zeze.xml```跟代码是否一致，检验redirect标记是否与生成代码一致


## 使用自己编译的zeze 

1. 运行 mvn install -Dgpg.skip=true，安装到本地mvn
2. 然后build.gradle中改为 implementation “com.zezeno:zeze-java:x.y.z-SNAPSHOT”
x.x.x-SNAPSHOT是maven官方库没有的版本。

## Memory 表

`memory="true"` 的表使用当前 Application 的本地 RocksDB，目录名为
`zeze_local_<serverId>`。启动时重新建库，停机关闭后删除目录。Memory 表按当前
Checkpoint 模式写入本地库，`selectFromDatabase` 和数据库遍历读取已落盘的数据。
Memory 表的数据在进程内使用，GlobalCoordinator 同步只适用于共享数据库中的表。

本地库使用 `.zeze-local-owner` 标记目录归属。启动遇到非空且归属无法验证的目录时会失败，
目录中的文件会保留。旧版本遗留的无标记目录需要先确认内容，再移走。
