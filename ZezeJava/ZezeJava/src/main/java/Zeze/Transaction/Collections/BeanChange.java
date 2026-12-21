package Zeze.Transaction.Collections;

import java.util.Arrays;
import java.util.Comparator;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Change;
import Zeze.Util.IntHashMap;
import org.jspecify.annotations.Nullable;

/** Bean 的最终变更，聚合各成员变量的变更，按 variableId 索引，随事务收集向上传递。 */
public class BeanChange implements Change {
	private final int variableId;
	private final @Nullable Bean self;
	private @Nullable IntHashMap<Change> variables;

	public BeanChange(int varId, @Nullable Bean self) {
		variableId = varId;
		this.self = self;
	}

	@Override
	public final int getVariableId() {
		return variableId;
	}

	public final @Nullable IntHashMap<Change> getVariables() {
		return variables;
	}

	public final IntHashMap<Change> getVariablesOrNew() {
		var variables = this.variables;
		if (variables == null)
			this.variables = variables = new IntHashMap<>();
		return variables;
	}

	public final @Nullable Bean getThis() {
		return self;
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
	public boolean addChild(Bean source, Change child) {
		return getVariablesOrNew().putIfAbsent(child.getVariableId(), child) == null;
	}

	/** 整棵日志树收集完成后释放临时构建索引。 */
	public void finishCollect() {
	}
}
