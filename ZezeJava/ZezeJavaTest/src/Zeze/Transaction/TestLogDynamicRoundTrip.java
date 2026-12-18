package Zeze.Transaction;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.LogBean;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestLogDynamicRoundTrip {
	@Test
	public void testValueReplaceApplyDelta() {
		var parent = new BValue();
		var dynamic = new BValue.DynamicBean_dynamic14();
		dynamic.initRootInfo(newRootInfo(), parent);
		var value = new demo.Bean1();
		value.setV1(42);
		var log = new LogDynamic(parent, 14, dynamic);
		log.setValue(value);

		var target = new BValue.DynamicBean_dynamic14();
		var bb = ByteBuffer.Wrap(encode(log));
		target.applyDelta(bb);
		assertTrue(bb.isEmpty());
		assertEquals(BValue.DynamicTypeId_Dynamic14_demo_Bean1, target.getTypeId());
		assertEquals(42, assertInstanceOf(demo.Bean1.class, target.getBean()).getV1());
	}

	@Test
	public void testEditApplyDeltaAndTypeMismatchGuard() {
		var parent = new BValue();
		var dynamic = new BValue.DynamicBean_dynamic14();
		var inner = new demo.Bean1();
		dynamic.setBean(inner);
		dynamic.initRootInfo(newRootInfo(), parent);
		var log = new LogDynamic(parent, 14, dynamic);
		var innerLog = new LogBean(0, inner);
		innerLog.getVariablesOrNew().put(1, Map2TestSupport.intLog(1, 77));
		log.addChild(dynamic, innerLog);
		// 即使宿主在延迟编码前已换成其他类型，编辑仍应标记原对象的编号。
		var replacement = new LogDynamic(parent, 14, dynamic);
		replacement.setValue(new BSimple());
		assertEquals(2, replacement.getSpecialTypeId());
		replacement.commit();
		assertEquals(2, dynamic.getTypeId());
		var bytes = encode(log);

		var target = new BValue.DynamicBean_dynamic14();
		target.setBean(new demo.Bean1());
		var bb = ByteBuffer.Wrap(bytes);
		target.applyDelta(bb);
		assertTrue(bb.isEmpty());
		assertEquals(77, assertInstanceOf(demo.Bean1.class, target.getBean()).getV1());

		// 目标 DynamicBean 当前类型与增量中记录的 expectedTypeId 不一致时必须立即报错，不得静默套用字段。
		var mismatched = new BValue.DynamicBean_dynamic14();
		assertThrows(IllegalStateException.class, () -> mismatched.applyDelta(ByteBuffer.Wrap(bytes)));
	}

	@Test
	public void testEmptyApplyDeltaIsNoOp() {
		var parent = new BValue();
		var dynamic = new BValue.DynamicBean_dynamic14();
		dynamic.initRootInfo(newRootInfo(), parent);

		var target = new BValue.DynamicBean_dynamic14();
		var bean = new demo.Bean1();
		bean.setV1(9);
		target.setBean(bean);
		var bb = ByteBuffer.Wrap(encode(new LogDynamic(parent, 14, dynamic)));
		target.applyDelta(bb);
		assertTrue(bb.isEmpty());
		assertSame(bean, target.getBean());
		assertEquals(9, bean.getV1());
	}

	@Test
	public void testCollectionElementReplaceApplyDelta() {
		var parent = new BValue();
		var dynamic = parent.getList43().createValue();
		parent.getList43().add(dynamic);
		parent.initRootInfo(newRootInfo(), null);
		var value = new BSimple();
		value.setInt_1(43);
		var log = new LogDynamic(parent.getList43(), dynamic.variableId(), dynamic);
		log.setValue(value);

		var target = parent.getList43().createValue();
		var bb = ByteBuffer.Wrap(encode(log));
		target.applyDelta(bb);
		assertTrue(bb.isEmpty());
		assertEquals(43, assertInstanceOf(BSimple.class, target.getBean()).getInt_1());
	}

	@Test
	public void testWriterRequiresTransactionTarget() {
		var parent = new BValue();
		var dynamic = new BValue.DynamicBean_dynamic14();
		dynamic.initRootInfo(newRootInfo(), parent);

		assertThrows(NullPointerException.class, () -> new LogDynamic(null, 14, dynamic));
		assertThrows(NullPointerException.class, () -> new LogDynamic(parent, 14, null));
	}

	@Test
	public void testParentlessDynamicRejectsLogCreationAndReplacement() {
		var dynamic = new BValue.DynamicBean_dynamic14();
		dynamic.initRootInfo(newRootInfo(), null);
		var value = new demo.Bean1();

		var error = assertThrows(IllegalStateException.class, () -> dynamic.setBean(value));
		assertEquals("DynamicBean has no parent for its transaction log", error.getMessage());
		assertFalse(value.isManaged());
		assertThrows(IllegalStateException.class, () -> dynamic.createLogBean(null));
	}

	@Test
	public void testLogWithoutReplacementKeepsBeanAndType() {
		var parent = new BValue();
		var dynamic = new BValue.DynamicBean_dynamic14();
		var value = new demo.Bean1();
		dynamic.setBean(value);
		dynamic.initRootInfo(newRootInfo(), parent);
		var txn = Transaction.create(new Locks());
		txn.begin();
		try {
			txn.putLog(new LogDynamic(parent, dynamic.variableId(), dynamic));
			assertSame(value, dynamic.getBean());
			assertEquals(BValue.DynamicTypeId_Dynamic14_demo_Bean1, dynamic.getTypeId());
		} finally {
			Transaction.destroy();
		}
	}

	private static byte[] encode(Log log) {
		var bb = ByteBuffer.Allocate();
		log.encode(bb);
		return bb.getBytes(0, bb.size());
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
		return new Record.RootInfo(record, new TableKey(1, "TestLogDynamicRoundTrip"));
	}
}
