package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.RandomAccess;
import java.util.function.UnaryOperator;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Data;
import Zeze.Transaction.Record;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLog;
import Zeze.Transaction.ChangeCaptureMode;

import org.jspecify.annotations.Nullable;
import org.pcollections.PVector;
import Zeze.Collections.Persistents;

/** 事务 List（2系）：Bean 值受管，原位修改同样记账。 */
public class PList2<V extends Bean> extends PList<V> {
	protected final List2Meta<V> meta;

	public PList2(Class<V> valueClass) {
		meta = List2Meta.get(valueClass);
	}

	public PList2(List2Meta<V> meta) {
		this.meta = meta;
	}

	public V createValue() {
		return meta.createValue();
	}

	@Override
	public boolean add(V item) {
		//noinspection ConstantValue
		if (item == null)
			throw new IllegalArgumentException("null item");

		if (isManaged()) {
			// 先校验写权限，避免失败时把输入留在受管状态。
			//noinspection unchecked
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			item.initRootInfoWithRedo(rootInfo, this);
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
			// 挂接不会随事务回滚，须先校验索引。
			var cur = getList();
			if (index < 0 || index >= cur.size())
				throw new IndexOutOfBoundsException("index: " + index + ", size: " + cur.size());
			//noinspection unchecked
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			item.initRootInfoWithRedo(rootInfo, this);
			return listLog.set(index, item);
		}
		V old = list.get(index);
		list = list.with(index, item);
		return old;
	}

