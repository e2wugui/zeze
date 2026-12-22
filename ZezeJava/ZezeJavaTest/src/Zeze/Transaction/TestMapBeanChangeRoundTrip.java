package Zeze.Transaction;

import java.util.Map;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.List2Change;
import Zeze.Transaction.Collections.PList2;
import Zeze.Transaction.Collections.PMap2;
import Zeze.Transaction.Collections.PSortedMap2;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestMapBeanChangeRoundTrip {
	private record Fixture(Bean container, Map<String, BValue> map) {
	}

	private static Fixture fixture(boolean sorted, String key) {
		if (sorted) {
			var map = new PSortedMap2<String, BValue>(String.class, BValue.class);
			map.put(key, new BValue());
			return new Fixture(map, map);
		}
		var map = new PMap2<String, BValue>(String.class, BValue.class);
		map.put(key, new BValue());
		return new Fixture(map, map);
	}

	private static BeanChange change(Fixture fixture, String key, long value) {
		var bean = fixture.map.get(key);
		bean.setLong2(value);
		var log = fixture.container.createChange(null);
		assertTrue(ChangeTestSupport.attach(log, fixture.container, beanLog(bean, value)));
		return log;
	}

	private static BeanChange beanLog(BValue bean, long value) {
		var beanLog = new BeanChange(0, bean);
		var fieldLog = Map2TestSupport.longLog(2, value);
		ChangeTestSupport.addField(beanLog, fieldLog);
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
			var log = change(source, "k", 7);
			var follower = fixture(sorted, "k");
			var oldBean = follower.map.get("k");
			Map2TestSupport.apply(follower.container, log);
			assertSame(oldBean, follower.map.get("k"));
			assertEquals(7, oldBean.getLong2());

			log = change(source, "k", 11);
			Map2TestSupport.apply(follower.container, log);
			assertSame(oldBean, follower.map.get("k"));
			assertEquals(11, oldBean.getLong2());
		}
	}

	@Test
	public void canonicalEncodingDoesNotReconsultTheSourceMap() {
		for (boolean sorted : new boolean[]{false, true}) {
			var source = fixture(sorted, "k");
			var log = change(source, "k", 7);
			var before = encode(log).Copy();
			var replacement = new BValue();
			replacement.setLong2(13);
			source.map.put("k", replacement);
			assertArrayEquals(before, encode(log).Copy(),
				"encoding a canonical payload must not rebuild its keyed changes from a later source value");
			var follower = fixture(sorted, "k");
			Map2TestSupport.apply(follower.container, log);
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
		ChangeTestSupport.attach(sourceLog, source, beanLog(source.get(0), 7));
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
		ChangeTestSupport.attach(sourceLog, source, beanLog(source.get(0), 7));
		var before = encode(sourceLog).Copy();
		assertEquals(1, sourceLog.getChangedCount());
		var replacement = new BValue();
		replacement.setLong2(13);
		source.set(0, replacement);
		assertArrayEquals(before, encode(sourceLog).Copy());
		var follower = list();
		Map2TestSupport.apply(follower, sourceLog);
		assertEquals(7, follower.get(0).getLong2());
	}
}
