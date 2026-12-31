package Zeze;

import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Arch.Gen.GenModule;
import Zeze.Metadata.DynamicRegistry;
import Zeze.Metadata.Schema;
import Zeze.Netty.HttpServer;
import Zeze.Util.Action0;
import Zeze.Util.Action1;
import Zeze.Util.Cleanup;
import Zeze.Util.Func0;
import org.jspecify.annotations.Nullable;

/**
 * 一次性应用基类：提供模块表、动态扩展、服务访问与统一启停生命周期。
 * 构造期间只组装依赖，startManaged 串行启动，stop 逆序尝试全部清理。
 * 清理动作在启动前登记，必须能处理部分启动。失败保留首个异常，后续异常加入 suppressed。
 */
public abstract class AppBase extends ReentrantLock implements AutoCloseable {
	private enum State { CREATED, STARTING, STARTED, STOPPING, STOPPED }

	private final ArrayDeque<Action0> cleanup = new ArrayDeque<>();
	private volatile State state = State.CREATED;
	private boolean notified;
	private @Nullable Runnable detach;

	// 模块表由框架管理，统一按模块全名登记。
	protected final ConcurrentHashMap<String, IModule> modules = new ConcurrentHashMap<>();

	/** 只发布已启动的实例。直接 close 与 stopInstance 共享同一条释放路径。 */
	public static final class Singleton<T extends AppBase> {
		private final AtomicReference<@Nullable T> current = new AtomicReference<>();
		private boolean starting;

		public T get() {
			var app = current.get();
			if (app == null || ((AppBase)app).state != State.STARTED)
				throw new IllegalStateException("App has not been started");
			return app;
		}

		public synchronized T start(Func0<T> create, Action1<T> start) throws Exception {
			var existing = current.get();
			if (existing != null) {
				if (((AppBase)existing).state != State.STARTED)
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
			AppBase managed = app;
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

	protected AppBase() {
	}

	public abstract @Nullable Application getZeze();

	public final Application requireZeze() {
		var app = getZeze();
		if (app == null)
			throw new IllegalStateException("AppBase Zeze is not initialized");
		return app;
	}

	/** 按模块类清单注册静态动态扩展并实例化模块（含按需装载/生成 redirect 子类）。 */
	public IModule[] createModules(Class<?>[] moduleClasses) {
		var zeze = getZeze();
		for (var moduleClass : moduleClasses) {
			var def = Schema.moduleDefOf(moduleClass);
			if (def == null || def.extensions().isEmpty())
				continue;
			if (zeze != null)
				zeze.registerExtensions(def.extensions());
			else
				DynamicRegistry.registerExtensions(def.extensions());
		}
		return GenModule.instance.createRedirectModules(this, moduleClasses);
	}

	public ConcurrentMap<String, IModule> getModules() {
		return modules;
	}

	public void addModule(IModule module) {
		modules.put(module.getFullName(), module);
	}

	public void removeModule(IModule module) {
		modules.remove(module.getFullName());
	}

	public void removeModule(String moduleFullName) {
		modules.remove(moduleFullName);
	}

	/** 子类全部 final 字段赋值后、模块 Register/Initialize 之前执行的装配钩子。 */
	protected void onAssemble() throws Exception {
	}

	protected final void initializeModules(IModule... ordered) throws Exception {
		try {
			onAssemble();
			for (var module : ordered)
				module.Register();
			for (var module : ordered) {
				module.Initialize(this);
				if (modules.putIfAbsent(module.getFullName(), module) != null)
					throw new IllegalStateException("duplicate module name: " + module.getFullName());
			}
		} catch (Throwable failure) {
			rollbackUninitialized(failure);
			throw failure;
		}
	}

	protected final void rollbackUninitialized(Throwable failure) {
		lock();
		try {
			if (state == State.STOPPED || state == State.STOPPING)
				return;
			drain(new Cleanup(failure));
		} finally {
			unlock();
		}
	}

	@Override
	public final void close() throws Exception {
		stop();
	}

	/** 仅允许在构造期间或持有应用锁的启动过程中登记。 */
	protected final void onStop(Action0 action) {
		if (state != State.CREATED && (state != State.STARTING || !isHeldByCurrentThread()))
			throw new IllegalStateException("Cannot register cleanup in " + state);
		cleanup.push(action);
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
		state = State.STOPPING;
		while (!cleanup.isEmpty())
			errors.run(cleanup.pop());
		var zeze = getZeze();
		if (zeze != null) {
			if (zeze.getStartState() == Application.StartState.eUninitialized)
				errors.run(zeze::closeUninitialized);
			else
				errors.run(zeze::stop);
		}
		state = State.STOPPED;
		if (detach != null) {
			detach.run();
			detach = null;
		}
	}

	/**
	 * 兼容扩展点：默认空实现，不抛出异常。
	 */
	public void startLastModules() throws Exception {
	}

	public @Nullable HttpServer getHttpServer() {
		return null;
	}

	public final HttpServer requireHttpServer() {
		var hs = getHttpServer();
		if (hs == null)
			throw new IllegalStateException("AppBase HttpServer is not initialized");
		return hs;
	}
}
