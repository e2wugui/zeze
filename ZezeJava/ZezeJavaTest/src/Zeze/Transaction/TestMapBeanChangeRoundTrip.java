package Zeze.Transaction;

import java.util.Map;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.BeanChange;
import Zeze.Transaction.Collections.List2Change;
import Zeze.Transaction.Collections.Map2Change;
import Zeze.Transaction.Collections.SortedMap2Change;
import Zeze.Transaction.Collections.PList2;
import Zeze.Transaction.Collections.PMap2;
import Zeze.Transaction.Collections.PSortedMap2;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

@Fast
public class TestMapBeanChangeRoundTrip {
	private static final class Fixture {
		private final Bean container;
		private final Map<String, BValue> map;
		private final BeanChange log;

		Fixture(Bean container, Map<String, BValue> map, BeanChange log) {
			this.container = container;
			this.map = map;
			this.log = log;
		}
	}

	private static Fixture fixture(boolean sorted, String key) {
		if (sorted) {
			var map = new PSortedMap2<String, BValue>(String.class, BValue.class);
			map.put(key, new BValue());
			return new Fixture(map, map, Map2TestSupport.wireChange(map));
		}
		var map = new PMap2<String, BValue>(String.class, BValue.class);
		map.put(key, new BValue());
		return new Fixture(map, map, Map2TestSupport.wireChange(map));
	}

	@SuppressWarnings("unchecked")
	private static Map<String, BeanChange> index(BeanChange log) {
		return log instanceof Map2Change<?, ?> ? ((Map2Change<String, BValue>)log).getChangedWithKey()
			: ((SortedMap2Change<String, BValue>)log).getChangedWithKey();
	}

	private static void change(Fixture fixture, String key, long value) {
		var bean = fixture.map.get(key);
		bean.setLong2(value);
		index(fixture.log).put(key, beanLog(bean, value));
	}

	private static BeanChange beanLog(BValue bean, long value) {
		var beanLog = new BeanChange(0, bean);
		var fieldLog = Map2TestSupport.longLog(2, value);
		beanLog.getVariablesOrNew().put(2, fieldLog);
		return beanLog;
	}

	private static ByteBuffer encode(Change log) {
		var bb = ByteBuffer.Allocate();
		log.encode(bb);
		return ByteBuffer.Wrap(bb.Copy());
	}

	@Test
	public void inPlaceMapDeltaPreservesExistingBeanInstance() {
		for (boolean sorted : new boolean[]{false, true}) {
			var source = fixture(sorted, "k");
			change(source, "k", 7);
			var follower = fixture(sorted, "k");
			var oldBean = follower.map.get("k");
			Map2TestSupport.apply(follower.container, source.log);
			assertSame(oldBean, follower.map.get("k"));
			assertEquals(7, oldBean.getLong2());

			change(source, "k", 11);
			Map2TestSupport.apply(follower.container, source.log);
			assertSame(oldBean, follower.map.get("k"));
			assertEquals(11, oldBean.getLong2());
		}
	}

	@Test
	public void canonicalEncodingDoesNotReconsultTheSourceMap() {
		for (boolean sorted : new boolean[]{false, true}) {
			var source = fixture(sorted, "k");
			change(source, "k", 7);
			var before = encode(source.log).Copy();
			assertEquals(1, index(source.log).size());
			var replacement = new BValue();
			replacement.setLong2(13);
			source.map.put("k", replacement);
			assertArrayEquals(before, encode(source.log).Copy(),
				"encoding a canonical payload must not rebuild its keyed changes from a later source value");
			var follower = fixture(sorted, "k");
			Map2TestSupport.apply(follower.container, source.log);
			assertEquals(7, follower.map.get("k").getLong2());
		}
	}

	private static PList2<BValue> list() {
		var list = new PList2<BValue>(BValue.class);
		list.add(new BValue());
		list.add(new BValue());
		return list;
	}

	@SuppressWarnings("unchecked")
	private static List2Change<BValue> listLog(PList2<BValue> list) {
		return (List2Change<BValue>)list.createChange(null);
	}

	@Test
	public void inPlaceListDeltaPreservesExistingBeanInstance() {
		var source = list();
		var sourceLog = listLog(source);
		sourceLog.addChild(source, beanLog(source.get(0), 7));
		var follower = list();
		var oldBean = follower.get(0);
		Map2TestSupport.apply(follower, sourceLog);
		assertSame(oldBean, follower.get(0));
		assertEquals(7, oldBean.getLong2());
	}

	@Test
	public void canonicalListEncodingDoesNotReconsultTheSourceList() {
		var source = list();
		var sourceLog = listLog(source);
		sourceLog.addChild(source, beanLog(source.get(0), 7));
		var before = encode(sourceLog).Copy();
		assertEquals(1, sourceLog.getChanged().size());
		var replacement = new BValue();
		replacement.setLong2(13);
		source.set(0, replacement);
		assertArrayEquals(before, encode(sourceLog).Copy());
		var follower = list();
		Map2TestSupport.apply(follower, sourceLog);
		assertEquals(7, follower.get(0).getLong2());
	}
}
