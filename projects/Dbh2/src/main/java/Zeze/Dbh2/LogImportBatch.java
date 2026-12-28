package Zeze.Dbh2;

import java.util.Objects;
import Zeze.Builtin.Dbh2.BImportBatch;
import Zeze.Builtin.Dbh2.ImportBatch;
import Zeze.Raft.Log;
import Zeze.Raft.RaftLog;
import Zeze.Raft.StateMachine;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

/** 迁移目标桶导入快照或冻结后脏键终值的 Raft 日志。 */
public class LogImportBatch extends Log {
	public static final int TypeId_ = Zeze.Transaction.Bean.hash32(LogImportBatch.class.getName());

	private BImportBatch.@Nullable Data argument;

	public LogImportBatch() {
		this((ImportBatch)null);
	}

	public LogImportBatch(@Nullable ImportBatch req) {
		super(req);
		if (null != req)
			argument = req.Argument;
	}

	public LogImportBatch(BImportBatch.Data arg) {
		super(null);
		argument = arg;
	}

	@Override
	public long typeId() {
		return TypeId_;
	}

	@Override
	public void apply(RaftLog holder, StateMachine stateMachine) throws Exception {
		var sm = (Dbh2StateMachine)stateMachine;
		setApplyResultCode(sm.importBatch(Objects.requireNonNull(argument)));
	}

	@Override
	public void encode(ByteBuffer bb) {
		super.encode(bb);
		Objects.requireNonNull(argument).encode(bb);
	}

	@Override
	public void decode(IByteBuffer bb) {
		super.decode(bb);
		argument = new BImportBatch.Data();
		argument.decode(bb);
	}
}
