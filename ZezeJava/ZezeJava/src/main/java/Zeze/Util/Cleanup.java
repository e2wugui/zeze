package Zeze.Util;

import org.jspecify.annotations.Nullable;

/** 顺序执行清理动作，全部尝试后再抛出首个异常。由当前清理线程独占。 */
public final class Cleanup {
	private @Nullable Throwable failure;

	public Cleanup() {
	}

	/** 回滚时保留原始异常，由调用方重新抛出。 */
	public Cleanup(Throwable cause) {
		failure = cause;
	}

	public void add(Throwable error) {
		if (error instanceof InterruptedException)
			Thread.currentThread().interrupt();
		if (failure == null)
			failure = error;
		else if (failure != error)
			failure.addSuppressed(error);
	}

	public void run(Action0 action) {
		try {
			action.run();
		} catch (Throwable error) {
			add(error);
		}
	}

	public void throwIfFailed() {
		if (failure != null)
			throw Task.forceThrow(failure);
	}
}
