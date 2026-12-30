package Zeze.Transaction;

import org.jspecify.annotations.NullMarked;

import static java.util.Objects.requireNonNull;

import java.nio.charset.StandardCharsets;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import harness.FastServerIds;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.Test;

/**
 * FND2-T3-8：DatabaseMemory 的 Operates(schemas 版本记录)曾是进程级静态 Map 且不按库实例分区，
 * 同一进程两个 Memory 库（不同 DatabaseUrl）互相串扰：库 A 保存的版本记录让库 B 读到 A 的
 * data/version，B 的 schemas 兼容检查基于错误前像进行；clear() 也不清理该数据，测试间残留。
 *
 * 验证：版本记录按 DatabaseUrl 隔离（对齐 KV 表 databaseTables 的 url 分桶）；clear() 一并清理。
 *
 * @Isolated（R3-T复审C1）：本类的核心断言就是全局静态 clear() 清空 Operates 数据——clear 是
 * JVM 级全局清空，@Fast 套件 8 路类级并行下会波及同 JVM 其他正在使用 Memory 库的测试
 * （同因先例 fd334d7f8/a7450912c；TestMemoryDbStaticLock 为此放弃 clear）。定向清理
 * 需在 DatabaseMemory 新增测试专用 API（生产面侵入），独占运行侵入最小，改走 @Isolated。
 */
@Isolated
@Fast
@NullMarked
public class TestDatabaseMemoryOperatesPartition {
	private static DatabaseMemory newMemoryDb(String url) {
		var conf = new Config.DatabaseConf();
		conf.setDatabaseUrl(url);
		return new DatabaseMemory(null, conf); // 默认 DisableOperates=false，Operates 即库自身
	}

	private static ByteBuffer newBb(String s) {
		var bb = ByteBuffer.Allocate();
		bb.WriteString(s);
		return bb;
	}

	@Test
	public void testPartitionByDatabaseUrl() {
		var key = newBb("zeze.Schemas.V4.0");
		var dbA = newMemoryDb(FastServerIds.URL_MEM_OPERATES_PARTITION_A);
		var dbB = newMemoryDb(FastServerIds.URL_MEM_OPERATES_PARTITION_B);
		var sameUrl = newMemoryDb(FastServerIds.URL_MEM_OPERATES_PARTITION_A);
		try {
			// A 库首次保存（version=0 新记录，Memory 实现存原值并返回 0）。
			var rcA = dbA.saveDataWithSameVersion(key, newBb("a1"), 0);
			Assertions.assertTrue(rcA.getValue());

			// B 库同 key 必须读不到 A 的记录：修复前共享静态 Map，B 会直接读到 A 的 data/version。
			Assertions.assertNull(dbB.getDataWithVersion(key));

			var rcB = dbB.saveDataWithSameVersion(key, newBb("b1"), 0);
			Assertions.assertTrue(rcB.getValue());

			// 各分区独立推进版本、互不覆盖数据。
			var rcA2 = dbA.saveDataWithSameVersion(key, newBb("a2"), rcA.getKey());
			Assertions.assertTrue(rcA2.getValue());
			Assertions.assertEquals(1L, rcA2.getKey().longValue()); // Memory 实现：第二次保存 ++version

			// 版本失配仍要被本分区检出（conflict 检测不被分区破坏）。
			Assertions.assertFalse(dbA.saveDataWithSameVersion(key, newBb("a3"), 99).getValue());

			var dvA = sameUrl.getDataWithVersion(key);
			var dvB = dbB.getDataWithVersion(key);
			Assertions.assertNotNull(dvA);
			Assertions.assertNotNull(dvB);
			Assertions.assertEquals(1, dvA.version);
			Assertions.assertEquals(0, dvB.version);
			Assertions.assertEquals("a2", requireNonNull(dvA.data).ReadString());
			Assertions.assertEquals("b1", requireNonNull(dvB.data).ReadString());
		} finally {
			dbA.close();
			dbB.close();
			sameUrl.close();
			DatabaseMemory.clear();
		}
	}

	@Test
	public void testClearAlsoCleansOperatesData() throws Exception {
		var key = newBb("zeze.Schemas.V4.0");
		var controlKey = ByteBuffer.Wrap("Zeze.LeaseControlPlane.v1.clear-preserve-test".getBytes(StandardCharsets.UTF_8));
		var db = newMemoryDb(FastServerIds.URL_MEM_OPERATES_PARTITION_CLEAR);
		try {
			Assertions.assertTrue(db.saveDataWithSameVersion(key, newBb("x"), 0).getValue());
			Assertions.assertTrue(db.saveDataWithSameVersion(controlKey, newBb("ctrl"), 0).getValue());
			db.activateFenceSlot("clear-preserve-test", 77L, 0);
			Assertions.assertNotNull(db.getDataWithVersion(key));
			Assertions.assertNotNull(db.getDataWithVersion(controlKey));
			DatabaseMemory.clear();
			// clear() 清空业务表与普通 Operates（如 schemas），避免测试间残留脏前像；
			// 但保留同 JVM 存活 GlobalCoordinator/Application 依赖的租约控制面键与活跃围栏行。
			Assertions.assertNull(db.getDataWithVersion(key));
			Assertions.assertNotNull(db.getDataWithVersion(controlKey));
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, "clear-preserve-test", 77L, 0, 1L);
				tx.commit();
			}
		} finally {
			db.close();
			DatabaseMemory.clear();
		}
	}
}
