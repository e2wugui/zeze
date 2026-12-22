package Zeze.Transaction.Collections;

import java.util.ArrayList;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.NioByteBuffer;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.ChangeTestSupport;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.Map2TestSupport;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

@Fast
public class TestListDeltaStructure {
	private static IByteBuffer input(ByteBuffer bytes, boolean nio) {
		return nio ? NioByteBuffer.Wrap(java.nio.ByteBuffer.wrap(bytes.Copy())) : ByteBuffer.Wrap(bytes.Copy());
	}

	private static void apply(boolean bean, IByteBuffer input) {
		if (bean)
			new PList2<>(EmptyBean.class).applyDelta(input);
		else
			new PList1<>(Integer.class).applyDelta(input);
	}

	@Test
	public void unknownOperationsFailAtTheOperationBoundary() {
		var checks = new ArrayList<Executable>();
		for (boolean bean : new boolean[]{false, true})
			for (boolean nio : new boolean[]{false, true})
				for (int operation : new int[]{0, 1, 0x40, 0x70, 0xff})
					checks.add(() -> {
						var bytes = ByteBuffer.Allocate();
						bytes.WriteTag(0, 2, IByteBuffer.LIST);
						bytes.WriteListType(1, IByteBuffer.BEAN);
						bytes.WriteByte(operation);
						int boundary = bytes.getWriteIndex();
						bytes.WriteInt(0);
						bytes.WriteInt(0);
						var input = input(bytes, nio);
						Assertions.assertThrows(IllegalStateException.class, () -> apply(bean, input),
								"bean=" + bean + ", nio=" + nio + ", operation=" + operation);
						Assertions.assertEquals(boundary, input.getReadIndex());
					});
		Assertions.assertAll(checks);
	}

	@Test
	public void signedIndexesOutsideIntRangeFailBeforeTheValue() {
		var checks = new ArrayList<Executable>();
		for (boolean bean : new boolean[]{false, true})
			for (boolean nio : new boolean[]{false, true})
				for (int field : new int[]{1, 2, 3})
					for (long index : new long[]{-1, Integer.MIN_VALUE, 1L << 32, Long.MAX_VALUE})
						checks.add(() -> {
							var bytes = ByteBuffer.Allocate();
							bytes.WriteTag(0, 2, IByteBuffer.LIST);
							bytes.WriteListType(1, IByteBuffer.BEAN);
							bytes.WriteTag(0, field, IByteBuffer.INTEGER);
							bytes.WriteLong(index);
							int boundary = bytes.getWriteIndex();
							bytes.WriteInt(0);
							var input = input(bytes, nio);
							Assertions.assertThrows(IllegalStateException.class, () -> apply(bean, input));
							Assertions.assertEquals(boundary, input.getReadIndex());
						});
		Assertions.assertAll(checks);
	}

	@Test
	public void beanChangeIndexesMustAlsoBeNonnegative() {
		for (boolean nio : new boolean[]{false, true}) {
			for (long index : new long[]{-1, Integer.MIN_VALUE, 1L << 32, Long.MAX_VALUE}) {
				var bytes = ByteBuffer.Allocate();
				bytes.WriteTag(0, 3, IByteBuffer.MAP);
				bytes.WriteMapType(1, IByteBuffer.INTEGER, IByteBuffer.BEAN);
				bytes.WriteLong(index);
				int boundary = bytes.getWriteIndex();
				new BeanChange(0, null).encode(bytes);
				var input = input(bytes, nio);
				Assertions.assertThrows(IllegalStateException.class, () -> apply(true, input));
				Assertions.assertEquals(boundary, input.getReadIndex());
			}
		}
	}

