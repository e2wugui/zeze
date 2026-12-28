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

/** 源桶开启迁移（SERVING -> MIGRATING）并启动脏键追踪的 Raft 日志。 */
public class LogBeginMigration extends Log {
	public static final int TypeId_ = Zeze.Transaction.Bean.hash32(LogBeginMigration.class.getName());

	private BMigrationPlan.@Nullable Data plan;

	public LogBeginMigration() {
		super(null);
	}

	public LogBeginMigration(BMigrationPlan.Data plan) {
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
		if (!sm.beginMigration(Objects.requireNonNull(plan)))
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
