package Zeze.Raft.RocksRaft;

import org.jspecify.annotations.Nullable;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Util.IntHashMap;

/**
 * Bean 修改的聚合日志：按 variableId 汇集各字段的子日志，提交时逐级向上收集成日志树。
 */
public class LogBean extends Log {
	private static final int TYPE_ID = Zeze.Util.StableHash.hash32("Zeze.Raft.RocksRaft.LogBean");
	static final int DYNAMIC_FIELD_LOG = Zeze.Util.StableHash.hash32("Zeze.Raft.RocksRaft.DynamicFieldLog");

	@Nullable DynamicField dynamicField() {
		return null;
	}

	private @Nullable IntHashMap<Log> variables;
	private @Nullable Bean self;

	public LogBean() {
		super(TYPE_ID);
	}

	public LogBean(int typeId) {
		super(typeId);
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

	Bean requireThis() {
		var s = self;
		if (s == null)
			throw new IllegalStateException("RocksRaft LogBean self is not initialized");
		return s;
	}

	public final void setThis(@Nullable Bean value) {
		self = value;
	}

	// LogBean仅在_final_commit的Collect过程中创建，不会参与Savepoint。
	@Override
	public Log beginSavepoint() {
		throw new UnsupportedOperationException();
	}

	@Override
	public void endSavepoint(Savepoint currentSp) {
		throw new UnsupportedOperationException();
	}

	@Override
	public void encode(ByteBuffer bb) {
		var vars = variables;
		if (vars != null) {
			bb.WriteUInt(vars.size());
			vars.foreach((key, log) -> {
				var field = log instanceof LogBean child ? child.dynamicField() : null;
				int variableId = log.getVariableId();
				bb.WriteInt4(field != null ? DYNAMIC_FIELD_LOG : log.getTypeId());
				bb.WriteUInt(variableId);
				if (field != null) {
					field.encodeOwner(bb, variableId);
					bb.WriteInt4(log.getTypeId());
				}
				log.encode(bb);
			});
		} else
			bb.WriteUInt(0);
	}

	@Override
	public void decode(IByteBuffer bb) {
		int n = bb.ReadUInt();
		if (n > 0) {
			var variables = getVariablesOrNew();
			variables.clear();
			for (; n > 0; --n) {
				var typeId = bb.ReadInt4();
				var varId = bb.ReadUInt();
				var log = typeId == DYNAMIC_FIELD_LOG
						? DynamicField.newLog(bb.ReadLong(), varId, bb.ReadInt4())
						: create(typeId);
				log.setVariableId(varId);
				log.decode(bb);

				variables.put(varId, log);
			}
		} else if (variables != null)
			variables.clear();
	}

	// 仅发生在事务执行期间。decode-Apply不会执行到这里。
	@Override
	public void collect(Changes changes, Bean recent, Log vlog) {
		int id = vlog.getVariableId();
		// RecordAccessed 的 put/remove 日志保留编号 0。
		if (id < 0 || id > Bean.MAX_VARIABLE_ID || (id == 0 && !(recent instanceof Transaction.RecordAccessed)))
			throw new IllegalStateException("invalid field id " + id + " in " + recent.getClass().getName());
		var previous = getVariablesOrNew().putIfAbsent(id, vlog);
		if (previous != null && previous != vlog)
			throw new IllegalStateException("duplicate field id " + id + " in " + recent.getClass().getName());
		if (previous == null)
			changes.collect(recent, this); // 向上传递
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		ByteBuffer.BuildSortedString(sb, variables);
		return sb.toString();
	}
}
