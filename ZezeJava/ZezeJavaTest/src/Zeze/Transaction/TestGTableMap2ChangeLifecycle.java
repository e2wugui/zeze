package Zeze.Transaction;

import Zeze.Transaction.Collections.ChangeFixture;

import Zeze.Transaction.Collections.TrackedMapTxnLog;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.Map2Change;
import Zeze.Transaction.GTable.BeanMap1;
import Zeze.Transaction.GTable.BeanMap2;
import Zeze.Transaction.GTable.GTable1;
import Zeze.Transaction.GTable.GTable2;
import demo.Game.BItem;
import demo.Game.BItemReadOnly;
import harness.Fast;
import org.junit.jupiter.api.Test;

/** Exercise the actual source collection chain through a GTable row and its inner map. */
@Fast
public class TestGTableMap2ChangeLifecycle {
	private static byte[] encode(Change log) {
		var out = ByteBuffer.Allocate();
		log.encode(out);
		return out.Copy();
	}

	@Test
	@SuppressWarnings("unchecked")
	public void beanCellEditBuildsBothCanonicalMapLayersAndReplaysInPlace() {
		var factory = GTable2.<Long, String, BItem, BItemReadOnly>getFactory(Long.class, String.class, BItem.class);
		var source = new GTable2<Long, String, BItem, BItemReadOnly>(factory);
		var sourceValue = new BItem();
		sourceValue.setCount(7); // committed scalar value; collect receives its corresponding field intent below
		source.put(1L, "column", sourceValue);
		var outer = source.getPMap2();
		Map2TestSupport.attach(outer);
		var changes = Map2TestSupport.changes(outer, new Savepoint());
		changes.collect(Map2TestSupport.intLog(sourceValue, 2, 7));
		var outerLog = (Map2Change<Long, BeanMap2<String, BItem, BItemReadOnly>>)changes.getOrCreateBeanChange(outer);
		var rowLog = requireNonNull(ChangeFixture.changedSnapshot(outerLog).get(1L));
		var innerLog = (Map2Change<String, BItem>)requireNonNull(rowLog.getVariableChange(1));
		assertSame(outerLog, changes.getOrCreateBeanChange(outer));
		assertSame(innerLog, changes.getOrCreateBeanChange(requireNonNull(outer.get(1L)).getPMap2()));
		assertEquals(1, ChangeFixture.changedSnapshot(innerLog).size());
		assertTrue(ChangeFixture.modifiedSnapshot(outerLog).isEmpty());
		assertTrue(ChangeFixture.modifiedSnapshot(innerLog).isEmpty());
		var encoded = encode(outerLog);
		assertArrayEquals(encoded, encode(outerLog));

		var input = ByteBuffer.Wrap(encoded);
		var follower = new GTable2<Long, String, BItem, BItemReadOnly>(factory);
		var oldValue = new BItem();
		oldValue.setCount(5);
		follower.put(1L, "column", oldValue);
		var oldRow = follower.getPMap2().get(1L);
		follower.getPMap2().applyDelta(input);
		assertTrue(input.isEmpty());
		assertSame(oldRow, follower.getPMap2().get(1L));
		assertSame(oldValue, follower.get(1L, "column"));
		assertEquals(7, oldValue.getCount());
	}

	@Test
	@SuppressWarnings("unchecked")
	public void scalarRowMapStillExportsThroughTheCanonicalOuterMap() {
		var factory = GTable1.getFactory(Long.class, String.class, Integer.class);
		var source = new GTable1<Long, String, Integer>(factory);
		source.put(1L, "column", 5);
		var outer = source.getPMap2();
		Map2TestSupport.attach(outer);
		var row = requireNonNull(outer.get(1L));
		var inner = row.getPMap1();
		var innerLog = (TrackedMapTxnLog<String, Integer>)inner.createLog(ChangeCaptureMode.DELTA);
		innerLog.put("column", 42);
		innerLog.commit();
		var finalSavepoint = new Savepoint();
		finalSavepoint.putLog(innerLog);
		var changes = Map2TestSupport.changes(outer, finalSavepoint);
		changes.collect(innerLog);
		var outerLog = (Map2Change<Long, BeanMap1<String, Integer>>)changes.getOrCreateBeanChange(outer);
		assertEquals(1, ChangeFixture.changedSnapshot(outerLog).size());
		assertTrue(ChangeFixture.modifiedSnapshot(outerLog).isEmpty());
		var input = ByteBuffer.Wrap(encode(outerLog));
		var follower = new GTable1<Long, String, Integer>(factory);
		follower.put(1L, "column", 5);
		var oldRow = follower.getPMap2().get(1L);
		follower.getPMap2().applyDelta(input);
		assertTrue(input.isEmpty());
		assertSame(oldRow, follower.getPMap2().get(1L));
		assertEquals(42, follower.get(1L, "column"));
	}
}
