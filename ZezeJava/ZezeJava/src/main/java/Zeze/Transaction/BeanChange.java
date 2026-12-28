package Zeze.Transaction;

import java.util.Arrays;
import java.util.Comparator;
import java.util.function.Consumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Util.IntHashMap;
import org.jspecify.annotations.Nullable;

/**
 * 按 Bean 的字段结构组织的增量变更。
 *
 * <p>普通 Bean 只记录发生修改的字段，每个字段通过字段 ID
 * 关联一个 {@link Change}。嵌套 Bean 的变更可以继续展开，
 * 从而形成一棵与原数据结构对应的变更树。
 *
 * <p>例如，修改角色背包中某件物品的数量，可以沿着角色、
 * 背包、物品逐层定位到数量的变化。
 *
 * <p>集合、动态 Bean 等类型由相应子类描述其特有的变更。
 *
 * @see Change
 */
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