	@Test
	public void malformedOperationCombinationsAreRejected() {
		for (byte[] bytes : new byte[][]{
				{0x10, 2, 0}, {0x14, 0, 0}, {0x24, 0x10, 0, 0}, // clear 或 operations 类型
				{0x24, 0x16, 0x10, 0, 0, 0}, // 缺值
				{0x24, 0x16, 0x10, 0, 0x10, 0, 0, 0}, // 两个下标
				{0x24, 0x16, 0x10, 0, 0x30, 0, 0x14, 0x10, 1, 0, 0}, // value 与 values 同时出现
				{0x24, 0x16, 0x10, 0, 0x44, 0, 0, 0}, // 空批量
				{0x24, 0x16, 0x10, 0, 0x44, 0x13, 0, 0, 0}, // 错误元素类型
				{0x24, 0x16, 0x30, 0, 0x10, 0, 0, 0}, // 删除带值
				{0x24, 0x16, 0x30, 0, 0x30, 0, 0, 0}, // 删除 0 项
				{0x24, 0x16, 0x30, 0, 0x30, -1, 0, 0}, // 负数量
				{0x24, 0x16, 0x10, 0, 0x30, 0, 0}, // 缺结束符
				{0x35, 6, 0, 0}, // List1 没有 changed
				{0x10, 1, 0x04, 0, 0}, {0x40, 0, 0}, // 重复字段、未知操作
		}) {
			for (var in : new IByteBuffer[]{ByteBuffer.Wrap(bytes), NioByteBuffer.Wrap(bytes)}) {
				var target = new PList1<>(Integer.class);
				target.add(7);
				Assertions.assertThrows(IllegalStateException.class, () -> target.applyDelta(in),
						() -> in.getClass().getSimpleName() + " malformed=" + java.util.HexFormat.of().formatHex(bytes));
				Assertions.assertEquals(java.util.List.of(7), target);
			}
		}
	}

	@Test
	public void adjacentRunsPreserveOrderAndListenerOperations() {
		var logOps = new ArrayList<ListOp<Integer>>();
		var log = new List1Change<>(0, null, List1Meta.get(Integer.class), logOps);
		logOps.add(new ListOp<>(ListOp.OP_ADD, 0, 0));
		logOps.add(new ListOp<>(ListOp.OP_ADD, 0, 1));
		logOps.add(new ListOp<>(ListOp.OP_ADD, 1, 2));
		logOps.add(new ListOp<>(ListOp.OP_MODIFY, 0, 3));
		logOps.add(new ListOp<>(ListOp.OP_MODIFY, 1, 4));
		logOps.add(new ListOp<>(ListOp.OP_MODIFY, 0, 5));
		logOps.add(new ListOp<>(ListOp.OP_MODIFY, 2, 6));
		logOps.add(new ListOp<>(ListOp.OP_REMOVE, 1, null));
		logOps.add(new ListOp<>(ListOp.OP_REMOVE, 1, null));
		var original = java.util.List.copyOf(logOps);
		var bytes = ByteBuffer.Allocate();
		log.encode(bytes);
		Assertions.assertEquals(original.size(), log.getOperationCount());
		for (int i = 0; i < original.size(); ++i)
			Assertions.assertSame(original.get(i), log.getOperation(i));
		Assertions.assertArrayEquals(new byte[]{
				0x24, 0x66, // 6 个操作
				0x10, 0, 0x30, 0, 0,
				0x10, 0, 0x44, 0x20, 1, 2, 0,
				0x20, 0, 0x34, 0x20, 3, 4, 0,
				0x20, 0, 0x20, 5, 0,
				0x20, 2, 0x20, 6, 0,
				0x30, 1, 0x30, 2, 0, 0}, bytes.Copy());
		for (boolean nio : new boolean[]{false, true}) {
			var list = new PList1<>(Integer.class);
			var input = input(bytes, nio);
			list.applyDelta(input);
			Assertions.assertEquals(java.util.List.of(5), list);
			Assertions.assertTrue(input.isEmpty());
		}
	}

	@Test
	public void valueOperationsRejectMissingValues() {
		for (int op : new int[]{ListOp.OP_ADD, ListOp.OP_MODIFY}) {
			var scalarLogOps = new ArrayList<ListOp<Integer>>();
			var scalarLog = new List1Change<>(0, null, List1Meta.get(Integer.class), scalarLogOps);
			scalarLogOps.add(new ListOp<>(op, 0, null));
			Assertions.assertThrows(IllegalStateException.class, () -> scalarLog.encode(ByteBuffer.Allocate()));

			var beanLogOps = new ArrayList<ListOp<EmptyBean>>();
			var beanLog = new List2Change<>(0, null, List2Meta.get(EmptyBean.class), beanLogOps, null);
			beanLogOps.add(new ListOp<>(op, 0, null));
			Assertions.assertThrows(IllegalStateException.class, () -> beanLog.encode(ByteBuffer.Allocate()));
		}
	}

