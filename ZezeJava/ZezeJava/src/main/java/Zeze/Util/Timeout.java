package Zeze.Util;

import Zeze.Transaction.DispatchMode;

/** 超时回调句柄：由 {@link TimeoutManager} 调度，支持通过 cancel/close 取消。 */
public class Timeout implements AutoCloseable, Action0 {
	private final TimeoutManager.TimeoutSet timeoutSet;
	private final Action0 action0;
	private final DispatchMode dispatchMode;

	Timeout(TimeoutManager.TimeoutSet timeoutSet, Action0 action0) {
		this(timeoutSet, action0, DispatchMode.Normal);
	}

	Timeout(TimeoutManager.TimeoutSet timeoutSet, Action0 action0, DispatchMode dispatchMode) {
		this.timeoutSet = timeoutSet;
		this.action0 = action0;
		this.dispatchMode = dispatchMode;
	}

	/** 供纯内存无阻塞超时动作（如仅唤醒标准 Future）在时间轮线程内联执行，避免线程池满载饿死。 */
	static Timeout direct(TimeoutManager.TimeoutSet timeoutSet, Action0 action0) {
		return new Timeout(timeoutSet, action0, DispatchMode.Direct);
	}

	/** 供关键系统超时回调（如异步 Rpc 超时派发）走独立 Critical 系统队列，避免被 Normal 任务阻塞。 */
	static Timeout critical(TimeoutManager.TimeoutSet timeoutSet, Action0 action0) {
		return new Timeout(timeoutSet, action0, DispatchMode.Critical);
	}

	TimeoutManager.TimeoutSet getTimeoutSet() {
		return timeoutSet;
	}

	public void cancel() {
		timeoutSet.remove(this); // empty timeoutSet 不用删除，很可能马上得到利用，或者被tick消灭。
	}

	@Override
	public void run() throws Exception {
		action0.run();
	}

	@Override
	public void close() {
		cancel();
	}

	public DispatchMode getDispatchMode() {
		return dispatchMode;
	}
}
