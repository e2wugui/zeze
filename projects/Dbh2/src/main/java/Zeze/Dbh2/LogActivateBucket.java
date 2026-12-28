package Zeze.Dbh2;

import java.util.Objects;
import Zeze.Builtin.Dbh2.ActivateBucket;
import Zeze.Builtin.Dbh2.BActivateBucket;
import Zeze.Raft.Log;
import Zeze.Raft.RaftLog;
import Zeze.Raft.StateMachine;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

/** 迁移目标桶激活上线（IMPORTING -> SERVING）的 Raft 日志。 */
public class LogActivateBucket extends Log {
	public static final int TypeId_ = Zeze.Transaction.Bean.hash32(LogActivateBucket.class.getName());

	private BActivateBucket.@Nullable Data argument;

	public LogActivateBucket() {
		this((ActivateBucket)null);
	}

	public LogActivateBucket(@Nullable ActivateBucket req) {
		super(req);
		if (null != req)
			argument = req.Argument;
	}

	public LogActivateBucket(BActivateBucket.Data arg) {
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
		setApplyResultCode(sm.activateBucket(Objects.requireNonNull(argument)));
	}

	@Override
	public void encode(ByteBuffer bb) {
		super.encode(bb);
		Objects.requireNonNull(argument).encode(bb);
	}

	@Override
	public void decode(IByteBuffer bb) {
		super.decode(bb);
		argument = new BActivateBucket.Data();
		argument.decode(bb);
	}
}
