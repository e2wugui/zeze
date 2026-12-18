package Zeze.Transaction;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.LinkedHashMap;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.LogBean;
import Zeze.Transaction.Collections.LogSortedMap2;
import Zeze.Transaction.Collections.LogSortedMapDelta;
import Zeze.Transaction.Collections.Map2DeltaTestSupport;
import Zeze.Transaction.Collections.PSortedMap1;
import Zeze.Transaction.Collections.PSortedMap2;
import demo.Module1.BValue;
import demo.ModuleGTable.Bean1;
import harness.Fast;
import org.junit.jupiter.api.Test;

@Fast
public class TestSortedMapEquivalentKeysReplay {
	private static PSortedMap2<String, BValue> newCaseInsensitiveBeanMap() {
		var map = new PSortedMap2<String, BValue>(String.class, BValue.class);
		Map2DeltaTestSupport.initSortedMap(map, org.pcollections.TreePMap.empty(String.CASE_INSENSITIVE_ORDER));
		return map;
	}

	private static PSortedMap1<String, Integer> newCaseInsensitiveValueMap() {
		var map = new PSortedMap1<String, Integer>(String.class, Integer.class);
		Map2DeltaTestSupport.initSortedMap(map, org.pcollections.TreePMap.empty(String.CASE_INSENSITIVE_ORDER));
		return map;
	}

	@Test
	@SuppressWarnings("unchecked")
	public void removalWithEquivalentDecimalKeySurvivesReplay() {
		var leader = new PSortedMap1<BigDecimal, Integer>(BigDecimal.class, Integer.class);
		var log = (LogSortedMapDelta<BigDecimal, Integer>)leader.createLog(ChangeCaptureMode.DELTA);
		log.put(new BigDecimal("1.0"), 10);
		assertEquals(10, log.remove(new BigDecimal("1.00")));
		log.commit();

		var input = encode(log);
		var follower = new PSortedMap1<BigDecimal, Integer>(BigDecimal.class, Integer.class);
		follower.applyDelta(input);
		assertTrue(input.isEmpty());
		assertTrue(leader.isEmpty());
		assertTrue(follower.isEmpty(), "Replay must preserve deletion of the equivalent key");
	}

	@Test
	@SuppressWarnings("unchecked")
	public void latestReplacementWithEquivalentDecimalKeySurvivesReplay() {
		var leader = new PSortedMap1<BigDecimal, Integer>(BigDecimal.class, Integer.class);
		var log = (LogSortedMapDelta<BigDecimal, Integer>)leader.createLog(ChangeCaptureMode.DELTA);
		log.put(new BigDecimal("1.00"), 10);
		assertEquals(10, log.put(new BigDecimal("1.0"), 20));
		log.commit();

		var input = encode(log);
		var follower = new PSortedMap1<BigDecimal, Integer>(BigDecimal.class, Integer.class);
		follower.applyDelta(input);
		assertTrue(input.isEmpty());
		assertEquals(1, follower.size());
		assertEquals(20, leader.get(new BigDecimal("1")));
		assertEquals(20, follower.get(new BigDecimal("1")), "Replay must retain the last replacement");
	}

	@Test
	@SuppressWarnings("unchecked")
	public void reinsertionWithEquivalentDecimalKeySurvivesReplay() {
		var leader = new PSortedMap1<BigDecimal, Integer>(BigDecimal.class, Integer.class);
		leader.put(new BigDecimal("1.0"), 10);
		var follower = leader.copy();
		var log = (LogSortedMapDelta<BigDecimal, Integer>)leader.createLog(ChangeCaptureMode.DELTA);
		assertEquals(10, log.remove(new BigDecimal("1.00")));
		log.put(new BigDecimal("1.000"), 20);
		log.commit();

		var input = encode(log);
		follower.applyDelta(input);
		assertTrue(input.isEmpty());
		assertEquals(1, follower.size());
		assertEquals(20, follower.get(new BigDecimal("1")));
	}

