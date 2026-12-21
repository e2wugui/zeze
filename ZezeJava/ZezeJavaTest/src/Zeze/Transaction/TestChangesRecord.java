package Zeze.Transaction;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.LogBean;
import demo.Module1.BValue;
import demo.Module1.tflush;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

@Fast
public class TestChangesRecord {
	private static ByteBuffer edit(@Nullable LogBean root) {
		var bb = ByteBuffer.Allocate();
		bb.WriteUInt(Changes.Record.Edit);
		bb.WriteUInt(root != null ? 1 : 0);
		if (root != null)
			root.encode(bb);
		return bb;
	}

	private static LogBean rootLog(int value) {
		var root = new LogBean(0, null);
		root.getVariablesOrNew().put(1, Map2TestSupport.intLog(1, value));
		return root;
	}

	@Test
	public void emptyAndSingleRootEditsApplyInPlace() {
		var table = new tflush();
		for (boolean hasRoot : new boolean[]{false, true}) {
			var input = edit(hasRoot ? rootLog(7) : null);
			var target = new BValue();
			((Bean)target).version(12);
			assertSame(target, table.applyChange(target, input));
			assertTrue(input.isEmpty());
			assertEquals(hasRoot ? 7 : 0, target.getInt_1());
			assertEquals(12, target.version());
		}
	}

	@Test
	public void putEditRemoveStatesApplyCorrectly() {
		var table = new tflush();
		var value = new BValue();
		value.setInt_1(3);
		var put = ByteBuffer.Allocate();
		put.WriteUInt(Changes.Record.Put);
		value.encode(put);
		var current = table.applyChange(null, put);
		assertTrue(put.isEmpty());
		assertEquals(3, requireNonNull(current).getInt_1());

		var editInput = edit(rootLog(7));
		assertSame(current, table.applyChange(current, editInput));
		assertTrue(editInput.isEmpty());
		assertEquals(7, current.getInt_1());

		var emptyEdit = edit(null);
		assertSame(current, table.applyChange(current, emptyEdit));
		assertTrue(emptyEdit.isEmpty());
		assertEquals(7, current.getInt_1());

		var remove = ByteBuffer.Allocate();
		remove.WriteUInt(Changes.Record.Remove);
		assertNull(table.applyChange(current, remove));
		assertTrue(remove.isEmpty());
	}

	@Test
	public void applyRejectsMalformedInputsAndInvalidTargets() {
		var table = new tflush();
		var previous = new BValue();
		previous.setInt_1(73);

		var malformedEdit = ByteBuffer.Allocate();
		malformedEdit.WriteUInt(Changes.Record.Edit);
		malformedEdit.WriteUInt(2);
		assertThrows(IllegalArgumentException.class, () -> table.applyChange(previous, malformedEdit));
		assertEquals(73, previous.getInt_1());

		assertThrows(IllegalStateException.class, () -> table.applyChange(previous, ByteBuffer.Allocate()));
		assertEquals(73, previous.getInt_1());

		var unknownChange = ByteBuffer.Allocate();
		unknownChange.WriteUInt(Changes.Record.Edit + 1);
		assertThrows(IllegalArgumentException.class, () -> table.applyChange(previous, unknownChange));
		assertEquals(73, previous.getInt_1());

		assertThrows(IllegalStateException.class, () -> table.applyChange(null, edit(rootLog(1))));

		var managed = new BValue();
		Map2TestSupport.attach(managed);
		assertThrows(IllegalArgumentException.class, () -> table.applyChange(managed, edit(rootLog(1))));
	}

	@Test
	public void directDeltaRejectsManagedTargetsBeforeReading() {
		var value = new BValue();
		var targets = new Bean[]{value, value.getList9(), value.getMap11(), value.getSet10(), value.getDynamic14()};
		Map2TestSupport.attach(value);
		for (var target : targets) {
			assertTrue(target.isManaged());
			var input = ByteBuffer.Allocate();
			if (target == value)
				rootLog(7).encode(input);
			else
				input.WriteByte(0); // 合法的空增量也必须经过受管检查。
			int start = input.getReadIndex();
			assertThrows(IllegalStateException.class, () -> target.applyDelta(input));
			assertEquals(start, input.getReadIndex());
			assertThrows(IllegalStateException.class, () -> target.applyDelta(0x10 | ByteBuffer.BEAN, input));
			assertEquals(start, input.getReadIndex());
		}
	}

	@Test
	public void staleRootsDoNotReplaceTheCurrentPutOrEdit() throws Exception {
		var app = Map2TestSupport.newApp("changesRecordRoots");
		try {
			var table = (tflush)requireNonNull(app.getTable("demo_Module1_tflush"));
			var old = new AtomicReference<BValue>();
			var fresh = new BValue();
			var phase = new AtomicInteger();
			var callbacks = new AtomicInteger();
			table.getChangeListenerMap().addListener((key, record) -> {
				if (phase.get() == 0)
					return;
				var encoded = ByteBuffer.Allocate();
				record.encode(encoded);
				assertSame(fresh, record.getValue());
				if (phase.get() == 1) {
					assertEquals(Changes.Record.Put, record.getState());
					assertNull(record.getLogBean());
					var applied = table.applyChange(null, encoded);
					assertTrue(encoded.isEmpty());
					assertEquals(30, requireNonNull(applied).getInt_1());
				} else {
					assertEquals(Changes.Record.Edit, record.getState());
					assertSame(fresh, requireNonNull(record.getLogBean()).getThis());
					var follower = new BValue();
					follower.setInt_1(30);
					assertSame(follower, table.applyChange(follower, encoded));
					assertTrue(encoded.isEmpty());
					assertEquals(40, follower.getInt_1());
				}
				callbacks.incrementAndGet();
			});
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var value = table.getOrAdd(1L);
				value.setInt_1(1);
				old.set(value);
				return Procedure.Success;
			}, "seed").call());
			phase.set(1);
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.get(1L);
				requireNonNull(old.get()).setInt_1(10);
				table.put(1L, fresh);
				requireNonNull(old.get()).setInt_1(20);
				fresh.setInt_1(30);
				return Procedure.Success;
			}, "replaceRoot").call());
			phase.set(2);
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				assertSame(fresh, table.get(1L));
				requireNonNull(old.get()).setInt_1(99);
				fresh.setInt_1(40);
				return Procedure.Success;
			}, "editCurrentAndStaleRoots").call());
			assertEquals(2, callbacks.get());
		} finally {
			app.stop();
		}
	}
}
