package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ObjIntConsumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Change;
import Zeze.Util.IdentityHashSet;
import Zeze.Util.OutInt;
import org.jspecify.annotations.Nullable;

/** PList2 的变更日志：记录 ListOp 序列与 changed（元素 Bean 的原位修改日志及最终下标）。 */
public final class List2Change<V extends Bean> extends BeanChange {
	private final List2Meta<V> meta;
	private final @Nullable ArrayList<ListOp<V>> operations;
	private @Nullable HashMap<BeanChange, OutInt> changed;
	private @Nullable IdentityHashSet<V> addSet;
	private @Nullable IdentityHashMap<Bean, Integer> indices;

	public List2Change(int varId, @Nullable Bean source, List2Meta<V> meta,
					@Nullable ArrayList<ListOp<V>> operations, @Nullable IdentityHashSet<V> added) {
		super(varId, source);
		this.meta = meta;
		this.operations = operations;
		addSet = added;
	}

	public int getOperationCount() {
		return operations != null ? operations.size() : 0;
	}

	public ListOp<V> getOperation(int index) {
		return operationsForRead().get(index);
	}

	public int getChangedCount() {
		return changed != null ? changed.size() : 0;
	}

	/** 按子变更和最终下标遍历原位编辑，顺序未定义。 */
	public void forEachChanged(ObjIntConsumer<? super BeanChange> action) {
		if (changed != null)
			changed.forEach((child, index) -> action.accept(child, index.value));
	}

	private List<ListOp<V>> operationsForRead() {
		return operations != null ? operations : Collections.emptyList();
	}

	private Map<BeanChange, OutInt> changesForRead() {
		return changed != null ? changed : Collections.emptyMap();
	}

	HashMap<BeanChange, OutInt> changedForWrite() {
		var edits = changed;
		return edits != null ? edits : (changed = new HashMap<>());
	}

	@Override
	public void encode(ByteBuffer bb) {
		ListDeltaCodec.encodeBeans(bb, operationsForRead(), meta.valueEncodeType, changesForRead());
	}

	@Override
	protected boolean addChild(Bean source, Change vlog) {
		var child = (BeanChange)vlog;
		var item = child.getSource();
		if (item == null || addSet != null && addSet.contains(item)) return true;
		if (changed != null && changed.containsKey(child)) return false;
		if (indices == null) {
			var list = ((PList2<?>)source).list;
			indices = new IdentityHashMap<>(list.size());
			for (int i = 0; i < list.size(); i++) indices.putIfAbsent(list.get(i), i);
		}
		var index = indices.get(item);
		if (index == null) return true;
		changedForWrite().put(child, new OutInt(index));
		return true;
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		sb.append(" operations:");
		ByteBuffer.BuildSortedString(sb, operationsForRead());
		sb.append(" changed:");
		ByteBuffer.BuildSortedString(sb, changesForRead());
		return sb.toString();
	}

	@Override
	protected void finishCollect() {
		indices = null;
		addSet = null;
	}
}
