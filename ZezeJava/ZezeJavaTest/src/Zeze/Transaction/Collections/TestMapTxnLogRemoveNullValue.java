package Zeze.Transaction.Collections;

import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.pcollections.Empty;
import org.pcollections.TreePMap;

/** Map 和 SortedMap 事务日志按键值对删除时，null 值应返回 false。 */
@Fast
public class TestMapTxnLogRemoveNullValue {

	@Test
	public void testMapRemoveNullValue() {
		var meta = Map1Meta.get(Long.class, Long.class);
		var log = new TrackedMapTxnLog<Long, Long>(new PMap1<>(meta), Empty.map());
		log.put(1L, 1L);
		Assertions.assertFalse(log.remove(1L, null), "null值删除须安静返回false（旧：NPE）");
		Assertions.assertFalse(log.remove(999L, null), "不存在key+null同样false");
		Assertions.assertTrue(log.remove(1L, 1L), "正常删除不受影响");
		Assertions.assertEquals(0, log.getValue().size());
	}

	@Test
	public void testSortedMapRemoveNullValue() {
		var meta = SortedMap1Meta.get(Long.class, Long.class);
		var log = new TrackedSortedMapTxnLog<Long, Long>(new PSortedMap1<>(meta), TreePMap.empty());
		log.put(1L, 1L);
		Assertions.assertFalse(log.remove(1L, null), "null值删除须安静返回false（旧：NPE）");
		Assertions.assertFalse(log.remove(999L, null), "不存在key+null同样false");
		Assertions.assertTrue(log.remove(1L, 1L), "正常删除不受影响");
		Assertions.assertEquals(0, log.getValue().size());
	}
}
