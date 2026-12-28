package Zeze.Dbh2;

import java.util.Objects;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Raft.Log;
import Zeze.Raft.RaftLog;
import Zeze.Raft.StateMachine;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

/** 事务批量预写入（Prepare）的 Raft 日志：在 apply 内按全局日志序完成 epoch/状态校验、加锁与栅栏检查。 */
public class LogPrepareBatch extends Log {
	public static final int TypeId_ = Zeze.Transaction.Bean.hash32(LogPrepareBatch.class.getName());

	private BPrepareBatch.@Nullable Data argument;

	public LogPrepareBatch() {
		this(null);
	}

	public LogPrepareBatch(@Nullable PrepareBatch req) {
		super(req);
		if (null != req)
			this.argument = req.Argument;
	}

	@Override
	public long typeId() {
		return TypeId_;
	}

	@Override
	public void apply(RaftLog holder, StateMachine stateMachine) throws Exception {
		var sm = (Dbh2StateMachine)stateMachine;
		setApplyResultCode(sm.prepareBatch(Objects.requireNonNull(argument)));
	}

	@Override
	public void encode(ByteBuffer bb) {
		super.encode(bb);
		Objects.requireNonNull(argument).encode(bb);
	}

	@Override
	public void decode(IByteBuffer bb) {
		super.decode(bb);
		argument = new BPrepareBatch.Data();
		argument.decode(bb);
	}
}
