package Zeze.Dbh2;

import Zeze.Raft.Log;
import Zeze.Raft.RaftLog;
import Zeze.Raft.StateMachine;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Procedure;

/** 迁移中止后源桶解冻恢复服务（MIGRATING/FROZEN -> SERVING）并清理脏键的 Raft 日志。 */
public class LogAbortMigration extends Log {
	public static final int TypeId_ = Zeze.Transaction.Bean.hash32(LogAbortMigration.class.getName());

	private long migrationId;

	public LogAbortMigration() {
		super(null);
	}

	public LogAbortMigration(long migrationId) {
		super(null);
		this.migrationId = migrationId;
	}

	@Override
	public long typeId() {
		return TypeId_;
	}

	@Override
	public void apply(RaftLog holder, StateMachine stateMachine) throws Exception {
		var sm = (Dbh2StateMachine)stateMachine;
		if (!sm.abortMigration(migrationId))
			setApplyResultCode(Procedure.RaftRetry);
	}

	@Override
	public void encode(ByteBuffer bb) {
		super.encode(bb);
		bb.WriteLong(migrationId);
	}

	@Override
	public void decode(IByteBuffer bb) {
		super.decode(bb);
		migrationId = bb.ReadLong();
	}
}
