---
title: "RocksDB 嵌入式引擎"
description: "Zeze 嵌入式 RocksDB 引擎：高性能本地存储、单机限制与 Memory 表"
category: reference
order: 23
---

> 本文档说明 Zeze 的 RocksDB 嵌入式存储引擎：配置方式、单机模式限制（不支持 GlobalCoordinator）及 Memory 表的本地存储，供单机高性能场景参考。

## 概述

`DatabaseRocksDb` 是嵌入式 KV 存储引擎，**性能极高、无网络开销、读写延迟极低**。数据直接读写本地磁盘上的 RocksDB 实例。

| 特性 | 说明 |
|------|------|
| 类型 | 嵌入式 KV 存储 |
| 网络 | 无，纯本地 |
| 延迟 | 极低 |
| 持久化 | ✅ 本地磁盘 |
| 分布式 | ❌ 单机 |

## 配置

```xml
<DatabaseConf Name="default"
              DatabaseType="RocksDB"
              DatabaseUrl="/data/zeze/rocksdb"/>
```

> ⚠️ **注意大小写**：`DatabaseType` 必须写成全大写的 **`RocksDB`**（解析字符串大小写敏感）。写成 `RocksDb` 会匹配不到分支，抛 `unknown database type`。

| 属性 | 说明 |
|------|------|
| `DatabaseType` | 固定写 **`RocksDB`**（全大写，大小写敏感） |
| `DatabaseUrl` | **本地目录路径**，RocksDB 数据文件存放位置，如 `/data/zeze/rocksdb`；可追加 `?sync=true` 启用 sync 写（见下） |

### 写选项（`?sync=true`）

默认**普通写**：写先进 OS 页缓存即返回（进程崩溃可由 WAL 恢复，主机掉电丢 WAL 尾部），性能优先。高安全部署在 `DatabaseUrl` 追加 query 选项启用 **sync 写**（写落盘才返回）：

```xml
<DatabaseConf Name="default"
              DatabaseType="RocksDB"
              DatabaseUrl="/data/zeze/rocksdb?sync=true"/>
```

适用判断：`CheckpointWhenCommit` 表「提交即物理落库」的承诺、`AutoKey` 已发号水位等掉电不可丢的数据，需要 sync 写覆盖主机掉电场景；普通业务数据默认普通写即可（与 MySQL 缓存批量写同型的性能权衡）。Memory 表的本地库由框架配置，使用普通写。

依赖：

```xml
<dependency>
    <groupId>org.rocksdb</groupId>
    <artifactId>rocksdbjni</artifactId>
    <version>10.10.1.1</version>
</dependency>
```

## 重要限制

> ⚠️ **RocksDB 不支持 `GlobalCoordinator`。**

RocksDB 是嵌入式存储，无法多实例共享同一份数据。配置 `GlobalCoordinatorHostNameOrAddress` 时使用 RocksDB 会**抛异常**，因为它无法参与多服务器之间的缓存同步。

| 限制 | 说明 |
|------|------|
| 多实例共享 | ❌ 不支持，嵌入式存储无法跨进程共享 |
| `GlobalCoordinator` | ❌ 不支持，配置后抛异常 |
| 适用规模 | 单机 |

## Memory 表的本地存储

Memory 表通过 Storage 使用 `zeze_local_<serverId>`。启动时重新创建本地库，停机时关闭并删除。该库可以与使用 GlobalCoordinator 的普通表共存，Memory 表本身不参加 GlobalCoordinator 同步。



## 适用场景

| 场景 | 选择 |
|------|------|
| 单机高性能服务 | ✅ 嵌入式，无网络开销 |
| Memory 表本地存储 | ✅ 在当前实例的运行期间使用 |

## 相关文档

- 数据库总览：[./db-overview.md](./db-overview.md)
- Table 参考：[./table.md](./table.md)
- 选型指南：[../manual/06-choosing-database.md](../manual/06-choosing-database.md)
