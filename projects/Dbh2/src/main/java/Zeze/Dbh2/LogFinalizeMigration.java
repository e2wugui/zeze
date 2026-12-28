package Zeze.Dbh2;

import java.util.Objects;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Raft.Log;
import Zeze.Raft.RaftLog;
import Zeze.Raft.StateMachine;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Procedure;
import org.jspecify.annotations.Nullable;

/** Master 已提交迁移后，源桶完成本地收缩/置死与清理的 Raft 日志（FROZEN -> SERVING(newEpoch) | DEAD）。 */
public class LogFinalizeMigration extends Log {
	public static final int TypeId_ = Zeze.Transaction.Bean.hash32(LogFinalizeMigration.class.getName());

	private BMigrationPlan.@Nullable Data plan;

	public LogFinalizeMigration() {
		super(null);
	}

	public LogFinalizeMigration(BMigrationPlan.Data plan) {
		super(null);
		this.plan = plan;
	}

	@Override
	public long typeId() {
		return TypeId_;
	}

	@Override
	public void apply(RaftLog holder, StateMachine stateMachine) throws Exception {
		var sm = (Dbh2StateMachine)stateMachine;
		if (!sm.finalizeMigration(Objects.requireNonNull(plan)))
			setApplyResultCode(Procedure.RaftRetry);
	}

	@Override
	public void encode(ByteBuffer bb) {
		super.encode(bb);
		Objects.requireNonNull(plan).encode(bb);
	}

	@Override
	public void decode(IByteBuffer bb) {
		super.decode(bb);
		plan = new BMigrationPlan.Data();
		plan.decode(bb);
	}
}
