package Zeze.Serialize;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;

import Zeze.Application;
import Zeze.Config;
import Zeze.Transaction.Procedure;
import demo.Bean1;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import demo.Module1.Key;
import demo.Module1.tflush;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证生成 Bean 集合字段在单次快照 + RandomAccess 下标 / forEach 无分配遍历下的编解码往返与事务隔离语义。
 */
@Fast
public class TestCollectionEncodeSnapshot {
	@ParameterizedTest
	@ValueSource(ints = {0, 5, 100, 1057})
	public void testUnmanagedRoundTripAndDataByteParity(int count) {
		var src = new BValue();
		populate(src, count);

		var bb = ByteBuffer.encode(src);
		var decoded = new BValue();
		decoded.decode(ByteBuffer.Wrap(bb));
		assertTrue(bb.size() > 0);
		assertCollectionsEqual(src, decoded);

		// 确定顺序集合（PList1/PList2/PSortedMap1/PSortedMap2）与 toData() 编码逐字节一致
		var orderedOnly = new BValue();
		for (int i = 0; i < count; i++) {
			orderedOnly.getList30().add(i * 3 - 7);
			orderedOnly.getList9().add(new Bean1(i + 10));
			orderedOnly.getSortedmap1().put(i, i * 10);
			orderedOnly.getSortedmap2().put(i, new BSimple(i, i * 100L, "s" + i));
		}
		var beanBytes = ByteBuffer.encode(orderedOnly).Copy();
		var dataBytes = ByteBuffer.encode(orderedOnly.toData()).Copy();
		assertArrayEquals(dataBytes, beanBytes, "确定顺序集合 Bean 与 Data 编码须逐字节一致, count=" + count);
	}

	@Test
	public void testManagedEncodeSeesUncommittedEditsAndRollbackPreservesBaseline() throws Exception {
		int id = FastServerIds.takeoverPoolNext();
		var config = new Config();
		config.setServiceManager("disable");
		config.setServerId(id);
		config.setDefaultTableConf(new Config.TableConf());
		var db = new Config.DatabaseConf();
		db.setDatabaseUrl("collection_encode_snapshot_" + id);
		config.getDatabaseConfMap().put("", db);
		var app = new Application("CollectionEncodeSnapshot" + id, config);
		app.setSchemas(new demo.Schemas());
		var table = new tflush();
		//noinspection DataFlowIssue
		app.addTable(config.getTableConf("demo_Module1_tflush").getDatabaseName(), table);
		app.start();
		try {
			var baselineBytes = new AtomicReference<byte[]>();
			long rc1 = app.newProcedure(() -> {
				var bean = table.getOrAdd(1L);
				populate(bean, 40);
				baselineBytes.set(ByteBuffer.encode(bean).Copy());
				return Procedure.Success;
			}, "init").call();
			assertEquals(Procedure.Success, rc1);

			long rc2 = app.newProcedure(() -> {
				var bean = table.get(1L);
				// 在事务内修改所有类型集合（跨越 32 元素 trie 边界）
				bean.getList30().add(999);
				bean.getList30().remove(0);
				bean.getList9().add(new Bean1(888));
				bean.getSet10().add(777);
				bean.getSet10().remove(0);
				bean.getMap15().put(12345L, 54321L);
				bean.getMap15().remove(0L);
				bean.getMap16().put(new Key((short)9, "new"), new BSimple(9, 99L, "n"));
				bean.getSortedmap1().put(500, 5000);
				bean.getSortedmap2().put(501, new BSimple(501, 5010L, "sm"));

				var dirtyBytes = ByteBuffer.encode(bean).Copy();
				var decodedDirty = new BValue();
				decodedDirty.decode(ByteBuffer.Wrap(dirtyBytes));
				assertEquals(bean.getList30().getList(), decodedDirty.getList30().getList());
				assertEquals(40, decodedDirty.getList30().size());
				assertEquals(999, decodedDirty.getList30().get(39));
				assertEquals(41, decodedDirty.getList9().size());
				assertEquals(888, decodedDirty.getList9().get(40).getV1());
				assertTrue(decodedDirty.getSet10().contains(777));
				assertEquals(54321L, decodedDirty.getMap15().get(12345L));
				assertEquals("n", decodedDirty.getMap16().get(new Key((short)9, "new")).getString3());
				assertEquals(5000, decodedDirty.getSortedmap1().get(500));
				assertEquals("sm", decodedDirty.getSortedmap2().get(501).getString3());
				return Procedure.LogicError; // 触发回滚
			}, "dirtyAndRollback").call();
			assertEquals(Procedure.LogicError, rc2);

			// 回滚后再次编码应与基线内容完全一致
			long rc3 = app.newProcedure(() -> {
				var bean = table.get(1L);
				var afterRollback = new BValue();
				afterRollback.decode(ByteBuffer.encode(bean));
				var baselineDecoded = new BValue();
				baselineDecoded.decode(ByteBuffer.Wrap(baselineBytes.get()));
				assertCollectionsEqual(baselineDecoded, afterRollback);
				return Procedure.Success;
			}, "verifyRollback").call();
			assertEquals(Procedure.Success, rc3);
		} finally {
			app.stop();
		}
	}

	private static void populate(BValue bean, int count) {
		for (int i = 0; i < count; i++) {
			bean.getList30().add(i * 3 - 7);
			bean.getList9().add(new Bean1(i + 10));
			bean.getSet10().add(i);
			bean.getMap15().put((long)i, i * 11L);
			bean.getMap16().put(new Key((short)(i % 17), "k" + i), new BSimple(i, i * 10L, "v" + i));
			bean.getSortedmap1().put(count - i, i * 2);
			bean.getSortedmap2().put(count - i, new BSimple(i, i * 5L, "sv" + i));
		}
	}

	private static void assertCollectionsEqual(BValue expected, BValue actual) {
		assertEquals(new ArrayList<>(expected.getList30()), new ArrayList<>(actual.getList30()));
		assertEquals(expected.getList9().stream().map(Bean1::getV1).toList(),
				actual.getList9().stream().map(Bean1::getV1).toList());
		assertEquals(new HashSet<>(expected.getSet10()), new HashSet<>(actual.getSet10()));
		assertEquals(new HashMap<>(expected.getMap15()), new HashMap<>(actual.getMap15()));
		assertEquals(toSimpleMap(expected.getMap16()), toSimpleMap(actual.getMap16()));
		assertEquals(new TreeMap<>(expected.getSortedmap1()), new TreeMap<>(actual.getSortedmap1()));
		assertEquals(toSimpleMap(expected.getSortedmap2()), toSimpleMap(actual.getSortedmap2()));
	}

	private static <K> Map<K, List<Object>> toSimpleMap(Map<K, BSimple> map) {
		var result = new HashMap<K, List<Object>>(map.size());
		map.forEach((k, v) -> result.put(k, List.of(v.getInt_1(), v.getLong2(), v.getString3())));
		return result;
	}
}
