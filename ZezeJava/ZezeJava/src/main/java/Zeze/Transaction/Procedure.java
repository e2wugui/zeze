package Zeze.Transaction;

import Zeze.Application;
import Zeze.IModule;
import Zeze.Util.FuncLong;
import Zeze.Util.TaskCanceledException;
import Zeze.Util.ZezeCounter;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import Zeze.Util.ZezeCounter.ProcedureCounter;

/** 存储过程：封装业务动作在事务中的嵌套执行（保存点、提交/回滚与结果码），是事务的业务入口。 */
public class Procedure {
	public static final long Success = 0;
	public static final long Exception = -1;
	public static final long TooManyTry = -2;
	public static final long NotImplement = -3;
	public static final long Unknown = -4;
	public static final long ErrorSavepoint = -5;
	public static final long LogicError = -6;
	public static final long RedoAndRelease = -7;
	public static final long AbortException = -8;
	public static final long ProviderNotExist = -9;
	public static final long Timeout = -10;
	public static final long CancelException = -11;
	public static final long DuplicateRequest = -12;
	public static final long ErrorRequestId = -13;
	public static final long ErrorSendFail = -14;
	public static final long RaftRetry = -15;
	public static final long RaftApplied = -16;
	public static final long RaftExpired = -17;
	public static final long Closed = -18;
	public static final long Busy = -19;
	public static final long AuthFail = -20;
	public static final long FailSend = -21;
	public static final long FailDiscard = -22;
	// >0 用户自定义。

	@FunctionalInterface
	public interface ILogAction {
		void run(@Nullable Throwable ex, long result, Procedure p, String message);
	}

	private static final Logger logger = LogManager.getLogger(Procedure.class);
	public static final boolean ENABLE_DEBUG_LOG = logger.isDebugEnabled();
	public static final boolean ENABLE_TRACE_LOG = logger.isTraceEnabled();
	@SuppressWarnings("CanBeFinal")
	public static @Nullable ILogAction logAction = Procedure::defaultLogAction;

	public static void defaultLogAction(@Nullable Throwable ex, long result, Procedure p,
										String message) {
		Level level;
		if (ex != null)
			level = Level.ERROR;
		else if (result != 0)
			level = p.zeze.getConfig().getProcessReturnErrorLogLevel();
		else if (ENABLE_TRACE_LOG)
			level = Level.TRACE;
		else
			return;

		var moduleId = 0;
		var errCode = result;
		if (result > 0) {
			moduleId = IModule.getModuleId(result);
			errCode = IModule.getErrorCode(result);
		}
		if (null == ex)
			logger.log(level, "Procedure={} Return={}:{} {}", p, moduleId, errCode, message);
		else
			logger.log(level, "Procedure={} Return={}:{} {}", p, moduleId, errCode, message, ex);
	}

	private final Application zeze;
	private final TransactionLevel level;
	private @Nullable FuncLong action;
	private final String actionName;

	// 用于继承方式实现 Procedure。
	public Procedure(Application app) {
		zeze = app;
		level = TransactionLevel.Serializable;
		actionName = getClass().getName();
	}

	public Procedure(Application app, @Nullable FuncLong action, @Nullable String actionName,
					 @Nullable TransactionLevel level) {
		zeze = app;
		this.level = level != null ? level : TransactionLevel.Serializable;
		this.action = action;
		this.actionName = actionName != null && !actionName.isEmpty()
				? actionName
				: (action != null ? action : this).getClass().getName();
	}

	public final Application getZeze() {
		return zeze;
	}

	public final TransactionLevel getTransactionLevel() {
		return level;
	}

	public final @Nullable FuncLong getAction() {
		return action;
	}

	public final void setAction(@Nullable FuncLong action) {
		this.action = action;
	}

	public final String getActionName() {
		return actionName;
	}

	private @Nullable ProcedureCounter procedureCounter; // 名字自构造恒定，懒解析一次终身复用

	/** 事务度量handle：懒解析一次；Transaction/ProcedureLockWatcher等经此复用同一handle。 */
	public final ZezeCounter.ProcedureCounter procedureCounter() {
		var c = procedureCounter;
		if (c == null)
			procedureCounter = c = ZezeCounter.instance.allocProcedureCounter(actionName);
		return c;
	}

	/**
	 * 创建 Savepoint 并执行。
	 * 嵌套 Procedure 实现，
	 *
	 * @return 0 success; other means error.
	 */
	public final long call() {
		long result = Exception;
		var currentT = Transaction.getCurrent();
		if (currentT == null) {
			long timeBegin = System.nanoTime();
			try {
				currentT = Transaction.create(zeze.getLocks());
				currentT.getProcedureStack().add(this); // 在栈底加一层root procedure对象,在事务执行的其它阶段也能获取到
				currentT.profiler.onProcedureBegin(actionName, timeBegin);
				procedureCounter().start();
				// 事务主循环在 Transaction.perform 中，perform 会回调本方法执行嵌套保存点。
				return result = currentT.perform(this);
			} finally {
				if (currentT != null) {
					try {
						var curTime = System.nanoTime();
						var runTime = curTime - timeBegin;
						procedureCounter().end(result, runTime);
						currentT.profiler.onProcedureEnd(actionName, curTime, runTime);
					} catch (Throwable e) { // logger.error
						logger.error("Procedure diagnostics failed: {}", this, e);
					} finally {
						currentT.reuseTransaction();
					}
				}
			}
		}

		currentT.verifyRunning(); // 终局回调不能同步开启新的 Procedure。
		currentT.begin();
		currentT.getProcedureStack().add(this);
		try {
			result = process();
			currentT.verifyRunning(); // 防止应用抓住了异常，通过return方式返回。

			if (result == Success) {
				currentT.commit();
				return Success;
			}
			currentT.rollback();
			var tmpLogAction = logAction;
			if (tmpLogAction != null) {
				try {
					tmpLogAction.run(null, result, this, "");
				} catch (Throwable e) { // logger.error
					// 当前保存点已经回滚，日志异常不能进入下方再次 rollback 的分支。
					logger.error("Procedure logAction failed: {}", this, e);
				}
			}
			return result;
		} catch (GoBackZeze goBackZeze) {
			// 单独抓住这个异常，是为了能原样抛出，并且使用不同的级别记录日志。
			// 对状态正确性没有影响。
			currentT.rollback();
			logger.info("GoBackZeze({}): {}", goBackZeze.getMessage(), this);
			throw goBackZeze;
		} catch (Throwable e) { // logger, rethrow AssertionError
			currentT.rollback();
			currentT.addLogAction(() -> {
				var tmpLogAction = logAction;
				if (tmpLogAction != null)
					tmpLogAction.run(e, Exception, this, "");
			});
			// 验证状态：Running状态将吃掉所有异常。
			currentT.verifyRunning();
			// 对于 unit test 的异常及范式 D 租约停机错误原样抛出，绝不被吞成 Procedure.Exception
			if (e instanceof AssertionError || e instanceof Application.LeaseHaltedError)
				throw (Error)e;
			// 回滚当前存储过程，不中断事务，外层存储过程判断结果自己决定是否继续。
			return e instanceof TaskCanceledException ? CancelException : Exception;
		} finally {
			currentT.getProcedureStack().removeLast();
		}
	}

	protected long process() throws Exception {
		return action != null ? action.call() : NotImplement;
	}

	@Override
	public String toString() {
		return actionName;
	}
}
