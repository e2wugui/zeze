package Zeze.Transaction.Collections;

import java.util.ArrayList;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.NioByteBuffer;
import Zeze.Transaction.Collections.LogList1.OpLog;
import Zeze.Transaction.EmptyBean;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

@Fast
public class TestListLogStructure {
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
				for (int operation : new int[]{4, 127, -1, Integer.MIN_VALUE})
					checks.add(() -> {
						var bytes = ByteBuffer.Allocate();
						bytes.WriteUInt(1);
						bytes.WriteUInt(operation);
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
	public void unsignedIndexesOutsideIntRangeFailBeforeTheValue() {
		var checks = new ArrayList<Executable>();
		for (boolean bean : new boolean[]{false, true})
			for (boolean nio : new boolean[]{false, true})
				for (int operation : new int[]{OpLog.OP_ADD, OpLog.OP_MODIFY, OpLog.OP_REMOVE})
					for (int index : new int[]{-1, Integer.MIN_VALUE})
						checks.add(() -> {
							var bytes = ByteBuffer.Allocate();
							bytes.WriteUInt(1);
							bytes.WriteUInt(operation);
							bytes.WriteUInt(index);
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
			for (int index : new int[]{-1, Integer.MIN_VALUE}) {
				var bytes = ByteBuffer.Allocate();
				bytes.WriteUInt(0); // opLogs=0
				bytes.WriteUInt(1); // changed=1
				bytes.WriteUInt(index);
				int boundary = bytes.getWriteIndex();
				new LogBean(0, null).encode(bytes);
				var input = input(bytes, nio);
				Assertions.assertThrows(IllegalStateException.class, () -> apply(true, input));
				Assertions.assertEquals(boundary, input.getReadIndex());
			}
		}
	}

	@Test
	public void valueOperationsRejectMissingValues() {
		for (int op : new int[]{OpLog.OP_ADD, OpLog.OP_MODIFY}) {
			var scalarLog = new LogList1<>(0, null, List1Meta.get(Integer.class), null);
			scalarLog.getOpLogs().add(new OpLog<>(op, 0, null));
			Assertions.assertThrows(IllegalStateException.class, () -> scalarLog.encode(ByteBuffer.Allocate()));

			var beanLog = new LogList2<>(0, null, List2Meta.get(EmptyBean.class), null, null);
			beanLog.getOpLogs().add(new OpLog<>(op, 0, null));
			Assertions.assertThrows(IllegalStateException.class, () -> beanLog.encode(ByteBuffer.Allocate()));
		}
	}

	@Test
	public void validOperationSequenceKeepsItsWireEncodingAndReplay() {
		var scalar = new LogList1<>(0, null, List1Meta.get(Integer.class), null);
		scalar.getOpLogs().add(new OpLog<>(OpLog.OP_ADD, 0, 11));
		scalar.getOpLogs().add(new OpLog<>(OpLog.OP_MODIFY, 0, 22));
		scalar.getOpLogs().add(new OpLog<>(OpLog.OP_ADD, 1, 33));
		scalar.getOpLogs().add(new OpLog<>(OpLog.OP_REMOVE, 0, null));
		scalar.getOpLogs().add(new OpLog<>(OpLog.OP_CLEAR, 0, null));
		scalar.getOpLogs().add(new OpLog<>(OpLog.OP_ADD, 0, 44));
		var beans = new LogList2<>(0, null, List2Meta.get(EmptyBean.class), null, null);
		for (var operation : scalar.getOpLogs())
			beans.getOpLogs().add(new OpLog<EmptyBean>(operation.op, operation.index,
					operation.value != null ? new EmptyBean() : null));
		for (boolean nio : new boolean[]{false, true}) {
			var bytes = ByteBuffer.Allocate();
			scalar.encode(bytes);
			var input = input(bytes, nio);
			var list = new PList1<>(Integer.class);
			list.applyDelta(input);
			Assertions.assertTrue(input.isEmpty());
			Assertions.assertEquals(java.util.List.of(44), new ArrayList<>(list));

			bytes = ByteBuffer.Allocate();
			beans.encode(bytes);
			input = input(bytes, nio);
			var beanList = new PList2<>(EmptyBean.class);
			beanList.applyDelta(input);
			Assertions.assertTrue(input.isEmpty());
			Assertions.assertEquals(1, beanList.size());
		}
	}
}
