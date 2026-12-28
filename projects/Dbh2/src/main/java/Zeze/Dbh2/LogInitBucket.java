package Zeze.Dbh2;

import java.util.Objects;
import Zeze.Builtin.Dbh2.BInitBucket;
import Zeze.Builtin.Dbh2.InitBucket;
import Zeze.Raft.Log;
import Zeze.Raft.RaftLog;
import Zeze.Raft.StateMachine;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

/** 初始化桶元数据的 Raft 日志：migrationId==0 直接进入 SERVING，>0 进入 IMPORTING。 */
public class LogInitBucket extends Log {
	public static final int TypeId_ = Zeze.Transaction.Bean.hash32(LogInitBucket.class.getName());

	private BInitBucket.@Nullable Data argument;

	public LogInitBucket() {
		this((InitBucket)null);
	}

	public LogInitBucket(@Nullable InitBucket req) {
		super(req);
		if (null != req)
			argument = req.Argument;
	}

	public LogInitBucket(BInitBucket.Data arg) {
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
		setApplyResultCode(sm.initBucket(Objects.requireNonNull(argument)));
	}

	@Override
	public void encode(ByteBuffer bb) {
		super.encode(bb);
		Objects.requireNonNull(argument).encode(bb);
	}

	@Override
	public void decode(IByteBuffer bb) {
		super.decode(bb);
		argument = new BInitBucket.Data();
		argument.decode(bb);
	}
}
