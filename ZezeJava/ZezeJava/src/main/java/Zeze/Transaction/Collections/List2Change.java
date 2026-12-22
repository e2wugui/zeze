package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.ObjIntConsumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Change;
import Zeze.Util.IdentityHashSet;
import org.jspecify.annotations.Nullable;

/** PList2 的变更日志：记录 ListOp 序列与 changed（元素 Bean 的原位修改日志及最终下标）。 */
public final class List2Change<V extends Bean> extends BeanChange {
	private static final BeanChange[] NO_CHANGES = new BeanChange[0];
	private static final int[] NO_INDICES = new int[0];

	private final List2Meta<V> meta;
	private final @Nullable ArrayList<ListOp<V>> operations;
	private BeanChange[] changed = NO_CHANGES;
	private int[] indices = NO_INDICES;
	private @Nullable IdentityHashSet<V> addSet;
	private @Nullable IdentityHashMap<Bean, BeanChange> pending;

	List2Change(int varId, @Nullable Bean source, List2Meta<V> meta,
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
		return changed.length;
	}

	/** 按子变更和最终下标遍历原位编辑，顺序未定义。 */
	public void forEachChanged(ObjIntConsumer<? super BeanChange> action) {
		for (int i = 0; i < changed.length; i++)
			action.accept(changed[i], indices[i]);
	}

	private List<ListOp<V>> operationsForRead() {
		return operations != null ? operations : Collections.emptyList();
	}

	@Override
	public void encode(ByteBuffer bb) {
		ListDeltaCodec.encodeBeans(bb, operationsForRead(), meta.valueEncodeType, changed, indices);
	}

	@Override
	protected boolean addChild(Bean source, Change change) {
		var child = (BeanChange)change;
		var item = child.getSource();
		if (item == null || addSet != null && addSet.contains(item))
			return true;
		if (pending == null)
			pending = new IdentityHashMap<>(2);
		return pending.putIfAbsent(item, child) == null;
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		sb.append(" operations:");
		ByteBuffer.BuildSortedString(sb, operationsForRead());
		sb.append(" changed:{");
		for (int i = 0; i < changed.length; i++) {
			if (i > 0)
				sb.append(", ");
			sb.append(indices[i]).append('=').append(changed[i]);
		}
		sb.append('}');
		return sb.toString();
	}

	@Override
	protected void finishCollect() {
		addSet = null;
		var edits = pending;
		if (edits == null)
			return;
		pending = null;
		var source = getSource();
		assert source != null;
		var list = ((PList2<?>)source).list;
		int capacity = Math.min(edits.size(), list.size());
		int count = 0;
		// 按身份匹配。首次命中就移除，重复引用只取首个下标，未命中的陈旧引用直接丢弃。
		for (int i = 0, n = list.size(); i < n; i++) {
			var child = edits.remove(list.get(i));
			if (child == null)
				continue;
			if (count == 0) {
				changed = new BeanChange[capacity];
				indices = new int[capacity];
			}
			changed[count] = child;
			indices[count++] = i;
			if (edits.isEmpty())
				break;
		}
		if (count < changed.length) {
			changed = Arrays.copyOf(changed, count);
			indices = Arrays.copyOf(indices, count);
		}
	}
}
