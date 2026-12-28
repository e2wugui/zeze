package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLog;
import Zeze.Transaction.ChangeCaptureMode;

import org.jspecify.annotations.Nullable;
import org.pcollections.PVector;
import Zeze.Collections.Persistents;

/** 事务 List（1系）：不可变值按值拷贝记账，不支持 Bean 值。 */
public class PList1<V> extends PList<V> {
	protected final List1Meta<V> meta;

	public PList1(Class<V> valueClass) {
		this(0, List1Meta.get(valueClass));
	}

	// meta 须来自 List1Meta 工厂（已拦截 Bean 类型），供生成代码静态持有。
	public PList1(List1Meta<V> meta) {
		this(0, meta);
	}

	public PList1(int variableId, List1Meta<V> meta) {
		super(variableId);
		this.meta = meta;
	}

	@Override
	public boolean add(V item) {
		//noinspection ConstantValue
		if (item == null)
			throw new IllegalArgumentException("null item");

		if (isManaged()) {
			//noinspection unchecked
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			return listLog.add(item);
		}
		list = list.plus(item);
		return true;
	}

	@Override
	public boolean remove(Object item) {
		if (isManaged()) {
			//noinspection unchecked
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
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
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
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
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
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
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			listLog.add(index, item);
		} else
			list = list.plus(index, item);
	}

	@Override
	public V remove(int index) {
		if (isManaged()) {
			//noinspection unchecked
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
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
		checkNoNulls(items);

		if (isManaged()) {
			//noinspection unchecked
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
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
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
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
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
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
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			listLog.clear();
			listLog.addAll(tmpList);
		} else
			list = Persistents.<V>vector().plusAll(tmpList);
	}

	@Override
	protected void applyDeltaImpl(IByteBuffer bb) {
		list = ListDeltaCodec.apply(bb, this, meta.valueCodec.encodeType);
	}

	@Override
	protected V readDeltaValue(IByteBuffer bb) {
		return meta.valueCodec.decoder.apply(bb);
	}

	private void assignSnapshot(PVector<V> items) {
		if (items.isEmpty()) {
			clear();
			return;
		}
		if (isManaged()) {
			//noinspection unchecked
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			if (!listLog.getValue().isEmpty())
				listLog.clear();
			listLog.addAll(items);
		} else
			list = items;
	}

	public void assign(PList1<V> plist) {
		if (this == plist)
			return;
		assignSnapshot(plist.getList());
	}

	/** 原子替换内容：先校验整批输入再写入，避免失败清空原值及受管态双重日志查找。 */
	public void assignData(Collection<? extends V> items) {
		if (items.isEmpty()) {
			clear();
			return;
		}
		checkNoNulls(items);
		assignSnapshot(Persistents.<V>vector().plusAll(items));
	}

	/** 通过单趟 builder 构造快照并原子替换，供 IntList/LongList 等特化容器复用。 */
	public void assignData(int sizeHint, Consumer<Collection<V>> filler) {
		if (sizeHint == 0) {
			clear();
			return;
		}
		var copied = Persistents.buildVector(sizeHint, filler);
		checkNoNulls(copied);
		assignSnapshot(copied);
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
		Persistents.forEach(tmp, bb, meta.valueCodec.encoder);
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
		return mode == ChangeCaptureMode.NONE ? new ListTxnLog<>(this, list)
			: new TrackedListTxnLog<>(this, list);
	}

	@Override
	public BeanChange createChange(@Nullable TransactionLog finalLog) {
		if (finalLog == null)
			return new List1Change<>(variableId(), this, meta, null);
		//noinspection unchecked
		var delta = (TrackedListTxnLog<V>)finalLog;
		return new List1Change<>(variableId(), this, meta, delta.getOperations());
	}
}