	@Override
	public void add(int index, V item) {
		//noinspection ConstantValue
		if (item == null)
			throw new IllegalArgumentException("null item");

		if (isManaged()) {
			// 先校验插入索引，避免越界时改动 Bean 的归属。
			var cur = getList();
			if (index < 0 || index > cur.size())
				throw new IndexOutOfBoundsException("index: " + index + ", size: " + cur.size());
			//noinspection unchecked
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			item.initRootInfoWithRedo(rootInfo, this);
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
		if (items instanceof PList2)
			items = ((PList2<? extends V>)items).getList(); // 捕获不可变快照
		else
			items = new ArrayList<>(items); // 惰性视图每次遍历可能产生新 Bean，校验、挂接和写入须使用同一实例。
		checkNoNulls(items);
		if (isManaged()) {
			// 先校验整批输入，避免中途失败时留下已挂接的 Bean。
			//noinspection unchecked
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			if (items instanceof PVector<? extends V> vec) {
				Persistents.forEach(vec, this, (self, v) -> v.initRootInfoWithRedo(self.rootInfo, self));
			} else if (items instanceof List<? extends V> src && src instanceof RandomAccess) {
				for (int i = 0, n = src.size(); i < n; i++)
					src.get(i).initRootInfoWithRedo(rootInfo, this);
			} else {
				for (V v : items)
					v.initRootInfoWithRedo(rootInfo, this);
			}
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
			return listLog.removeAll((Collection<? extends V>)c);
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
		if (isManaged()) {
			// 对同一快照求值，每项只调用一次 operator。全部校验后才挂接。
			var origin = getList();
			for (V v : origin) {
				V newV = operator.apply(v);
				//noinspection ConstantValue
				if (newV == null)
					throw new IllegalStateException("null item");
				// 已受管项在挂接阶段由 initRootInfoWithRedo 拒绝并中止事务。
				tmpList.add(newV);
			}
			//noinspection unchecked
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			int i = 0;
			for (V v : origin) {
				V newV = tmpList.get(i++);
				if (newV != v)
					newV.initRootInfoWithRedo(rootInfo, this);
			}
			listLog.clear();
			listLog.addAll(tmpList);
		} else {
			for (V v : this) {
				v = operator.apply(v);
				//noinspection ConstantValue
				if (v == null)
					throw new IllegalStateException("null item");
				tmpList.add(v);
			}
			list = Persistents.<V>vector().plusAll(tmpList);
		}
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
		list = ListDeltaCodec.apply(bb, this, meta.valueEncodeType);
	}

	@Override
	protected V readDeltaValue(IByteBuffer bb) {
		V value = createValue();
		value.decode(bb);
		value.initRootInfo(rootInfo, this);
		return value;
	}

	@Override
	protected void applyChanged(PVector<V> items, int tag, IByteBuffer bb) {
		ListDeltaCodec.applyChanged(items, tag, bb);
	}

	@Override
	protected void initChildrenRootInfo(Record.RootInfo root) {
		if (list.isEmpty())
			return;
		if (rootInfo == root)
			Persistents.forEach(list, this, (self, v) -> v.initRootInfo(self.rootInfo, self));
		else
			list.forEach(v -> v.initRootInfo(root, this));
	}

	@Override
	protected void initChildrenRootInfoWithRedo(Record.RootInfo root) {
		if (list.isEmpty())
			return;
		if (rootInfo == root)
			Persistents.forEach(list, this, (self, v) -> v.initRootInfoWithRedo(self.rootInfo, self));
		else
			list.forEach(v -> v.initRootInfoWithRedo(root, this));
	}

	@SuppressWarnings("unchecked")
	private static <V extends Bean> PVector<V> copyElements(PVector<V> source) {
		return Persistents.mapVector(source, v -> (V)v.copy());
	}

	private void assignCopied(PVector<V> copied) {
		if (copied.isEmpty()) {
			clear();
			return;
		}
		if (isManaged()) {
			//noinspection unchecked
			var listLog = (ListTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			Persistents.forEach(copied, this, (self, v) -> v.initRootInfoWithRedo(self.rootInfo, self));
			if (!listLog.getValue().isEmpty())
				listLog.clear();
			listLog.addAll(copied);
		} else
			list = copied;
	}

	@Override
	public PList2<V> copy() {
		// 深拷贝值，避免副本继续引用原记录的受管 Bean。
		var copy = new PList2<>(meta);
		copy.list = copyElements(getList());
		return copy;
	}

	/** 深拷贝元素赋值：2 系值可变，避免两个容器共享同一 Bean 引用。 */
	public void assign(PList2<V> plist) {
		if (this == plist)
			return; // 避免自赋值先 clear 导致原内容丢失
		// 先拷贝全部元素，成功后才清空。
		assignCopied(copyElements(plist.getList()));
	}

	/** 从 Data 列表单趟构造元素并整体替换，避免逐条 add 与中间列表。 */
	public <D extends Data> void assignData(List<D> dataList) {
		if (dataList.isEmpty()) {
			clear();
			return;
		}
		var copied = Persistents.mapList(dataList, d -> {
			//noinspection ConstantValue
			if (d == null)
				throw new IllegalArgumentException("null item");
			var v = createValue();
			v.assign(d);
			return v;
		});
		assignCopied(copied);
	}

	@Override
	public void encode(ByteBuffer bb) {
		var tmp = getList();
		bb.WriteUInt(tmp.size());
		Persistents.encodeList(tmp, bb);
	}

	@Override
	public void decode(IByteBuffer bb) {
		clear();
		int n = bb.ReadUIntPositive();
		if (n == 0)
			return;
		// 暂存后一次性批量写入。
		var items = new ArrayList<V>(initialDecodeCapacity(n));
		for (int i = n; i > 0; i--) {
			V v = meta.createValue();
			v.decode(bb);
			items.add(v);
		}
		addAll(items);
	}

	public <D extends Data> void addAllData(Collection<D> dataList) {
		Bean.toBeanList(dataList, this);
	}

	public <D extends Data> void toDataList(Collection<D> dataList) {
		Bean.toDataList(getList(), dataList);
	}

	public <D extends Data> ArrayList<D> toDataList() {
		var beanList = getList();
		var dataList = new ArrayList<D>(beanList.size());
		Bean.toDataList(beanList, dataList);
		return dataList;
	}

	@Override
	public TransactionLog createLog(ChangeCaptureMode mode) {
		return mode == ChangeCaptureMode.NONE ? new ListTxnLog<>(this, list)
			: new TrackedBeanListTxnLog<>(this, list);
	}

	@Override
	public BeanChange createChange(@Nullable TransactionLog finalLog) {
		if (finalLog == null)
			return new List2Change<>(variableId(), this, meta, null, null);
		//noinspection unchecked
		var delta = (TrackedBeanListTxnLog<V>)finalLog;
		return new List2Change<>(variableId(), this, meta, delta.getOperations(), delta.addedIdentities());
	}
}
