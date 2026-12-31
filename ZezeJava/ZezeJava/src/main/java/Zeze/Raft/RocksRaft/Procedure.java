package Zeze.Raft.RocksRaft;

import org.jspecify.annotations.Nullable;

import Zeze.Net.Protocol;
import Zeze.Raft.RaftRetryException;
import Zeze.Raft.RaftRpc;
import Zeze.Util.FuncLong;
import Zeze.Util.TaskCanceledException;
import Zeze.Util.ThrowAgainException;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * RocksRaft 存储过程：在（新建或嵌套的）事务内执行回调，按返回值提交/回滚并驱动唯一请求应答。
 */
public class Procedure {
	private static final Logger logger = LogManager.getLogger(Procedure.class);

	/** 顶层存储过程提交命运：区分已确认提交、确定未提交（未写日志或已截断）与命运未决。 */
	public enum CommitOutcome {
		UNKNOWN,
		COMMITTED,
		NOT_COMMITTED
	}

	private final Rocks rocks;
	private @Nullable FuncLong func;
	private long expectedTerm = -1;
	private CommitOutcome commitOutcome = CommitOutcome.UNKNOWN;

	/**
	 * 唯一请求去重绑定：赋入携带 {@code requestId > 0} 的 {@link RaftRpc} 后，事务提交时其 unique 与结果随日志持久化，
	 * 存根有效期内同号重发直接返回原始结果；为 {@code null} 时不写存根，重发将重新执行（调用方需保证幂等）。
	 */
	public @Nullable RaftRpc<?, ?> uniqueRequest;
	public @Nullable Protocol<?> autoResponse;

	public final void setAutoResponseResultCode(long code) {
		if (null != autoResponse)
			autoResponse.setResultCode(code);
	}

	/** 用于继承方式实现 Procedure。 */
	public Procedure(Rocks rocks) {
		this(rocks, null);
	}

	public Procedure(Rocks rocks, @Nullable FuncLong func) {
		this.rocks = rocks;
		this.func = func;
	}

	public final Rocks getRocks() {
		return rocks;
	}

	public final @Nullable FuncLong getFunc() {
		return func;
	}

	public final void setFunc(@Nullable FuncLong value) {
		func = value;
	}

	public final long getExpectedTerm() {
		return expectedTerm;
	}

	public final CommitOutcome getCommitOutcome() {
		return commitOutcome;
	}

	final void setCommitOutcome(CommitOutcome outcome) {
		commitOutcome = outcome;
	}

	/**
	 * 限定本顶层过程产生的日志只能在指定任期追加；负值保留通常的追加语义。
	 * 校验在Raft锁内进行，任期变化按RaftRetry回滚。嵌套过程由顶层过程控制提交。
	 */
	public final void setExpectedTerm(long value) {
		expectedTerm = value;
	}

	protected long process() throws Exception {
		var func = this.func;
		if (func != null)
			return func.call();
		return Zeze.Transaction.Procedure.NotImplement;
	}

	public final long call() throws Exception {
		var currentT = Transaction.getCurrent();
		if (currentT == null) {
			try {
				return Transaction.create().perform(this);
			} finally {
				Transaction.destroy();
			}
		}
		currentT.bindRocks(rocks);
		currentT.begin();
		try {
			var result = process();
			if (result == 0) {
				currentT.commit();
				return 0;
			}
			currentT.rollback();
			return result;
		} catch (ThrowAgainException | RaftRetryException e) {
			currentT.rollback();
			throw e;
		} catch (Throwable e) {
			currentT.rollback();
			if (e instanceof AssertionError)
				throw e;
			logger.error("RocksRaft Process Exception", e);
			return e instanceof TaskCanceledException
					? Zeze.Transaction.Procedure.CancelException
					: Zeze.Transaction.Procedure.Exception;
		}
	}
}
