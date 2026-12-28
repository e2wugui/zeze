package Zeze.Collections;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.Encodable;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.pcollections.Empty;
import org.pcollections.PMap;
import org.pcollections.PSet;
import org.pcollections.PVector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 持久化容器适配族契约对齐测试：Kt 族（外部 kotlinx 内核，kt 循环 / ktt builder 双路径）
 * 与 MyKt 族（自移植内核 myktt）经同一套断言参数化跑两遍 vs pcollections 参照——
 * 两族契约必须逐位一致，换内核不得漂移。
 *
 * <p>钉住的是 Zeze 事务集合写路径依赖的隐式契约（换内核不得漂移）：
 * <ul>
 *   <li><b>no-op 引用恒等</b>：写同值/删不存在/加已存在/批量全 no-op 返回同一实例
 *       （PList1.minus、PSet1.add/remove、MapTxnLog.putAll 的 {@code !=} 判定依赖）；</li>
 *   <li><b>越界时机</b>：plus(int)/with/minus(int) 非法下标按 JDK 时机抛 IOOBE，
 *       持久化语义无部分修改；</li>
 *   <li><b>内容与 JDK 契约</b>：equals/hashCode/迭代与 ArrayList/HashMap/HashSet 模型逐 op 对账。</li>
 * </ul>
 *
 * <p>builder 批量路径经 {@link Persistents#BULK} 翻档覆盖（try/finally 复原）。
 */
@Fast
@org.junit.jupiter.api.parallel.ResourceLock("Zeze.Collections.Persistents.BULK")
public class TestPersistentsBackendsContract {
	/** 被测适配族：三类空容器工厂（vector/map/set）。 */
	private record Families(String name, Supplier<PVector<Integer>> vector,
							Supplier<PMap<Integer, String>> map, Supplier<PSet<Integer>> set) {
	}

	private static List<Families> families() {
		return List.of(
				new Families("kt", KtVector::empty, KtMap::empty, KtSet::empty),
				new Families("myktt", MyKtVector::empty, MyKtMap::empty, MyKtSet::empty));
	}

	@ParameterizedTest
	@MethodSource("families")
	public void testSetAndVectorRejectInPlaceAdd(Families f) {
		for (Collection<Integer> c : List.of(f.set().get(), f.vector().get())) {
			Assertions.assertFalse(c.addAll(List.of()));
			Assertions.assertThrows(UnsupportedOperationException.class, () -> c.add(1));
			Assertions.assertThrows(UnsupportedOperationException.class, () -> c.addAll(List.of(1)));
			Assertions.assertTrue(c.isEmpty());
		}
	}

	// ===== Vector =====

	@ParameterizedTest
	@MethodSource("families")
	public void testVectorContentAndJdkContract(Families f) {
		var model = new ArrayList<>(List.of(0, 1, 2, 3, 4));
		PVector<Integer> v = f.vector().get();
		for (var e : List.of(0, 1, 2, 3, 4))
			v = v.plus(e);
		assertVectorEquals(model, v);

		v = v.plus(0, -1); // 头插
		model.add(0, -1);
		assertVectorEquals(model, v);

		v = v.with(2, 99); // 覆盖
		model.set(2, 99);
		assertVectorEquals(model, v);

		v = v.plus(2, 55); // 中间插
		model.add(2, 55);
		assertVectorEquals(model, v);

		v = v.minus(1); // 按下标删
		model.remove(1);
		assertVectorEquals(model, v);

		v = v.plusAll(List.of(100, 101)); // 尾部批量
		model.addAll(List.of(100, 101));
		assertVectorEquals(model, v);

		v = v.plusAll(1, List.of(200, 201)); // 中间批量
		model.addAll(1, List.of(200, 201));
		assertVectorEquals(model, v);

		v = v.minus(Integer.valueOf(99)); // 按值删
		model.remove(Integer.valueOf(99));
		assertVectorEquals(model, v);

		v = v.minusAll(List.of(200, 201, 12345)); // 批量按值删（含不存在）
		model.removeAll(List.of(200, 201));
		assertVectorEquals(model, v);
	}

	@ParameterizedTest
	@MethodSource("families")
	public void testVectorNoOpIdentity(Families f) {
		PVector<Integer> v = f.vector().get();
		for (int i = 0; i < 100; i++)
			v = v.plus(i);

		Assertions.assertSame(v, v.minus(Integer.valueOf(-1)), "minus 不存在元素须返回同一实例");
		Assertions.assertSame(v, v.plusAll(List.of()), "plusAll 空集须返回同一实例");
		Assertions.assertSame(v, v.minusAll(List.of()), "minusAll 空集须返回同一实例");
		var bulkState = Persistents.BULK;
		try {
			Persistents.BULK = false;
			Assertions.assertSame(v, v.minusAll(List.of(-1, -2, -3)), "minusAll 全不存在（循环）须返回同一实例");
			Persistents.BULK = true;
			Assertions.assertSame(v, v.minusAll(List.of(-1, -2, -3)), "minusAll 全不存在（builder）须返回同一实例");
		} finally {
			Persistents.BULK = bulkState;
		}
		Assertions.assertNotSame(v, v.plus(42), "真变更须产生新实例");

		// pcollections 参照：同样契约（防"测试钉的是新行为而非历史行为"）
		PVector<Integer> ref = Empty.vector();
		for (int i = 0; i < 100; i++)
			ref = ref.plus(i);
		Assertions.assertEquals(ref, ref.minus(Integer.valueOf(-1)));
		Assertions.assertEquals(ref, ref.plusAll(List.of()));
		Assertions.assertEquals(ref, ref.minusAll(List.of(-1, -2, -3)));
	}

	@ParameterizedTest
	@MethodSource("families")
	public void testVectorIndexBounds(Families f) {
		PVector<Integer> v = f.vector().get();
		for (int i = 0; i < 10; i++)
			v = v.plus(i);
		var fv = v;
		// List 契约：插入位合法域 [0, size]（==size 即尾追加），覆盖/删除位合法域 [0, size-1]。
		for (int bad : new int[]{-1, 11}) {
			Assertions.assertThrows(IndexOutOfBoundsException.class, () -> fv.plus(bad, 0), "plus(int) 越界");
			Assertions.assertThrows(IndexOutOfBoundsException.class, () -> fv.plusAll(bad, List.of(0)), "plusAll(int,) 越界");
		}
		for (int bad : new int[]{-1, 10, 11}) {
			Assertions.assertThrows(IndexOutOfBoundsException.class, () -> fv.with(bad, 0), "with 越界");
			Assertions.assertThrows(IndexOutOfBoundsException.class, () -> fv.minus(bad), "minus(int) 越界");
		}
		Assertions.assertEquals(10, v.size(), "越界失败后内容不变（持久化无部分修改）");
		// ==size 插入=尾追加（List 契约合法），与 pcollections 参照一致
		Assertions.assertEquals(11, fv.plus(10, 99).size());
		Assertions.assertEquals(2, Empty.vector().plusAll(List.of(0)).plusAll(1, List.of(1)).size());
		Assertions.assertThrows(UnsupportedOperationException.class, () -> fv.subList(0, 1), "subList 不支持（Zeze 层同禁）");
	}

	// ===== Map =====

	@ParameterizedTest
	@MethodSource("families")
	public void testMapContentAndJdkContract(Families f) {
		var model = new HashMap<Integer, String>();
		PMap<Integer, String> m = f.map().get();
		for (int i = 0; i < 100; i++) {
			m = m.plus(i, "v" + i);
			model.put(i, "v" + i);
		}
		assertMapEquals(model, m);

		m = m.plus(5, "overwritten"); // 覆盖
		model.put(5, "overwritten");
		assertMapEquals(model, m);

		var batch = new HashMap<Integer, String>();
		batch.put(200, "x");
		batch.put(201, "y");
		batch.put(5, "z"); // 与批量覆盖混合
		m = m.plusAll(batch);
		model.putAll(batch);
		assertMapEquals(model, m);

		m = m.minus(200);
		model.remove(200);
		assertMapEquals(model, m);

		m = m.minusAll(List.of(201, 999)); // 批量删（含不存在）
		model.remove(201);
		assertMapEquals(model, m);
	}

	@ParameterizedTest
	@MethodSource("families")
	public void testMapNoOpIdentity(Families f) {
		PMap<Integer, String> m = f.map().get();
		var values = new HashMap<Integer, String>(); // 持有与 m 内部一致的实例引用（不驻留构造）
		for (int i = 0; i < 100; i++) {
			var v = new String("v" + i);
			values.put(i, v);
			m = m.plus(i, v);
		}

		// 同实例 put：跳过（身份守卫，强于基线的纯优化）
		Assertions.assertSame(m, m.plus(5, values.get(5)), "put 同实例须返回同一实例");
		// 相等异实例：真实入核——PMap2 是可变 bean 值、按身份判等，不得按 equals 短路
		Assertions.assertNotSame(m, m.plus(5, new String("v5")), "put 相等异实例须新实例（对齐基线）");
		Assertions.assertEquals(100, m.size());
		Assertions.assertSame(m, m.minus(-1), "删不存在 key 须返回同一实例");
		Assertions.assertSame(m, m.plusAll(Map.of()), "plusAll 空 map 须返回同一实例");
		Assertions.assertSame(m, m.minusAll(List.of()), "minusAll 空集须返回同一实例");

		var eqDiff = new HashMap<Integer, String>();
		eqDiff.put(8, new String("v8")); // 相等异实例 → 须入核
		var allSameRef = Map.of(9, values.get(9)); // 全同实例 → no-op
		var bulkState = Persistents.BULK;
		try {
			Persistents.BULK = false;
			Assertions.assertNotSame(m, m.plusAll(eqDiff), "plusAll 相等异实例（循环）须新实例");
			Assertions.assertSame(m, m.plusAll(allSameRef), "plusAll 全同实例（循环）须返回同一实例");
			Assertions.assertSame(m, m.minusAll(List.of(-1, -2)), "minusAll 全不存在（循环）须返回同一实例");
			Persistents.BULK = true;
			Assertions.assertNotSame(m, m.plusAll(eqDiff), "plusAll 相等异实例（builder）须新实例");
			Assertions.assertEquals("v8", m.plusAll(eqDiff).get(8));
			Assertions.assertSame(m, m.plusAll(allSameRef), "plusAll 全同实例（builder）须返回同一实例");
			Assertions.assertSame(m, m.minusAll(List.of(-1, -2)), "minusAll 全不存在（builder）须返回同一实例");
		} finally {
			Persistents.BULK = bulkState;
		}

		// 混合批量（同实例 no-op + 真变更）：须新实例且内容正确
		var mixed = new HashMap<Integer, String>();
		mixed.put(7, values.get(7));
		mixed.put(300, "new");
		var m2 = m.plusAll(mixed);
		Assertions.assertNotSame(m, m2);
		Assertions.assertEquals("new", m2.get(300));
		Assertions.assertEquals(101, m2.size());

		// 第三方仅对照内容，身份守卫属于上面的 Zeze 适配层契约。
		PMap<Integer, String> ref = Empty.map();
		for (int i = 0; i < 100; i++)
			ref = ref.plus(i, "v" + i);
		Assertions.assertEquals(ref, ref.plus(5, "v5"));
		Assertions.assertEquals(ref, ref.minus(-1));
		Assertions.assertEquals(ref, ref.plusAll(Map.of(5, "v5")));
	}

	@ParameterizedTest
	@MethodSource("families")
	@SuppressWarnings("deprecation") // 刻意调用 PMap 已弃用的写入接口，验证各后端均拒绝原地修改。
	public void testMapMutatorsReject(Families f) {
		PMap<Integer, String> m = f.map().get().plus(1, "a");
		Assertions.assertThrows(UnsupportedOperationException.class, () -> m.put(2, "b"));
		Assertions.assertThrows(UnsupportedOperationException.class, () -> m.remove(1));
		Assertions.assertThrows(UnsupportedOperationException.class, () -> m.putAll(Map.of(2, "b")));
		Assertions.assertThrows(UnsupportedOperationException.class, m::clear);
	}

	// ===== Set =====

	@ParameterizedTest
	@MethodSource("families")
	public void testSetContentAndJdkContract(Families f) {
		var model = new HashSet<Integer>();
		PSet<Integer> s = f.set().get();
		for (int i = 0; i < 100; i++) {
			s = s.plus(i);
			model.add(i);
		}
		assertSetEquals(model, s);

		s = s.plusAll(Set.copyOf(List.of(100, 101, 5))); // 含已存在
		model.addAll(Set.copyOf(List.of(100, 101, 5)));
		assertSetEquals(model, s);

		s = s.minus(100);
		model.remove(100);
		assertSetEquals(model, s);

		s = s.minusAll(List.of(101, 999));
		model.removeAll(List.of(101, 999));
		assertSetEquals(model, s);
	}

	@ParameterizedTest
	@MethodSource("families")
	public void testSetNoOpIdentity(Families f) {
		PSet<Integer> s = f.set().get();
		for (int i = 0; i < 100; i++)
			s = s.plus(i);

		Assertions.assertSame(s, s.plus(5), "add 已存在须返回同一实例");
		Assertions.assertSame(s, s.minus(-1), "remove 不存在须返回同一实例");
		Assertions.assertSame(s, s.plusAll(List.of()), "plusAll 空集须返回同一实例");
		Assertions.assertSame(s, s.minusAll(List.of()), "minusAll 空集须返回同一实例");

		var allExist = List.of(1, 2, 3);
		var allAbsent = List.of(-1, -2, -3);
		var bulkState = Persistents.BULK;
		try {
			Persistents.BULK = false;
			Assertions.assertSame(s, s.plusAll(allExist), "plusAll 全已存在（循环）须返回同一实例");
			Assertions.assertSame(s, s.minusAll(allAbsent), "minusAll 全不存在（循环）须返回同一实例");
			Persistents.BULK = true;
			Assertions.assertSame(s, s.plusAll(allExist), "plusAll 全已存在（builder）须返回同一实例");
			Assertions.assertSame(s, s.minusAll(allAbsent), "minusAll 全不存在（builder）须返回同一实例");
		} finally {
			Persistents.BULK = bulkState;
		}

		// pcollections 参照（MapPSet 单项路径；其 plusAll 恒新建是已知历史坑，调用点已绕行，不在契约内）
		PSet<Integer> ref = Empty.set();
		for (int i = 0; i < 100; i++)
			ref = ref.plus(i);
		Assertions.assertEquals(ref, ref.plus(5));
		Assertions.assertEquals(ref, ref.minus(-1));
	}

	// ===== RandomAccess 与 forEach（含哈希碰撞叶节点） =====

	private record CollidingKey(int id) {
		@Override
		public int hashCode() {
			return 42;
		}
	}

	@org.junit.jupiter.api.Test
	public void testVectorRandomAccessContract() {
		Assertions.assertInstanceOf(RandomAccess.class, MyKtVector.empty());
		Assertions.assertInstanceOf(RandomAccess.class, KtVector.empty());
		Assertions.assertFalse(Empty.vector() instanceof RandomAccess,
				"pcollections TreePVector 不应声明 RandomAccess，避免编码退化为 O(N log N)");
	}

	@ParameterizedTest
	@MethodSource("vectorBackends")
	public void testVectorForEachAndEncodeListContract(String name, Supplier<PVector<Integer>> factory) {
		int[] sizes = {0, 1, 31, 32, 33, 64, 65, 1024, 1025, 1057};
		for (int n : sizes) {
			var expected = new ArrayList<Integer>(n);
			PVector<Integer> plusVec = factory.get();
			for (int i = 0; i < n; i++) {
				expected.add(i);
				plusVec = plusVec.plus(i);
			}
			assertVectorTraversal(name + "/plus/n=" + n, expected, plusVec);

			// 走 builder 批量路径，数组长度可能为 WIDTH + 1（含 ownership 令牌）
			var bulkState = Persistents.BULK;
			try {
				Persistents.BULK = true;
				PVector<Integer> bulkVec = factory.get().plusAll(expected);
				assertVectorTraversal(name + "/plusAll/n=" + n, expected, bulkVec);
			} finally {
				Persistents.BULK = bulkState;
			}
		}

		// 从 1057 逐级删除缩容回 65, 33, 32, 1, 0
		var shrinkExpected = new ArrayList<Integer>(1057);
		for (int i = 0; i < 1057; i++)
			shrinkExpected.add(i);
		var bulkState = Persistents.BULK;
		PVector<Integer> shrinkVec;
		try {
			Persistents.BULK = true;
			shrinkVec = factory.get().plusAll(shrinkExpected);
		} finally {
			Persistents.BULK = bulkState;
		}
		for (int target : new int[]{65, 33, 32, 1, 0}) {
			while (shrinkExpected.size() > target) {
				int idx = shrinkExpected.size() - 1;
				shrinkExpected.remove(idx);
				shrinkVec = shrinkVec.minus(idx);
			}
			assertVectorTraversal(name + "/shrink/n=" + target, shrinkExpected, shrinkVec);
		}

		// Encodable 块编码契约（覆盖 0, 1, 31, 32, 33, 64, 65, 1024, 1025, 1057）
		for (int n : sizes) {
			PVector<EncodableInt> vec = encodableFactory(name);
			var bulk = Persistents.BULK;
			var items = new ArrayList<EncodableInt>(n);
			var expectedBuf = ByteBuffer.Allocate(n * 5 + 4);
			for (int i = 0; i < n; i++) {
				var item = new EncodableInt(i * 3 - 7);
				items.add(item);
				item.encode(expectedBuf);
			}
			try {
				Persistents.BULK = true;
				vec = vec.plusAll(items);
			} finally {
				Persistents.BULK = bulk;
			}
			var actualBuf = ByteBuffer.Allocate(n * 5 + 4);
			Persistents.encodeList(vec, actualBuf);
			Assertions.assertArrayEquals(expectedBuf.Copy(), actualBuf.Copy(),
					name + "/encodeList/n=" + n);
		}
	}

	private static List<org.junit.jupiter.params.provider.Arguments> vectorBackends() {
		return List.of(
				org.junit.jupiter.params.provider.Arguments.of("myktt", (Supplier<PVector<Integer>>)MyKtVector::empty),
				org.junit.jupiter.params.provider.Arguments.of("ktt", (Supplier<PVector<Integer>>)KtVector::empty),
				org.junit.jupiter.params.provider.Arguments.of("pcollections", (Supplier<PVector<Integer>>)Empty::vector)
		);
	}

	private static PVector<EncodableInt> encodableFactory(String name) {
		return switch (name) {
			case "myktt" -> MyKtVector.empty();
			case "ktt" -> KtVector.empty();
			default -> Empty.vector();
		};
	}

	private record EncodableInt(int value) implements Encodable {
		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteInt(value);
		}
	}

	private static void assertVectorTraversal(String label, List<Integer> expected, PVector<Integer> vec) {
		var fromForEach = new ArrayList<Integer>(expected.size());
		vec.forEach(fromForEach::add);
		Assertions.assertEquals(expected, fromForEach, label + " forEach");

		var fromCtxForEach = new ArrayList<Integer>(expected.size());
		Persistents.forEach(vec, fromCtxForEach, ArrayList::add);
		Assertions.assertEquals(expected, fromCtxForEach, label + " Persistents.forEach");
	}

	@ParameterizedTest
	@MethodSource("families")
	public void testMapForEachMatchesEntrySet(Families f) {
		for (int n : new int[]{0, 5, 100}) {
			PMap<Integer, String> m = f.map().get();
			var expected = new HashMap<Integer, String>();
			for (int i = 0; i < n; i++) {
				m = m.plus(i, "v" + i);
				expected.put(i, "v" + i);
			}
			var fromForEach = new HashMap<Integer, String>();
			m.forEach(fromForEach::put);
			Assertions.assertEquals(expected, fromForEach, "forEach 内容须与 entrySet 一致, n=" + n);
			var target = m;
			Assertions.assertThrows(NullPointerException.class, () -> target.forEach(null));
		}

		// 强制哈希碰撞，覆盖 CHAMP/HAMT 冲突叶节点分支
		PMap<CollidingKey, String> collided = f.name().equals("myktt") ? MyKtMap.empty() : KtMap.empty();
		var expectedCollided = new HashMap<CollidingKey, String>();
		for (int i = 0; i < 8; i++) {
			var k = new CollidingKey(i);
			collided = collided.plus(k, "c" + i);
			expectedCollided.put(k, "c" + i);
		}
		var actualCollided = new HashMap<CollidingKey, String>();
		collided.forEach(actualCollided::put);
		Assertions.assertEquals(expectedCollided, actualCollided, "冲突叶节点 forEach 内容须一致");
		Assertions.assertEquals(new HashMap<>(collided), actualCollided);
	}

	@ParameterizedTest
	@MethodSource("families")
	public void testSetForEachMatchesIterator(Families f) {
		for (int n : new int[]{0, 5, 100}) {
			PSet<Integer> s = f.set().get();
			var expected = new HashSet<Integer>();
			for (int i = 0; i < n; i++) {
				s = s.plus(i);
				expected.add(i);
			}
			var fromForEach = new HashSet<Integer>();
			s.forEach(fromForEach::add);
			Assertions.assertEquals(expected, fromForEach, "forEach 内容须与 iterator 一致, n=" + n);
			var target = s;
			Assertions.assertThrows(NullPointerException.class, () -> target.forEach(null));
		}

		// 强制哈希碰撞，覆盖冲突叶节点分支
		PSet<CollidingKey> collided = f.name().equals("myktt") ? MyKtSet.empty() : KtSet.empty();
		var expectedCollided = new HashSet<CollidingKey>();
		for (int i = 0; i < 8; i++) {
			var k = new CollidingKey(i);
			collided = collided.plus(k);
			expectedCollided.add(k);
		}
		var actualCollided = new HashSet<CollidingKey>();
		collided.forEach(actualCollided::add);
		Assertions.assertEquals(expectedCollided, actualCollided, "冲突叶节点 forEach 内容须一致");
		Assertions.assertEquals(new HashSet<>(collided), actualCollided);
	}

	@ParameterizedTest
	@MethodSource("families")
	public void testMapVectorAndCopyToAndFromList(Families f) {
		for (int n : new int[]{0, 1, 31, 32, 33, 1024, 1057}) {
			PVector<Integer> vec = f.vector().get();
			var src = new ArrayList<Integer>(n);
			for (int i = 0; i < n; i++) {
				vec = vec.plus(i);
				src.add(i);
			}
			var expected = new ArrayList<Integer>(n);
			for (int i = 0; i < n; i++)
				expected.add(i * 2 + 1);

			var copied = new ArrayList<Integer>();
			Persistents.copyTo(vec, copied);
			Assertions.assertEquals(src, copied, "copyTo n=" + n);

			Assertions.assertEquals(expected, Persistents.mapVector(vec, v -> v * 2 + 1),
					"Persistents.mapVector n=" + n);
			Assertions.assertEquals(expected, Persistents.mapList(src, v -> v * 2 + 1),
					"Persistents.mapList n=" + n);
			var linked = new java.util.LinkedList<>(src);
			Assertions.assertEquals(expected, Persistents.mapList(linked, v -> v * 2 + 1),
					"Persistents.mapList(LinkedList) n=" + n);

			if (f.name().equals("myktt")) {
				var myVec = (MyKtVector<Integer>)vec;
				Assertions.assertEquals(expected, myVec.map(v -> v * 2 + 1), "MyKtVector.map n=" + n);
				Assertions.assertEquals(expected, MyKtVector.fromList(src, v -> v * 2 + 1), "MyKtVector.fromList n=" + n);
				if (n > 0) {
					Assertions.assertSame(myVec, MyKtVector.<Integer>empty().plusAll(myVec),
							"空 MyKtVector.plusAll(MyKtVector) 须零拷贝返回原快照 n=" + n);
				}
			}
		}
	}

	@ParameterizedTest
	@MethodSource("families")
	public void testMapValuesAndFromMapAndEmptyPlusAll(Families f) {
		for (int n : new int[]{0, 1, 16, 100}) {
			PMap<Integer, String> m = f.map().get();
			var src = new HashMap<Integer, String>();
			var expected = new HashMap<Integer, Integer>();
			for (int i = 0; i < n; i++) {
				var val = "v" + i;
				m = m.plus(i, val);
				src.put(i, val);
				expected.put(i, val.length() + i);
			}
			Assertions.assertEquals(expected, Persistents.mapMapValues(m, (k, v) -> v.length() + k),
					"Persistents.mapMapValues n=" + n);
			Assertions.assertEquals(expected, Persistents.mapMap(src, (k, v) -> v.length() + k),
					"Persistents.mapMap n=" + n);
			if (f.name().equals("myktt")) {
				var myMap = (MyKtMap<Integer, String>)m;
				Assertions.assertEquals(expected, myMap.mapValues((k, v) -> v.length() + k),
						"MyKtMap.mapValues n=" + n);
				Assertions.assertEquals(expected, MyKtMap.fromMap(src, (k, v) -> v.length() + k),
						"MyKtMap.fromMap n=" + n);
				if (n > 0) {
					Assertions.assertSame(myMap, MyKtMap.<Integer, String>empty().plusAll(myMap),
							"空 MyKtMap.plusAll(MyKtMap) 须零拷贝返回原快照 n=" + n);
				}
				var bulkState = Persistents.BULK;
				try {
					Persistents.BULK = true;
					Assertions.assertSame(myMap, myMap.plusAll(src),
							"MyKtMap.plusAll 全同实例(BULK)须返回自身 n=" + n);
					Assertions.assertSame(myMap, myMap.plusAll(myMap),
							"MyKtMap.plusAll 自身(BULK)须返回自身 n=" + n);
				} finally {
					Persistents.BULK = bulkState;
				}
			}
		}

		// 强制哈希碰撞，验证 MyKtMap.mapValues 覆盖冲突叶分支
		if (f.name().equals("myktt")) {
			MyKtMap<CollidingKey, String> collided = MyKtMap.empty();
			var expectedCollided = new HashMap<CollidingKey, String>();
			for (int i = 0; i < 8; i++) {
				var k = new CollidingKey(i);
				collided = (MyKtMap<CollidingKey, String>)collided.plus(k, "c" + i);
				expectedCollided.put(k, "c" + i + ":" + i);
			}
			var mapped = collided.mapValues((k, v) -> v + ":" + k.id);
			Assertions.assertEquals(expectedCollided, mapped, "冲突叶 MyKtMap.mapValues 须一致");

			MyKtSet<Integer> emptySet = MyKtSet.empty();
			MyKtSet<Integer> nonEmptySet = (MyKtSet<Integer>)emptySet.plus(1).plus(2);
			Assertions.assertSame(nonEmptySet, emptySet.plusAll(nonEmptySet),
					"空 MyKtSet.plusAll(MyKtSet) 须零拷贝返回原快照");
		}
	}

	// ===== 断言工具 =====

	private static void assertVectorEquals(List<Integer> model, PVector<Integer> v) {
		Assertions.assertEquals(model.size(), v.size(), "size");
		Assertions.assertEquals(model, v, "内容 equals（List 契约，方向1）");
		Assertions.assertEquals(v, model, "内容 equals（方向2，对称性）");
		Assertions.assertEquals(model.hashCode(), v.hashCode(), "hashCode 契约");
		Assertions.assertArrayEquals(model.toArray(), v.toArray(), "toArray");
		for (int i = 0; i < model.size(); i++)
			Assertions.assertEquals(model.get(i), v.get(i), "get(" + i + ")");
		var iterated = new ArrayList<Integer>();
		for (var e : v)
			iterated.add(e);
		Assertions.assertEquals(model, iterated, "迭代内容（无序差异在 List 不存在，须全序一致）");
	}

	private static void assertMapEquals(Map<Integer, String> model, PMap<Integer, String> m) {
		Assertions.assertEquals(model.size(), m.size(), "size");
		Assertions.assertEquals(model, m, "内容 equals（Map 契约，方向1）");
		Assertions.assertEquals(m, model, "内容 equals（方向2，对称性）");
		Assertions.assertEquals(model.hashCode(), m.hashCode(), "hashCode 契约");
		for (var e : model.entrySet()) {
			Assertions.assertEquals(e.getValue(), m.get(e.getKey()), "get(" + e.getKey() + ")");
			Assertions.assertTrue(m.containsKey(e.getKey()));
			Assertions.assertTrue(m.containsValue(e.getValue()));
		}
		Assertions.assertFalse(m.containsKey(-1));
		var entries = new HashMap<Integer, String>();
		for (var e : m.entrySet())
			entries.put(e.getKey(), e.getValue());
		Assertions.assertEquals(model, entries, "entrySet 迭代内容");
	}

	private static void assertSetEquals(Set<Integer> model, PSet<Integer> s) {
		Assertions.assertEquals(model.size(), s.size(), "size");
		Assertions.assertEquals(model, s, "内容 equals（Set 契约，方向1）");
		Assertions.assertEquals(s, model, "内容 equals（方向2，对称性）");
		Assertions.assertEquals(model.hashCode(), s.hashCode(), "hashCode 契约");
		for (var e : model)
			Assertions.assertTrue(s.contains(e), "contains(" + e + ")");
		Assertions.assertFalse(s.contains(-1));
	}
}
