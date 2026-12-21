package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Change;
import Zeze.Util.IdentityHashSet;
import Zeze.Util.OutInt;
import org.jspecify.annotations.Nullable;

/** PList2 的变更日志：记录 ListOp 序列与 changed（元素 Bean 的原位修改日志及最终下标）。 */
public class List2Change<V extends Bean> extends BeanChange {
	protected final List2Meta<V> meta;
	private @Nullable ArrayList<ListOp<V>> operations;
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

	public final ArrayList<ListOp<V>> getOperations() {
		return operations != null ? operations : (operations = new ArrayList<>());
	}

	final List<ListOp<V>> operationsForRead() {
		return operations != null ? operations : Collections.emptyList();
	}

	final Map<BeanChange, OutInt> changesForRead() {
		return changed != null ? changed : Collections.emptyMap();
	}

	public final HashMap<BeanChange, OutInt> getChanged() {
		var edits = changed;
		return edits != null ? edits : (changed = new HashMap<>());
	}

	@Override
	public void encode(ByteBuffer bb) {
		ListDeltaCodec.encodeBeans(bb, operationsForRead(), meta.valueEncodeType, changesForRead());
	}

	@Override
	public boolean addChild(Bean source, Change vlog) {
		var child = (BeanChange)vlog;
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
		sb.append(" operations:");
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