	@Test
	@SuppressWarnings("unchecked")
	public void nestedRemovalWithEquivalentDecimalKeySurvivesReplay() {
		var leader = new PSortedMap1<BigDecimal, Integer>(BigDecimal.class, Integer.class);
		var log = (LogSortedMapDelta<BigDecimal, Integer>)leader.createLog(ChangeCaptureMode.DELTA);
		log.put(new BigDecimal("1.0"), 10);
		Map2TestSupport.attach(leader);
		var savepoint = new Savepoint();
		savepoint.putLog(log);
		var nested = (LogSortedMapDelta<BigDecimal, Integer>)log.beginSavepoint();
		assertEquals(10, nested.remove(new BigDecimal("1.00")));
		nested.endSavepoint(savepoint);
		log.commit();

		var input = encode(log);
		var follower = new PSortedMap1<BigDecimal, Integer>(BigDecimal.class, Integer.class);
		follower.applyDelta(input);
		assertTrue(input.isEmpty());
		assertTrue(leader.isEmpty());
		assertTrue(follower.isEmpty(), "Merged savepoint must preserve deletion of the equivalent key");
	}

	@Test
	public void beanRemovalWithEquivalentDecimalKeySurvivesReplay() {
		var leader = new PSortedMap2<BigDecimal, Bean1>(BigDecimal.class, Bean1.class);
		var bean = new Bean1();
		bean.setIntVar(10);
		leader.put(new BigDecimal("1.0"), bean);
		var log = Map2DeltaTestSupport.sorted(leader,
			delta -> assertEquals(bean, delta.remove(new BigDecimal("1.00"))));
		assertTrue(log.getModified().containsKey(new BigDecimal("1.000")), "tombstone 键等价（比较器折叠）必须命中");

		var input = encode(log);
		var follower = new PSortedMap2<BigDecimal, Bean1>(BigDecimal.class, Bean1.class);
		follower.put(new BigDecimal("1.0"), new Bean1());
		follower.applyDelta(input);
		assertTrue(input.isEmpty());
		assertTrue(leader.isEmpty());
		assertTrue(follower.isEmpty(), "Bean map replay must preserve deletion of the equivalent key");
	}

	@Test
	public void beanChangesWithEquivalentDecimalKeysSurviveEncodingAndReplay() {
		var leader = new PSortedMap2<BigDecimal, BValue>(BigDecimal.class, BValue.class);
		var value = new BValue();
		leader.put(new BigDecimal("1.0"), value);
		var follower = new PSortedMap2<BigDecimal, BValue>(BigDecimal.class, BValue.class);
		follower.put(new BigDecimal("1.00"), new BValue());
		assertBeanChangeReplay(leader, follower, new BigDecimal("1.000"));
	}

	@Test
	public void beanChangesUseTheValuesCustomComparator() {
		var leader = newCaseInsensitiveBeanMap();
		leader.put("Alpha", new BValue());
		var follower = newCaseInsensitiveBeanMap();
		follower.put("ALPHA", new BValue());
		assertBeanChangeReplay(leader, follower, "alpha");
	}

	private static <K extends Comparable<K>> void assertBeanChangeReplay(
		PSortedMap2<K, BValue> leader, PSortedMap2<K, BValue> follower, K equivalentKey) {
		var value = leader.get(equivalentKey);
		requireNonNull(value).setLong2(7);
		var change = new LogBean(0, value);
		var field = Map2TestSupport.longLog(2, 7);
		change.getVariablesOrNew().put(2, field);
		@SuppressWarnings("unchecked")
		var log = (LogSortedMap2<K, BValue>)Map2TestSupport.collect(leader, change);
		assertEquals(1, log.getChangedWithKey().size());
		assertSame(change, log.getChangedWithKey().get(equivalentKey),
			"原位修改索引须使用底层映射的键等价关系");

		var followerValue = follower.get(equivalentKey);
		var input = encode(log);
		follower.applyDelta(input);
		assertTrue(input.isEmpty());
		assertSame(followerValue, follower.get(equivalentKey), "回放须原位编辑已有 Bean");
		assertEquals(value.getLong2(), requireNonNull(followerValue).getLong2());
		assertEquals(1, follower.size());
		assertTrue(log.getModified().isEmpty(), "原位编辑的编码不得改变为完整替换");
	}

