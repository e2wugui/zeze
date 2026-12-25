package Zeze.Arch;

import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import Zeze.Builtin.ProviderDirect.ModuleRedirectAllResult;
import Zeze.Net.Binary;
import Zeze.Net.Service;
import Zeze.Transaction.Procedure;
import Zeze.Util.IntHashMap;
import org.jspecify.annotations.Nullable;

/**
 * RedirectAll 的汇聚上下文：按并发级别收集各 hash 分组的结果，完成或超时后触发 future。
 */
public final class RedirectAllContext<R extends RedirectResult> extends Service.ManualContext {
	private final int concurrentLevel;
	private final IntHashMap<R> hashResults = new IntHashMap<>(); // <hash, result>
	private volatile int resultCount;
	private final @Nullable Function<@Nullable Binary, R> resultDecoder;
	private final @Nullable RedirectAllFutureImpl<R> future;
	private final ReentrantLock lock = new ReentrantLock();

	public RedirectAllContext(int concurrentLevel, @Nullable Function<@Nullable Binary, R> resultDecoder) {
		this.concurrentLevel = concurrentLevel;
		this.resultDecoder = resultDecoder;
		future = resultDecoder != null ? new RedirectAllFutureImpl<>() : null;
	}

	public int getConcurrentLevel() {
		return concurrentLevel;
	}

	// 只用于AllDone时获取所有结果, 此时不会再修改hashResults所以没有并发问题
	public IntHashMap<R> getAllResults() {
		return hashResults;
	}

	public @Nullable RedirectAllFuture<R> getFuture() {
		return future;
	}

	void lock() {
		lock.lock();
	}

	void unlock() {
		lock.unlock();
	}

	// RedirectAllFutureImpl.await() 据此拦截“当前线程持本ctx锁时挂起等待”的死锁
	boolean isLockHeldByCurrentThread() {
		return lock.isHeldByCurrentThread();
	}

	public boolean isCompleted() {
		return resultCount >= concurrentLevel || isTimeout();
	}

	@Override
	public void onRemoved() {
		lock();
		try {
			if (isCompleted() && future != null)
				future.allDone(this);
		} finally {
			unlock();
		}
	}

	// 这里处理真正redirect发生时，从远程返回的结果。
	public void processResult(ModuleRedirectAllResult res) {
		lock();
		try {
			if (isCompleted())
				return; // 如果已经超时,那就只能忽略后续的结果了
			for (var e : res.Argument.getHashes().entrySet()) {
				int hash = e.getKey();
				var resultData = e.getValue();
				var resultCode = resultData.getReturnCode();
				if (resultDecoder != null) {
					R result = resultDecoder.apply(resultCode == Procedure.Success ? resultData.getParams() : null);
					result.setHash(hash);
					result.setResultCode(resultCode);
					if (hashResults.putIfAbsent(hash, result) == null) { // 不可能回复相同hash的多个结果,忽略掉后面的好了
						resultCount = hashResults.size();
						if (future != null)
							future.result(this, result);
					}
				} else {
					//noinspection DataFlowIssue
					hashResults.put(hash, null);
					resultCount = hashResults.size();
				}
			}
			if (hashResults.size() >= concurrentLevel) {
				var service = getService();
				if (service != null)
					service.tryRemoveManualContext(getSessionId());
			}
		} finally {
			unlock();
		}
	}
}
