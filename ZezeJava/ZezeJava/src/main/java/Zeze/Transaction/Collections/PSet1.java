package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.Collection;
import java.util.function.Consumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLog;
import Zeze.Transaction.ChangeCaptureMode;
import org.jspecify.annotations.Nullable;

import Zeze.Collections.Persistents;

/** 事务 Set（1系）：不可变值按值拷贝记账；框架无 PSet2。 */
public class PSet1<V> extends PSet<V> {
	protected final Set1Meta<V> meta;

	public PSet1(Class<V> valueClass) {
		this(0, Set1Meta.get(valueClass));
	}

	// meta 须来自 Set1Meta 工厂（已拦截 Bean 类型），供生成代码静态持有。
	public PSet1(Set1Meta<V> meta) {
		this(0, meta);
	}

	public PSet1(int variableId, Set1Meta<V> meta) {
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
			var setLog = (SetTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			return setLog.add(item);
		}
		var newSet = set.plus(item);
		if (newSet == set)
			return false;
		set = newSet;
		return true;
	}

	@Override
	public boolean remove(Object item) {
		if (isManaged()) {
			//noinspection unchecked
			var setLog = (SetTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			//noinspection unchecked
			return setLog.remove((V)item);
		}
		var newSet = set.minus(item);
		if (newSet == set)
			return false;
		set = newSet;
		return true;
	}

	@Override
	public boolean addAll(Collection<? extends V> c) {
		if (c.isEmpty())
			return false;
		if (c instanceof PSet1)
			c = ((PSet1<? extends V>)c).getSet(); // 捕获不可变快照
		c.forEach(v -> {
			//noinspection ConstantValue
			if (v == null)
				throw new IllegalArgumentException("null item");
		});

		if (isManaged()) {
			//noinspection unchecked
			var setLog = (SetTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			return setLog.addAll(c);
		}
		// MapPSet.plusAll 恒创建新包装，逐项 plus 才能准确判断是否有实际变更。
		var newSet = set;
		for (V v : c)
			newSet = newSet.plus(v);
		if (newSet == set)
			return false;
		set = newSet;
		return true;
	}

	@Override
	public boolean removeAll(Collection<?> c) {
		if (c.isEmpty() || isEmpty())
			return false;
		if (isManaged()) {
			//noinspection unchecked
			var setLog = (SetTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			//noinspection unchecked
			return setLog.removeAll((Collection<? extends V>)c);
		}
		// MapPSet.minusAll 恒创建新包装，逐项 minus 才能准确判断是否有实际变更。
		var newSet = set;
		for (Object v : c)
			newSet = newSet.minus(v);
		if (newSet == set)
			return false;
		set = newSet;
		return true;
	}

	@Override
	public void clear() {
		if (isEmpty())
			return;
		if (isManaged()) {
			//noinspection unchecked
			var setLog = (SetTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			setLog.clear();
		} else
			set = Persistents.set();
	}

	@Override
	protected void applyDeltaImpl(IByteBuffer bb) {
		set = SetDeltaCodec.apply(bb, set, meta.valueCodec);
	}

	private void assignSnapshot(org.pcollections.PSet<V> items) {
		if (items.isEmpty()) {
			clear();
			return;
		}
		if (isManaged()) {
			//noinspection unchecked
			var setLog = (SetTxnLog<V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			if (!setLog.getValue().isEmpty())
				setLog.clear();
			setLog.addAll(items);
		} else
			set = items;
	}

	public void assign(PSet1<V> pset) {
		if (this == pset)
			return;
		assignSnapshot(pset.getSet());
	}

	/** 原子替换内容：先校验整批输入再写入，避免失败清空原值及受管态双重日志查找。 */
	public void assignData(Collection<? extends V> items) {
		if (items.isEmpty()) {
			clear();
			return;
		}
		items.forEach(PList::checkNotNull);
		assignSnapshot(Persistents.<V>set().plusAll(items));
	}

	/** 通过单趟 builder 构造快照并原子替换，供 IntHashSet/LongHashSet 等特化容器复用。 */
	public void assignData(int sizeHint, Consumer<Collection<V>> filler) {
		if (sizeHint == 0) {
			clear();
			return;
		}
		var copied = Persistents.buildSet(sizeHint, filler);
		copied.forEach(PList::checkNotNull);
		assignSnapshot(copied);
	}

	@Override
	public PSet1<V> copy() {
		var copy = new PSet1<>(meta);
		copy.set = getSet();
		return copy;
	}

	@Override
	public void encode(ByteBuffer bb) {
		var tmp = getSet();
		bb.WriteUInt(tmp.size());
		var encoder = meta.valueCodec.encoder;
		tmp.forEach(e -> encoder.accept(bb, e));
	}

	@Override
	public void decode(IByteBuffer bb) {
		clear();
		var decoder = meta.valueCodec.decoder;
		int n = bb.ReadUIntPositive();
		if (n == 0)
			return;
		// 暂存后一次性批量写入，与逐条 add 语义等价。
		var items = new ArrayList<V>(initialDecodeCapacity(n));
		for (int i = n; i > 0; i--) {
			items.add(decoder.apply(bb));
		}
		addAll(items);
	}

	@Override
	public TransactionLog createLog(ChangeCaptureMode mode) {
		return mode == ChangeCaptureMode.NONE ? new SetTxnLog<>(this, set)
			: new TrackedSetTxnLog<>(this, set);
	}

	@Override
	public BeanChange createChange(@Nullable TransactionLog finalLog) {
		if (finalLog == null)
			return new Set1Change<>(variableId(), this, meta, null);
		//noinspection unchecked
		var delta = (TrackedSetTxnLog<V>)finalLog;
		return new Set1Change<>(variableId(), this, meta, delta.getModified());
	}
}
