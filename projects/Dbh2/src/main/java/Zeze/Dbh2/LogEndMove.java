package Zeze.Dbh2;

import java.util.Objects;

import org.jspecify.annotations.Nullable;

import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Raft.Log;
import Zeze.Raft.RaftLog;
import Zeze.Raft.StateMachine;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;

/**
 * 结束桶迁移的 Raft 日志。
 */
public class LogEndMove extends Log {
	public static final int TypeId_ = Zeze.Transaction.Bean.hash32(LogEndMove.class.getName());

	private BBucketMeta.@Nullable Data to;
	private long expectedSplitSyncSeq;

	public LogEndMove() {
		super(null);
	}

	public LogEndMove(BBucketMeta.Data to, long expectedSplitSyncSeq) {
		super(null);
		this.to = to;
		this.expectedSplitSyncSeq = expectedSplitSyncSeq;
	}

	public BBucketMeta.@Nullable Data getTo() {
		return to;
	}

	public long getExpectedSplitSyncSeq() {
		return expectedSplitSyncSeq;
	}

	@Override
	public long typeId() {
		return TypeId_;
	}

	@Override
	public void apply(RaftLog holder, StateMachine stateMachine) throws Exception {
		var sm = (Dbh2StateMachine)stateMachine;
		if (!sm.endMove(Objects.requireNonNull(to), expectedSplitSyncSeq))
			setApplyResultCode(Zeze.Transaction.Procedure.RaftRetry);
	}

	@Override
	public void encode(ByteBuffer bb) {
		super.encode(bb);
		//noinspection DataFlowIssue
		to.encode(bb);
		bb.WriteLong(expectedSplitSyncSeq);
	}

	@Override
	public void decode(IByteBuffer bb) {
		super.decode(bb);
		to = new BBucketMeta.Data();
		to.decode(bb);
		expectedSplitSyncSeq = bb.ReadLong();
	}
}
