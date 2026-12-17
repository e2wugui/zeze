package Zeze.Transaction;

import Zeze.Builtin.Provider.BLoad;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.CollOne;
import Zeze.Transaction.Collections.LogOne;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestCollOneFollowerApply {
	@Test
	public void testApplyDeltaInitRootInfo() {
		var record = new Record(null) {
			@Override
			public Table getTable() {
				throw new UnsupportedOperationException();
			}

			@Override
			public Object getObjectKey() {
				throw new UnsupportedOperationException();
			}

			@Override
			public void setDirty() {
			}

			@Override
			public IGlobalAgent.AcquireResult acquire(int state, boolean fresh, boolean noWait) {
				throw new UnsupportedOperationException();
			}

			@Override
			public void commit(RecordAccessed accessed) {
			}
		};

		var parent = new BLoad();
		var collOne = new CollOne<>(new BLoad(), BLoad::new);
		var rootInfo = new Record.RootInfo(record, new TableKey(1, "TestCollOneFollowerApply"));
		collOne.initRootInfo(rootInfo, parent);
		assertTrue(collOne.isManaged());

		var newValue = new BLoad();
		newValue.setOnline(77);
		var log = new LogOne<>(parent, 0, collOne, newValue);
		var bb = ByteBuffer.Allocate();
		log.encode(bb);
		collOne.applyDelta(bb);

		assertTrue(bb.isEmpty());
		assertTrue(collOne.getValue().isManaged());
		assertEquals(77, collOne.getValue().getOnline());
	}
}
