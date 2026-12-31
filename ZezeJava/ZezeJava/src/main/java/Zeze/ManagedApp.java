package Zeze;

import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Netty.HttpServer;
import Zeze.Netty.Netty;
import Zeze.Util.Action0;
import Zeze.Util.Action1;
import Zeze.Util.Cleanup;
import Zeze.Util.Func0;
import org.jspecify.annotations.Nullable;

/**
 * 一次性应用。构造期间只组装依赖，startManaged 串行启动，stop 逆序尝试全部清理。
 * 清理动作在启动前登记，必须能处理部分启动。失败保留首个异常，后续异常加入 suppressed。
 */
public abstract class ManagedApp extends AppBase implements AutoCloseable {
	private enum State { CREATED, STARTING, STARTED, STOPPING, STOPPED }

	private final ArrayDeque<Action0> cleanup = new ArrayDeque<>();
	private volatile State state = State.CREATED;

	private final ArrayDeque<Action0> afterStop = new ArrayDeque<>();
	private boolean notified;
	private @Nullable Runnable detach;

	/** 只发布已启动的实例。直接 close 与 stopInstance 共享同一条释放路径。 */
	public static final class Singleton<T extends ManagedApp> {
		private final AtomicReference<@Nullable T> current = new AtomicReference<>();
		private boolean starting;

		public T get() {
			var app = current.get();
			if (app == null || ((ManagedApp)app).state != State.STARTED)
				throw new IllegalStateException("App has not been started");
			return app;
		}

		public synchronized T start(Func0<T> create, Action1<T> start) throws Exception {
			var existing = current.get();
			if (existing != null) {
				if (((ManagedApp)existing).state != State.STARTED)
					throw new IllegalStateException("App is stopping");
				return existing;
			}
			if (starting)
				throw new IllegalStateException("Reentrant singleton startup");
			starting = true;
			try {
				return publish(create.call(), start);
			} finally {
				starting = false;
			}
		}

		private T publish(T app, Action1<T> start) throws Exception {
			ManagedApp managed = app;
			managed.lock();
			try {
				start.run(app);
				if (!managed.isRunning())
					throw new IllegalStateException("App startup did not complete");
				managed.detach = () -> current.compareAndSet(app, null);
				current.set(app);
				return app;
			} catch (Throwable failure) {
				new Cleanup(failure).run(app::stop);
				throw failure;
			} finally {
				managed.unlock();
			}
		}

		public void stop() throws Exception {
			T app;
			synchronized (this) {
				app = current.get();
			}
			if (app != null)
				app.stop();
		}
	}

	protected final void initializeModules(IModule... ordered) throws Exception {
		try {
			for (var module : ordered) {
				module.Initialize(this);
				if (modules.putIfAbsent(module.getFullName(), module) != null)
					throw new IllegalStateException("duplicate module name: " + module.getFullName());
			}
		} catch (Throwable failure) {
			new Cleanup(failure).run(this::stop);
			throw failure;
		}
	}

	protected final void afterApplicationStop(Action0 action) {
		if (state != State.CREATED)
			throw new IllegalStateException("Already started");
		afterStop.push(action);
	}

	@Override
	public final void close() throws Exception {
		stop();
	}

	protected ManagedApp(@Nullable HttpServer httpServer) {
		super(httpServer);
	}

	/** 仅允许在构造期间或持有应用锁的启动过程中登记。 */
	protected final void onStop(Action0 action) {
		if (state != State.CREATED && (state != State.STARTING || !isHeldByCurrentThread()))
			throw new IllegalStateException("Cannot register cleanup in " + state);
		cleanup.push(action);
	}

	protected final void startHttp(@Nullable String host, int port) throws Exception {
		var server = requireHttpServer();
		var netty = new Netty();
		onStop(() -> {
			var group = netty.getEventLoopGroup();
			var closed = group.shutdownGracefully(0, 5, TimeUnit.SECONDS);
			for (var loop : group) {
				if (loop.inEventLoop())
					return; // 事件线程不能等待自身退出
			}
			closed.syncUninterruptibly();
		});
		startComponent(() -> server.start(netty, host, port).sync(), server::close);
	}

	protected final void startComponent(Action0 start, Action0 stop) throws Exception {
		if (state != State.STARTING || !isHeldByCurrentThread())
			throw new IllegalStateException("Cannot start component in " + state);
		onStop(stop);
		start.run();
	}

	protected final void startManaged(Action0 startup) throws Exception {
		lock();
		try {
			if (state == State.STARTED)
				return;
			if (state != State.CREATED)
				throw new IllegalStateException(getClass().getName() + " cannot start in " + state);
			state = State.STARTING;
			try {
				var zeze = requireZeze();
				zeze.start();
				startup.run();
				state = State.STARTED;
			} catch (Throwable failure) {
				drain(new Cleanup(failure));
				throw failure;
			}
		} finally {
			unlock();
		}
	}

	/** 在持有 App 锁时检查，供停止前通知和异步回调使用。 */
	protected final boolean isRunning() {
		if (!isHeldByCurrentThread())
			throw new IllegalStateException("App lock required");
		return state == State.STARTED;
	}

	public final void stop() throws Exception {
		lock();
		try {
			if (state == State.STOPPED || state == State.STOPPING)
				return;
			if (state == State.STARTING)
				throw new IllegalStateException("Reentrant stop during startup");
			var errors = new Cleanup();
			drain(errors);
			errors.throwIfFailed();
		} finally {
			unlock();
		}
	}

	protected final void runBeforeStop(Action0... actions) {
		lock();
		try {
			if (!isRunning() || notified)
				return;
			notified = true;
			var errors = new Cleanup();
			for (var action : actions)
				errors.run(action);
			errors.throwIfFailed();
		} finally {
			unlock();
		}
	}

	private void drain(Cleanup errors) {
		boolean created = state == State.CREATED;
		state = State.STOPPING;
		while (!cleanup.isEmpty())
			errors.run(cleanup.pop());
		if (created)
			errors.run(() -> requireZeze().closeUninitialized());
		else
			errors.run(() -> requireZeze().stop());
		while (!afterStop.isEmpty())
			errors.run(afterStop.pop());
		state = State.STOPPED;
		if (detach != null) {
			detach.run();
			detach = null;
		}
	}
}
