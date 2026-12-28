package Zeze.Dbh2;

import Zeze.Raft.Log;
import Zeze.Raft.RaftLog;
import Zeze.Raft.StateMachine;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Procedure;

/** 源桶冻结读写进入终态切换（MIGRATING -> FROZEN）的 Raft 日志。 */
public class LogFreezeMigration extends Log {
	public static final int TypeId_ = Zeze.Transaction.Bean.hash32(LogFreezeMigration.class.getName());

	private long migrationId;

	public LogFreezeMigration() {
		super(null);
	}

	public LogFreezeMigration(long migrationId) {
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
		if (!sm.freezeMigration(migrationId))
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
