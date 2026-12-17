package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.function.UnaryOperator;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Log;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLog;
import Zeze.Transaction.ChangeCaptureMode;

import org.jspecify.annotations.Nullable;
import Zeze.Collections.Persistents;

/** 事务 List（1系）：不可变值按值拷贝记账，不支持 Bean 值。 */
public class PList1<V> extends PList<V> {
	protected final List1Meta<V> meta;

	public PList1(Class<V> valueClass) {
		meta = List1Meta.get(valueClass);
	}

	// meta 须来自 List1Meta 工厂（已拦截 Bean 类型），供生成代码静态持有。
	public PList1(List1Meta<V> meta) {
		this.meta = meta;
	}

	@Override
	public boolean add(V item) {
		//noinspection ConstantValue
		if (item == null)
			throw new IllegalArgumentException("null item");

		if (isManaged()) {
			//noinspection unchecked
			var listLog = (LogList<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			return listLog.add(item);
		}
		list = list.plus(item);
		return true;
	}

	@Override
	public boolean remove(Object item) {
		if (isManaged()) {
			//noinspection unchecked
			var listLog = (LogList<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			//noinspection unchecked
			return listLog.remove((V)item);
		}
		var newList = list.minus(item);
		if (newList == list)
			return false;
		list = newList;
		return true;
	}

	@Override
	public void clear() {
		if (isEmpty())
			return;
		if (isManaged()) {
			//noinspection unchecked
			var listLog = (LogList<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			listLog.clear();
		} else
			list = Persistents.vector();
	}

	@Override
	public V set(int index, V item) {
		//noinspection ConstantValue
		if (item == null)
			throw new IllegalArgumentException("null item");

		if (isManaged()) {
			//noinspection unchecked
			var listLog = (LogList<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			return listLog.set(index, item);
		}
		var old = list.get(index);
		list = list.with(index, item);
		return old;
	}

	@Override
	public void add(int index, V item) {
		//noinspection ConstantValue
		if (item == null)
			throw new IllegalArgumentException("null item");

		if (isManaged()) {
			//noinspection unchecked
			var listLog = (LogList<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			listLog.add(index, item);
		} else
			list = list.plus(index, item);
	}

	@Override
	public V remove(int index) {
		if (isManaged()) {
			//noinspection unchecked
			var listLog = (LogList<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			return listLog.remove(index);
		}
		V old = list.get(index);
		list = list.minus(index);
		return old;
	}

	@Override
	public boolean addAll(Collection<? extends V> items) {
		if (items.isEmpty())
			return false;
		if (items instanceof PList1)
			items = ((PList1<? extends V>)items).getList(); // 捕获不可变快照
		for (V v : items) {
			//noinspection ConstantValue
			if (v == null)
				throw new IllegalArgumentException("null item");
		}

		if (isManaged()) {
			//noinspection unchecked
			var listLog = (LogList<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			return listLog.addAll(items);
		}
		list = list.plusAll(items);
		return true;
	}

	@Override
	public boolean removeAll(Collection<?> c) {
		if (c.isEmpty() || isEmpty())
			return false;
		if (isManaged()) {
			//noinspection unchecked
			var listLog = (LogList<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			//noinspection unchecked
			return listLog.removeAll((Collection<V>)c);
		}
		// 从高索引往低删以移除全部匹配项并保序；线性 equals 兼容仅覆写 equals 的生成 Bean。
		var hit = new ArrayList<>(c);
		var newList = list;
		for (var i = newList.size() - 1; i >= 0; i--)
			if (hit.contains(newList.get(i)))
				newList = newList.minus(i);
		if (newList == list)
			return false;
		list = newList;
		return true;
	}

	@Override
	public void replaceAll(UnaryOperator<V> operator) {
		if (isEmpty())
			return;
		var tmpList = new ArrayList<V>(size());
		for (V v : this) {
			v = operator.apply(v);
			//noinspection ConstantValue
			if (v == null)
				throw new IllegalStateException("null item");
			tmpList.add(v);
		}
		if (isManaged()) {
			//noinspection unchecked
			var listLog = (LogList<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			listLog.clear();
			listLog.addAll(tmpList);
		} else
			list = Persistents.<V>vector().plusAll(tmpList);
	}

	@Override
	public void sort(@Nullable Comparator<? super V> c) {
		if (isEmpty())
			return;
		var tmpList = new ArrayList<>(this);
		tmpList.sort(c);
		if (isManaged()) {
			//noinspection unchecked
			var listLog = (LogList<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			listLog.clear();
			listLog.addAll(tmpList);
		} else
			list = Persistents.<V>vector().plusAll(tmpList);
	}

	@Override
	public void applyDelta(IByteBuffer bb) {
		var decoder = meta.valueCodec.decoder;
		var tmp = list;
		for (int n = bb.ReadUIntPositive(); n > 0; n--) {
			int op = bb.ReadUInt();
			tmp = switch (op) {
				case LogList1.OpLog.OP_MODIFY -> {
					int index = bb.ReadUIntPositive();
					yield tmp.with(index, decoder.apply(bb));
				}
				case LogList1.OpLog.OP_ADD -> {
					int index = bb.ReadUIntPositive();
					yield tmp.plus(index, decoder.apply(bb));
				}
				case LogList1.OpLog.OP_REMOVE -> tmp.minus(bb.ReadUIntPositive());
				case LogList1.OpLog.OP_CLEAR -> Persistents.vector();
				default -> throw new IllegalStateException("invalid list operation: " + Integer.toUnsignedString(op));
			};
		}
		list = tmp;
	}

	public void assign(PList1<V> plist) {
		var items = plist.getList();
		if (isManaged()) {
			//noinspection unchecked
			var listLog = (LogList<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			listLog.clear();
			listLog.addAll(items);
		} else
			list = items;
	}

	@Override
	public PList1<V> copy() {
		var copy = new PList1<>(meta);
		copy.list = getList();
		return copy;
	}

	@Override
	public void encode(ByteBuffer bb) {
		var tmp = getList();
		bb.WriteUInt(tmp.size());
		var encoder = meta.valueCodec.encoder;
		for (var e : tmp) {
			encoder.accept(bb, e);
		}
	}

	@Override
	public void decode(IByteBuffer bb) {
		clear();
		var decoder = meta.valueCodec.decoder;
		int n = bb.ReadUIntPositive();
		if (n == 0)
			return;
		// 暂存后一次性批量写入，与逐条 add 语义等价且避免中间状态。
		var items = new ArrayList<V>(initialDecodeCapacity(n));
		for (int i = n; i > 0; i--) {
			items.add(decoder.apply(bb));
		}
		addAll(items);
	}

	@Override
	public TransactionLog createLog(ChangeCaptureMode mode) {
		return mode == ChangeCaptureMode.NONE ? new LogList<>(this, list)
			: new LogListDelta.List1<>(this, list);
	}

	@Override
	public LogBean createLogBean(@Nullable TransactionLog finalLog) {
		if (finalLog == null)
			return new LogList1<>(variableId(), this, meta, null);
		//noinspection unchecked
		var delta = (LogListDelta.List1<V>)finalLog;
		return new LogList1<>(variableId(), this, meta, delta.getOpLogs());
	}
}
