package Zeze.Transaction.Collections;

import java.util.Map;

import Zeze.Transaction.ChangeCaptureMode;
import Zeze.Transaction.Map2TestSupport;
import Zeze.Transaction.Savepoint;
import demo.Bean1;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestMapLogSavepoints {
	@Test
	public void equalReplacementsUseIdentityOnlyForBeanValues() {
		checkEqual(new PMap1<>(Integer.class, String.class), "one", new String("one"), false);
		checkEqual(new PSortedMap1<>(Integer.class, String.class), "one", new String("one"), false);
		checkEqual(new PMap2<>(Integer.class, Bean1.class), new Bean1(), new Bean1(), true);
		checkEqual(new PSortedMap2<>(Integer.class, Bean1.class), new Bean1(), new Bean1(), true);
	}

	@SuppressWarnings("unchecked")
	private static <V, M extends Collection & Map<Integer, V>> void checkEqual(
			M map, V first, V replacement, boolean byIdentity) {
		assertNotSame(first, replacement);
		assertEquals(first, replacement);
		map.put(1, first);
		var log = (MapTxnLogBase<Integer, V, ?>)map.createLog(ChangeCaptureMode.DELTA);
		Map2TestSupport.attach(map);
		var parent = new Savepoint();
		parent.putLog(log);
		var child = log.beginSavepoint();
		child.put(1, replacement);
		var changes = requireNonNull(child.delta()).getModified();
		if (byIdentity)
			assertSame(replacement, requireNonNull(changes).get(1));
		else
			assertNull(changes);
		child.putAll(Map.of(1, first));
		child.endSavepoint(parent);
		var merged = requireNonNull(log.delta()).getModified();
		if (byIdentity) {
			assertSame(first, log.get(1));
			assertSame(first, requireNonNull(merged).get(1));
		} else
			assertNull(merged);
	}

	@Test
	public void nestedClearAndReinsertUseTheSameRulesForBothMaps() {
		for (var mode : ChangeCaptureMode.values()) {
			check(new PMap1<>(Integer.class, Integer.class), mode);
			check(new PSortedMap1<>(Integer.class, Integer.class), mode);
		}
	}

	@SuppressWarnings("unchecked")
	private static <M extends Collection & Map<Integer, Integer>> void check(M map, ChangeCaptureMode mode) {
		map.put(1, 10);
		var log = (MapTxnLogBase<Integer, Integer, ?>)map.createLog(mode);
		Map2TestSupport.attach(map);
		var parent = new Savepoint();
		parent.putLog(log);

		log.put(1, 10);
		log.putAll(Map.of(1, 10));
		assertFalse(log.remove(1, 11));
		assertEquals(mode == ChangeCaptureMode.DELTA, log.hasDelta());
		if (log.hasDelta())
			assertNull(requireNonNull(log.delta()).getModified());

		log.put(2, 20);
		var child = log.beginSavepoint();
		assertEquals(log.hasDelta(), child.hasDelta());
		child.clear();
		child.putAll(Map.of(2, 22, 3, 30));
		assertTrue(child.remove(3, 30));
		assertEquals(Map.of(1, 10, 2, 20), log.getValue());
		if (log.hasDelta())
			assertEquals(Map.of(2, 20), requireNonNull(log.delta()).getModified());

		child.endSavepoint(parent);
		assertEquals(Map.of(2, 22), log.getValue());
		if (log.hasDelta()) {
			var modified = requireNonNull(requireNonNull(log.delta()).getModified());
			assertEquals(3, modified.size());
			assertTrue(modified.containsKey(1));
			assertNull(modified.get(1));
			assertEquals(22, modified.get(2));
			assertTrue(modified.containsKey(3));
			assertNull(modified.get(3));
		}
	}
}
