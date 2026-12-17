package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Collections.LogList1.OpLog;
import Zeze.Transaction.Log;
import Zeze.Util.IdentityHashSet;
import Zeze.Util.OutInt;
import org.jspecify.annotations.Nullable;

/** PList2 的变更日志：记录 OpLog 序列与 changed（元素 Bean 的原位修改日志及最终下标）。 */
public class LogList2<V extends Bean> extends LogBean {
	protected final List2Meta<V> meta;
	private @Nullable ArrayList<OpLog<V>> opLogs;
	private @Nullable HashMap<LogBean, OutInt> changed;
	private @Nullable IdentityHashSet<V> addSet;
	private @Nullable IdentityHashMap<Bean, Integer> indices;

	public LogList2(int varId, @Nullable Bean source, List2Meta<V> meta,
					@Nullable ArrayList<OpLog<V>> operations, @Nullable IdentityHashSet<V> added) {
		super(varId, source);
		this.meta = meta;
		opLogs = operations;
		addSet = added;
	}

	@Override
	public int wireType() {
		return IByteBuffer.BYTES;
	}

	@Override
	public boolean isFramedDelta() {
		return true;
	}

	public final ArrayList<OpLog<V>> getOpLogs() {
		var operations = opLogs;
		return operations != null ? operations : (opLogs = new ArrayList<>());
	}

	final List<OpLog<V>> operationsForRead() {
		return opLogs != null ? opLogs : Collections.emptyList();
	}

	final Map<LogBean, OutInt> changesForRead() {
		return changed != null ? changed : Collections.emptyMap();
	}

	public final HashMap<LogBean, OutInt> getChanged() {
		var edits = changed;
		return edits != null ? edits : (changed = new HashMap<>());
	}

	@Override
	public void encode(ByteBuffer bb) {
		// 先编结构操作（opLogs），后编按最终下标的原位修改（changed），以便接收端单遍流式应用。
		var operations = operationsForRead();
		bb.WriteUInt(operations.size());
		for (var opLog : operations) {
			bb.WriteUInt(opLog.op);
			if (opLog.op < OpLog.OP_CLEAR) {
				bb.WriteUInt(opLog.index);
				if (opLog.op < OpLog.OP_REMOVE)
					opLog.requireValue().encode(bb);
			}
		}

		var edits = changesForRead();
		bb.WriteUInt(edits.size());
		for (var e : edits.entrySet()) {
			bb.WriteUInt(e.getValue().value);
			e.getKey().encode(bb);
		}
	}

	@Override
	public boolean addChild(Bean source, Log vlog) {
		var child = (LogBean)vlog;
		var item = child.getThis();
		if (item == null || addSet != null && addSet.contains(item)) return true;
		if (changed != null && changed.containsKey(child)) return false;
		if (indices == null) {
			var list = ((PList2<?>)source).list;
			indices = new IdentityHashMap<>(list.size());
			for (int i = 0; i < list.size(); i++) indices.putIfAbsent(list.get(i), i);
		}
		var index = indices.get(item);
		if (index == null) return true;
		getChanged().put(child, new OutInt(index));
		return true;
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		sb.append(" opLogs:");
		ByteBuffer.BuildSortedString(sb, operationsForRead());
		sb.append(" changed:");
		ByteBuffer.BuildSortedString(sb, changesForRead());
		return sb.toString();
	}

	@Override
	public void finishCollect() {
		indices = null;
		addSet = null;
	}
}
