package Zeze.Transaction.Collections;

import java.util.Arrays;
import java.util.Comparator;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Log;
import Zeze.Util.IntHashMap;
import org.jspecify.annotations.Nullable;

/** Bean 自身的日志：聚合各成员变量的子日志，按 variableId 索引，随事务收集向上传递。 */
public class LogBean extends Log {
	private final @Nullable Bean self;
	private @Nullable IntHashMap<Log> variables;

	public LogBean(int varId, @Nullable Bean self) {
		super(varId);
		this.self = self;
	}

	public final @Nullable IntHashMap<Log> getVariables() {
		return variables;
	}

	public final IntHashMap<Log> getVariablesOrNew() {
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
				var logs = new Log[size];
				int idx = 0;
				for (var it = vars.iterator(); it.moveToNext(); )
					logs[idx++] = it.value();
				Arrays.sort(logs, Comparator.comparingInt(Log::getVariableId));
				int lastVarId = 0;
				for (var log : logs)
					lastVarId = encodeChild(bb, lastVarId, log);
			}
		}
		bb.WriteByte(0);
	}

	private static int encodeChild(ByteBuffer bb, int lastVarId, Log log) {
		int varId = log.getVariableId();
		if (log.isFramedDelta()) {
			var frame = ByteBuffer.Allocate();
			log.encode(frame);
			lastVarId = bb.WriteTag(lastVarId, varId, IByteBuffer.BYTES);
			bb.WriteBytes(frame.Bytes, frame.ReadIndex, frame.size());
		} else {
			lastVarId = bb.WriteTag(lastVarId, varId, log.wireType());
			log.encode(bb);
		}
		return lastVarId;
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		ByteBuffer.BuildSortedString(sb, variables);
		return sb.toString();
	}

	/** 返回是否需将当前节点挂接到父节点，不向上遍历。 */
	public boolean addChild(Bean source, Log child) {
		return getVariablesOrNew().putIfAbsent(child.getVariableId(), child) == null;
	}

	/** 整棵日志树收集完成后释放临时构建索引。 */
	public void finishCollect() {
	}
}
