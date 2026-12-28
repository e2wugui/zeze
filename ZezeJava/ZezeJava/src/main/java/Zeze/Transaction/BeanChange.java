package Zeze.Transaction;

import java.util.Arrays;
import java.util.Comparator;
import java.util.function.Consumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Util.IntHashMap;
import org.jspecify.annotations.Nullable;

/** Bean 的最终变更，聚合各成员变量的变更，按 variableId 索引，随事务收集向上传递。 */
public class BeanChange implements Change {
	private final int variableId;
	private final @Nullable Bean source;
	private @Nullable IntHashMap<Change> variables;

	public BeanChange(@Nullable Bean source) {
		this(resolveVariableId(source), source);
	}

	private static int resolveVariableId(@Nullable Bean source) {
		if (source == null)
			return 0;
		var parent = source.parent();
		return parent != null ? parent.childVariableId(source) : 0;
	}

	protected BeanChange(int variableId, @Nullable Bean source) {
		this.variableId = variableId;
		this.source = source;
	}

	@Override
	public final int getVariableId() {
		return variableId;
	}

	public final @Nullable Change getVariableChange(int variableId) {
		return variables != null ? variables.get(variableId) : null;
	}

	public final int getVariableCount() {
		return variables != null ? variables.size() : 0;
	}

	/** 只遍历直接字段，顺序未定义。 */
	public final void forEachVariable(Consumer<? super Change> action) {
		if (variables != null)
			variables.foreachValue(action);
	}

	public final @Nullable Bean getSource() {
		return source;
	}

	@Override
	public int wireType() {
		return IByteBuffer.BEAN;
	}

	@Override
	public void encode(ByteBuffer bb) {
		var vars = variables;
		if (vars != null && !vars.isEmpty()) {
			int size = vars.size();
			if (size == 1) {
				var it = vars.iterator();
				it.moveToNext();
				encodeChild(bb, 0, it.value());
			} else {
				var changes = new Change[size];
				int idx = 0;
				for (var it = vars.iterator(); it.moveToNext(); )
					changes[idx++] = it.value();
				Arrays.sort(changes, Comparator.comparingInt(Change::getVariableId));
				int lastVarId = 0;
				for (var change : changes)
					lastVarId = encodeChild(bb, lastVarId, change);
			}
		}
		bb.WriteByte(0);
	}

	private static int encodeChild(ByteBuffer bb, int lastVarId, Change change) {
		lastVarId = bb.WriteTag(lastVarId, change.getVariableId(), change.wireType());
		change.encode(bb);
		return lastVarId;
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		ByteBuffer.BuildSortedString(sb, variables);
		return sb.toString();
	}

	/** 返回是否需将当前节点挂接到父节点，不向上遍历。 */
	protected boolean addChild(Bean source, Change child) {
		int id = child.getVariableId();
		if (id <= 0 || id > Bean.MAX_VARIABLE_ID)
			throw new IllegalStateException("invalid field id " + id + " in " + source.getClass().getName());
		var vars = variables;
		if (vars == null)
			variables = vars = new IntHashMap<>();
		var previous = vars.putIfAbsent(id, child);
		if (previous != null && previous != child)
			throw new IllegalStateException("duplicate field id " + id + " in " + source.getClass().getName());
		return previous == null;
	}

	/** 整棵日志树收集完成后释放临时构建索引。 */
	protected void finishCollect() {
	}
}