	@Test
	public void putAllEquivalentKeysRecordsTheFinalValue() {
		for (boolean priorReplacement : new boolean[]{false, true}) {
			var leader = new PSortedMap1<BigDecimal, Integer>(BigDecimal.class, Integer.class);
			leader.put(new BigDecimal("1"), 10);
			var follower = leader.copy();
			@SuppressWarnings("unchecked")
			var log = (LogSortedMapDelta<BigDecimal, Integer>)leader.createLog(ChangeCaptureMode.DELTA);
			if (priorReplacement)
				log.put(new BigDecimal("1.000"), 20);
			var input = new LinkedHashMap<BigDecimal, Integer>();
			input.put(new BigDecimal("1.0"), 30);
			input.put(new BigDecimal("1.00"), 10);
			log.putAll(input);
			assertEquals(10, log.get(new BigDecimal("1")));
			var modified = log.getModified();
			if (priorReplacement)
				assertEquals(10, requireNonNull(modified).get(new BigDecimal("1")));
			else
				assertTrue(modified == null || modified.isEmpty(), "恢复旧值不得留下中间输入的替换日志");
			log.commit();
			var wire = encode(log);
			follower.applyDelta(wire);
			assertTrue(wire.isEmpty());
			assertEquals(leader.get(new BigDecimal("1")), follower.get(new BigDecimal("1")));
		}
	}

	@Test
	public void clearAndCopyPreserveCustomComparator() {
		checkValueComparator();
		checkBeanComparator();
	}

	private static void checkValueComparator() {
		var values = newCaseInsensitiveValueMap();
		values.put("Alpha", 1);
		var valueCopy = values.copy();
		assertSame(String.CASE_INSENSITIVE_ORDER, valueCopy.comparator());
		assertEquals(1, valueCopy.get("ALPHA"));
		@SuppressWarnings("unchecked")
		var log = (LogSortedMapDelta<String, Integer>)values.createLog(ChangeCaptureMode.DELTA);
		log.clear();
		assertSame(String.CASE_INSENSITIVE_ORDER, log.getValue().comparator());
		log.put("Beta", 2);
		log.put("BETA", 3);
		assertEquals(1, log.getValue().size());
		log.commit();
		var wire = encode(log);
		valueCopy.applyDelta(wire);
		assertTrue(wire.isEmpty());
		assertEquals(3, values.get("beta"));
		assertEquals(3, valueCopy.get("beta"));
		assertEquals(1, valueCopy.size());
		values.clear();
		assertSame(String.CASE_INSENSITIVE_ORDER, values.comparator());
		values.put("Gamma", 4);
		values.put("GAMMA", 5);
		assertEquals(1, values.size());

	}

	private static void checkBeanComparator() {
		var beans = newCaseInsensitiveBeanMap();
		var value = new BValue();
		requireNonNull(value).setLong2(7);
		beans.put("Alpha", value);
		var beanCopy = beans.copy();
		assertSame(String.CASE_INSENSITIVE_ORDER, beanCopy.comparator());
		assertEquals(7, requireNonNull(beanCopy.get("ALPHA")).getLong2());
		assertNotSame(value, beanCopy.get("alpha"), "Bean copy 仍须深拷贝");
		assertEquals("Alpha", requireNonNull(beanCopy.get("alpha")).mapKey());
		var follower = newCaseInsensitiveBeanMap();
		follower.put("ALPHA", new BValue());
		assertBeanChangeReplay(beanCopy, follower, "alpha");
		beans.clear();
		assertSame(String.CASE_INSENSITIVE_ORDER, beans.comparator());
		beans.put("Beta", new BValue());
		beans.put("BETA", new BValue());
		assertEquals(1, beans.size());
	}

	private static ByteBuffer encode(Zeze.Transaction.Collections.LogCollection<?> state) {
		return encode(state.getSourceBean().createLogBean(state));
	}

	private static ByteBuffer encode(Log log) {
		var buffer = ByteBuffer.Allocate();
		log.encode(buffer);
		return ByteBuffer.Wrap(buffer.Copy());
	}
}
