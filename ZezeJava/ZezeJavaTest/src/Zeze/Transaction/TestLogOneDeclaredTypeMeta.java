package Zeze.Transaction;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Collections.CollOne;
import Zeze.Transaction.Collections.LogBean;
import Zeze.Transaction.Collections.LogOne;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** 验证 CollOne 的整值替换与原位增量复现，原位修改须保留目标子类实例。 */
@Fast
public class TestLogOneDeclaredTypeMeta {

	public static class BeanBase extends Bean {
		public int x;

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteTag(0, 1, IByteBuffer.INTEGER);
			bb.WriteInt(x);
			bb.WriteByte(0);
		}

		@Override
		public void decode(IByteBuffer bb) {
			int tag = bb.ReadByte();
			if (bb.ReadTagSize(tag) == 1) {
				x = bb.ReadInt(tag);
				bb.ReadTagSize(tag = bb.ReadByte());
			} else
				x = 0;
			bb.skipAllUnknownFields(tag);
		}

		@Override
		protected boolean applyDeltaField(int varId, int tag, IByteBuffer bb) {
			if (varId == 1) {
				x = bb.ReadInt(tag);
				return true;
			}
			return false;
		}

		@Override
		public Bean copy() {
			var c = new BeanBase();
			c.x = x;
			return c;
		}
	}

	public static class BeanSub extends BeanBase {
	}

	private static Record.RootInfo newRootInfo() {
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
		return new Record.RootInfo(record, new TableKey(1, "TestLogOneType"));
	}

	@Test
	public void testReplaceApplyDeltaUsesDeclaredFactory() {
		var parent = new BeanBase();
		var sub = new BeanSub();
		sub.x = 42;
		var collOne = new CollOne<>((BeanBase)sub, BeanBase::new);
		collOne.initRootInfo(newRootInfo(), parent);

		@SuppressWarnings("unchecked")
		var log = (LogOne<BeanBase>)collOne.createLog(ChangeCaptureMode.DELTA);
		var bb = ByteBuffer.Allocate();
		log.encode(bb);

		var follower = new CollOne<>(new BeanBase(), BeanBase::new);
		follower.initRootInfo(newRootInfo(), new BeanBase());
		follower.applyDelta(bb);
		Assertions.assertTrue(bb.isEmpty());
		Assertions.assertEquals(42, follower.getValue().x);
		Assertions.assertSame(BeanBase.class, follower.getValue().getClass());
	}

	@Test
	public void testDeltaEditPreservesSubclassInstance() {
		var parent = new BeanBase();
		var sub = new BeanSub();
		sub.x = 10;
		var collOne = new CollOne<>((BeanBase)sub, BeanBase::new);
		collOne.initRootInfo(newRootInfo(), parent);

		@SuppressWarnings("unchecked")
		var log = (LogOne<BeanBase>)collOne.createLogBean(null);
		var childLog = new LogBean(0, sub);
		childLog.getVariablesOrNew().put(1, Map2TestSupport.intLog(1, 99));
		Assertions.assertTrue(log.addChild(collOne, childLog));

		var bb = ByteBuffer.Allocate();
		log.encode(bb);
		var followerSub = new BeanSub();
		followerSub.x = 10;
		var follower = new CollOne<>((BeanBase)followerSub, BeanBase::new);
		follower.initRootInfo(newRootInfo(), new BeanBase());
		follower.applyDelta(bb);
		Assertions.assertTrue(bb.isEmpty());
		Assertions.assertSame(followerSub, follower.getValue(),
			"原位增量回放必须保留原子类实例，不得重建或切片为基类");
		Assertions.assertEquals(99, followerSub.x);
	}

	@Test
	public void testWriterRequiresTransactionTargetOnCommit() {
		var parent = new BeanBase();
		var collOne = new CollOne<>(new BeanBase(), BeanBase::new);

		Assertions.assertDoesNotThrow(() -> new LogOne<>(null, 0, collOne, new BeanBase()));
		var unbound = new LogOne<>(parent, 0, null, new BeanBase());
		Assertions.assertThrows(NullPointerException.class, unbound::commit);
	}
}
