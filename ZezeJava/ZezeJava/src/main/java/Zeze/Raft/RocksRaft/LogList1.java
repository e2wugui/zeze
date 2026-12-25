package Zeze.Raft.RocksRaft;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.RandomAccess;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.SerializeHelper;

import Zeze.Collections.Persistents;

/**
 * 基础类型 List 容器的增量日志：按结构操作（add/set/remove/clear）记录 OpLog 序列。
 */
public class LogList1<V> extends LogList<V> {
	private static final long logTypeIdHead = Zeze.Transaction.Bean.hash64("Zeze.Raft.RocksRaft.LogList1<");

	protected final SerializeHelper.@Nullable CodecFuncs<V> valueCodecFuncs;
	protected final ArrayList<OpLog<V>> opLogs = new ArrayList<>();

	protected static final class OpLog<V> {
		static final int OP_MODIFY = 0;
		static final int OP_ADD = 1;
		static final int OP_REMOVE = 2;
		static final int OP_CLEAR = 3;

		final int op;
		final int index;
		final @Nullable V value;

		OpLog(int op, int index, @Nullable V value) {
			this.op = op;
			this.index = index;
			this.value = value;
		}

		V requireValue() {
			var v = value;
			if (v == null)
				throw new IllegalStateException("OpLog value is null for op=" + op);
			return v;
		}

		@Override
		public String toString() {
			return "{" + op + ',' + index + ',' + value + '}';
		}
	}

	public LogList1(Class<V> valueClass) {
		super(Zeze.Transaction.Bean.hashLog(logTypeIdHead, valueClass));
		valueCodecFuncs = SerializeHelper.createCodec(valueClass);
	}

	LogList1(int typeId, SerializeHelper.@Nullable CodecFuncs<V> valueCodecFuncs) {
		super(typeId);
		this.valueCodecFuncs = valueCodecFuncs;
	}

	protected final ArrayList<OpLog<V>> getOpLogs() {
		return opLogs;
	}

	private SerializeHelper.CodecFuncs<V> requireValueCodecFuncs() {
		var codec = valueCodecFuncs;
		if (codec == null)
			throw new IllegalStateException("LogList1 valueCodecFuncs is not initialized");
		return codec;
	}

	// 可变方法非 final，供 LogList2 覆写以同步维护 addSet。
	@SuppressWarnings("ConstantConditions")
	public void add(V item) {
		if (item == null)
			throw new IllegalArgumentException("null item");
		var list = requireValue();
		setValue(list.plus(item));
		opLogs.add(new OpLog<>(OpLog.OP_ADD, list.size(), item));
	}

	public boolean addAll(Collection<? extends V> items) {
		var cur = requireValue();
		int addIndex = cur.size();
		var list = cur.plusAll(items);
		if (list == cur)
			return false;
		setValue(list);
		opLogs.ensureCapacity(opLogs.size() + items.size());
		if (items instanceof List<? extends V> src && src instanceof RandomAccess) {
			for (int i = 0, n = src.size(); i < n; i++)
				opLogs.add(new OpLog<>(OpLog.OP_ADD, addIndex++, src.get(i)));
		} else {
			for (var item : items)
				opLogs.add(new OpLog<>(OpLog.OP_ADD, addIndex++, item));
		}
		return true;
	}

	public final boolean remove(V item) {
		var index = requireValue().indexOf(item);
		if (index < 0)
			return false;
		remove(index);
		return true;
	}

	public void clear() {
		setValue(Persistents.vector());
		opLogs.clear();
		opLogs.add(new OpLog<>(OpLog.OP_CLEAR, 0, null));
	}

	public void add(int index, V item) {
		setValue(requireValue().plus(index, item));
		opLogs.add(new OpLog<>(OpLog.OP_ADD, index, item));
	}

	public V set(int index, V item) {
		var list = requireValue();
		var old = list.get(index);
		setValue(list.with(index, item));
		opLogs.add(new OpLog<>(OpLog.OP_MODIFY, index, item));
		return old;
	}

	public V remove(int index) {
		var list = requireValue();
		var old = list.get(index);
		setValue(list.minus(index));
		opLogs.add(new OpLog<>(OpLog.OP_REMOVE, index, old));
		return old;
	}

	@Override
	public void encode(ByteBuffer bb) {
		var encoder = requireValueCodecFuncs().encoder;
		bb.WriteUInt(opLogs.size());
		for (var opLog : opLogs) {
			bb.WriteUInt(opLog.op);
			if (opLog.op < OpLog.OP_CLEAR) {
				bb.WriteUInt(opLog.index);
				if (opLog.op < OpLog.OP_REMOVE)
					encoder.accept(bb, opLog.requireValue());
			}
		}
	}

	@Override
	public void decode(IByteBuffer bb) {
		var decoder = requireValueCodecFuncs().decoder;
		opLogs.clear();
		for (var logSize = bb.ReadUInt(); --logSize >= 0; ) {
			int op = bb.ReadUInt();
			int index = op < OpLog.OP_CLEAR ? bb.ReadUInt() : 0;
			opLogs.add(new OpLog<V>(op, index, op < OpLog.OP_REMOVE ? decoder.apply(bb) : null));
		}
	}

	@Override
	public void endSavepoint(Savepoint currentSp) {
		var log = currentSp.getLog(getLogKey());
		if (log != null) {
			@SuppressWarnings("unchecked")
			var currentLog = (LogList1<V>)log;
			currentLog.setValue(this.getValue());
			currentLog.merge(this);
		} else
			currentSp.putLog(this);
	}

	private void merge(LogList1<V> from) {
		if (!from.opLogs.isEmpty()) {
			if (from.opLogs.getFirst().op == OpLog.OP_CLEAR)
				opLogs.clear();
			opLogs.addAll(from.opLogs);
		}
	}

	@Override
	public Log beginSavepoint() {
		var dup = new LogList1<>(getTypeId(), valueCodecFuncs);
		dup.setThis(getThis());
		dup.setBelong(getBelong());
		dup.setVariableId(getVariableId());
		dup.setValue(getValue());
		return dup;
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		sb.append(" opLogs:");
		ByteBuffer.BuildSortedString(sb, opLogs);
		return sb.toString();
	}
}
