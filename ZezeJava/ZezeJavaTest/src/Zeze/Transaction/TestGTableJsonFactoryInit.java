package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.GTable.GTable1;
import Zeze.Transaction.GTable.GTable2;
import Zeze.Util.Json;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND7-10：GTable1/GTable2 Json解析的Factory.fm1/fm2惰性初始化只校验fm1且两写分离，
 * 并发首次解析共享同一Factory时可观察到"fm1已写、fm2未写"的部分状态，parseMap0解引用
 * null直接NPE中断解析。修复：fm1/fm2在Factory构造期一次性构建并声明final，经factories
 * 的ConcurrentHashMap安全发布，根除惰性双写竞态。
 */
@Fast
public class TestGTableJsonFactoryInit {
	// 纯单元：Json解析不依赖应用环境。标记bean保证每轮的(R,C,V)三元组全局唯一，
	// 不同值类型分开构造，保留三组首次解析场景。

	public static class M1 extends Marker {
	}

	public static class M2 extends Marker {
	}

	public static class M3 extends Marker {
	}

	public static abstract class Marker extends Bean {
		public long v;
		@SuppressWarnings("FieldNameHidesFieldInSuperclass")
		private transient @Nullable Object mapKey;

		@Override
		public @Nullable Object mapKey() {
			return mapKey;
		}

		@Override
		public void mapKey(Object mapKey) {
			this.mapKey = mapKey;
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteTag(0, 1, IByteBuffer.INTEGER);
			bb.WriteLong(v);
			bb.WriteByte(0);
		}

		@Override
		public void decode(IByteBuffer bb) {
			int tag = bb.ReadByte();
			if (bb.ReadTagSize(tag) == 1) {
				v = bb.ReadLong(tag);
				bb.ReadTagSize(tag = bb.ReadByte());
			} else
				v = 0;
			bb.skipAllUnknownFields(tag);
		}
	}

	public static class H1 {
		final GTable2<Integer, Long, M1, M1> g = new GTable2<>(Integer.class, Long.class, M1.class);
	}

	public static class H2 {
		final GTable2<Integer, Long, M2, M2> g = new GTable2<>(Integer.class, Long.class, M2.class);
	}

	public static class H3 {
		final GTable2<Integer, Long, M3, M3> g = new GTable2<>(Integer.class, Long.class, M3.class);
	}

	public static class H4 {
		// V用float走MAP+FLOAT定型路径：GTable1的fm2对Bean值klass为Object.class
		// （原实现即如此，Bean值GTable1由GTable2承担），不与该历史行为耦合。
		final GTable1<Integer, Long, Float> g = new GTable1<>(Integer.class, Long.class, Float.class);
	}

	private static final int POLLERS = 4;

	// 所有参与者就绪再并发首次解析。字段发布机制由独立结构断言保护。
	private static void raceRound(Runnable parse) throws Exception {
		int participants = 1 + POLLERS;
		var ready = new CountDownLatch(participants);
		var start = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(participants);
		try {
			var futures = new ArrayList<Future<?>>();
			for (int i = 0; i < participants; i++)
				futures.add(executor.submit(() -> {
					ready.countDown();
					Assertions.assertTrue(start.await(30, TimeUnit.SECONDS));
					parse.run();
					return null;
				}));
			Assertions.assertTrue(ready.await(30, TimeUnit.SECONDS), "并发解析线程未就绪");
			start.countDown();
			for (var f : futures)
				f.get(30, TimeUnit.SECONDS);
		} finally {
			start.countDown();
			executor.shutdownNow();
			Assertions.assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
		}
	}

	@Test
	public void testConcurrentFirstParseGTable2() throws Exception {

		var json1 = "{\"g\":{\"1\":{\"2\":{\"v\":3}}}}";
		raceRound(() -> {
			var parsed = (H1)Json.parse(json1, new H1());
			var m = requireNonNull(parsed).g.get(1, 2L);
			Assertions.assertNotNull(m, "并发首解析后数据必须恢复");
			Assertions.assertEquals(3L, m.v);
		});

		var json2 = "{\"g\":{\"1\":{\"2\":{\"v\":4}}}}";
		raceRound(() -> {
			var parsed = (H2)Json.parse(json2, new H2());
			var m = requireNonNull(parsed).g.get(1, 2L);
			Assertions.assertNotNull(m);
			Assertions.assertEquals(4L, m.v);
		});

		var json3 = "{\"g\":{\"1\":{\"2\":{\"v\":5}}}}";
		raceRound(() -> {
			var parsed = (H3)Json.parse(json3, new H3());
			var m = requireNonNull(parsed).g.get(1, 2L);
			Assertions.assertNotNull(m);
			Assertions.assertEquals(5L, m.v);
		});
	}

	@Test
	public void testConcurrentFirstParseGTable1() throws Exception {
		var json4 = "{\"g\":{\"1\":{\"2\":3.5}}}";
		raceRound(() -> {
			var parsed = (H4)Json.parse(json4, new H4());
			var m = requireNonNull(parsed).g.get(1, 2L);
			Assertions.assertNotNull(m);
			Assertions.assertEquals(3.5f, m);
		});
	}

	@Test
	public void testFieldsAreFinalLockingInSafePublication() throws Exception {
		// 机制锁定：rowKeyParser/fm2为final（构造期赋值+CHM安全发布=观察者不可能见到部分初始化）。
		for (var c : List.of(GTable1.Factory.class, GTable2.Factory.class))
			for (var name : List.of("rowKeyParser", "fm2"))
				Assertions.assertTrue(Modifier.isFinal(c.getDeclaredField(name).getModifiers()),
						c.getSimpleName() + '.' + name + "必须为final（构造期构建）");
	}
}
