package Zeze;

import Zeze.Util.Action1;
import Zeze.Util.Cleanup;
import Zeze.Util.Func0;
import org.jspecify.annotations.Nullable;

/** 仅供共享同一测试会话的用例使用。独立用例直接持有 App。 */
public final class SharedTestApp<T extends AppBase> {
	private volatile @Nullable T current;
	private boolean starting;

	public T get() {
		var app = current;
		if (app == null || !app.isRunning())
			throw new IllegalStateException("Test app has not been started");
		return app;
	}

	public T start(Func0<T> create, Action1<T> start) throws Exception {
		return start(create, start, true);
	}

	public T startFresh(Func0<T> create, Action1<T> start) throws Exception {
		return start(create, start, false);
	}

	private synchronized T start(Func0<T> create, Action1<T> start, boolean reuse) throws Exception {
		if (starting)
			throw new IllegalStateException("Reentrant test app startup");
		var existing = current;
		if (existing != null) {
			// 直接 close 或 ShutdownHook 不经过此管理器，等待其释放全部资源。
			var lock = existing.getLifecycleLock();
			if (lock.isHeldByCurrentThread() && !existing.isRunning())
				throw new IllegalStateException("Reentrant test app startup during stop");
			lock.lock();
			try {
				if (existing.isRunning()) {
					if (reuse)
						return existing;
					throw new IllegalStateException("Test app is already started");
				}
				current = null;
			} finally {
				lock.unlock();
			}
		}
		starting = true;
		try {
			var app = create.call();
			var lock = app.getLifecycleLock();
			lock.lock();
			try {
				start.run(app);
				if (!app.isRunning())
					throw new IllegalStateException("Test app startup did not complete");
				current = app;
				return app;
			} catch (Throwable failure) {
				new Cleanup(failure).run(app::stop);
				throw failure;
			} finally {
				lock.unlock();
			}
		} finally {
			starting = false;
		}
	}

	public void stop() throws Exception {
		Application.checkStopAllowed();
		synchronized (this) {
			var app = current;
			if (app != null) {
				try {
					app.stop();
				} finally {
					current = null;
				}
			}
		}
	}
}