	@Test
	public void clearThenMixedOperationsReplay() {
		var scalarOps = new ArrayList<ListOp<Integer>>();
		var scalar = new List1Change<>(0, null, List1Meta.get(Integer.class), scalarOps);
		scalarOps.add(new ListOp<>(ListOp.OP_CLEAR, 0, null));
		scalarOps.add(new ListOp<>(ListOp.OP_ADD, 0, 11));
		scalarOps.add(new ListOp<>(ListOp.OP_MODIFY, 0, 22));
		scalarOps.add(new ListOp<>(ListOp.OP_ADD, 1, 33));
		scalarOps.add(new ListOp<>(ListOp.OP_REMOVE, 0, null));
		scalarOps.add(new ListOp<>(ListOp.OP_ADD, 0, 44));
		var beansOps = new ArrayList<ListOp<EmptyBean>>();
		var beans = new List2Change<>(0, null, List2Meta.get(EmptyBean.class), beansOps, null);
		for (var operation : scalarOps)
			beansOps.add(new ListOp<EmptyBean>(operation.op, operation.index,
					operation.value != null ? new EmptyBean() : null));
		for (boolean nio : new boolean[]{false, true}) {
			var bytes = ByteBuffer.Allocate();
			scalar.encode(bytes);
			var input = input(bytes, nio);
			var list = new PList1<>(Integer.class);
			list.add(999);
			list.applyDelta(input);
			Assertions.assertTrue(input.isEmpty());
			Assertions.assertEquals(java.util.List.of(44, 33), new ArrayList<>(list));

			bytes = ByteBuffer.Allocate();
			beans.encode(bytes);
			input = input(bytes, nio);
			var beanList = new PList2<>(EmptyBean.class);
			beanList.add(new EmptyBean());
			beanList.applyDelta(input);
			Assertions.assertTrue(input.isEmpty());
			Assertions.assertEquals(2, beanList.size());
		}
	}

	@Test
	public void batchedInsertThenEditUsesFinalIndex() {
		var logOps = new ArrayList<ListOp<BValue>>();
		var source = new PList2<>(BValue.class);
		var log = new List2Change<>(0, source, List2Meta.get(BValue.class), logOps, null);
		var first = new BValue();
		var second = new BValue();
		first.setInt_1(1);
		second.setInt_1(2);
		logOps.add(new ListOp<>(ListOp.OP_ADD, 0, first));
		logOps.add(new ListOp<>(ListOp.OP_ADD, 1, second));
		var original = java.util.List.copyOf(logOps);
		var existingValue = new BValue();
		source.addAll(java.util.List.of(first, second, existingValue));
		var edit = new BeanChange(0, existingValue);
		ChangeTestSupport.addField(edit, Map2TestSupport.intLog(1, 7));
		log.addChild(source, edit);
		log.finishCollect();

		var expected = ByteBuffer.Allocate();
		expected.Append(new byte[]{0x24, 0x16, 0x10, 0, 0x44, 0x26}); // ADD(0, [first, second])
		first.encode(expected);
		second.encode(expected);
		expected.Append(new byte[]{0, 0x15, 6, 1, 2, 0x10, 7, 0, 0}); // changed[2]
		var bytes = ByteBuffer.Allocate();
		log.encode(bytes);
		Assertions.assertArrayEquals(expected.Copy(), bytes.Copy());
		Assertions.assertEquals(original.size(), log.getOperationCount());
		for (int i = 0; i < original.size(); ++i)
			Assertions.assertSame(original.get(i), log.getOperation(i));
		bytes.WriteByte(42);
		for (boolean nio : new boolean[]{false, true}) {
			var target = new PList2<>(BValue.class);
			var existing = new BValue();
			target.add(existing);
			var in = input(bytes, nio);
			target.applyDelta(in);
			Assertions.assertEquals(1, target.get(0).getInt_1());
			Assertions.assertEquals(2, target.get(1).getInt_1());
			Assertions.assertSame(existing, target.get(2));
			Assertions.assertEquals(7, existing.getInt_1());
			Assertions.assertEquals(42, in.ReadByte());
			Assertions.assertTrue(in.isEmpty());
		}
	}
}
