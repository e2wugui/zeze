package Zeze;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Arch.Gen.GenModule;
import Zeze.Metadata.DynamicRegistry;
import Zeze.Metadata.Schema;
import Zeze.Util.Action0;
import Zeze.Util.Action1;
import Zeze.Util.Cleanup;
import Zeze.Util.Func0;
import org.jspecify.annotations.Nullable;

/**
 * 一次性应用基类：提供模块表、动态扩展、服务访问与统一启停生命周期。
 * 构造期间只组装依赖，start 串行启动，stop 逆序尝试全部清理。
 * 清理动作在启动前登记，必须能处理部分启动。失败保留首个异常，后续异常加入 suppressed。
 */
public abstract class AppBase extends ReentrantLock implements AutoCloseable {
	private enum State { CREATED, ASSEMBLING, WIRING, READY, FAILED, STARTING, STARTED, STOPPING, STOPPED }

	private final ArrayDeque<Action0> cleanup = new ArrayDeque<>();
	private final ArrayList<Schema.Extension> runtimeExtensions = new ArrayList<>();
	private volatile State state = State.CREATED;
	private boolean notified;
	private @Nullable Runnable detach;

	// 模块表由框架管理，统一按模块全名登记。
	protected final ConcurrentHashMap<String, IModule> modules = new ConcurrentHashMap<>();

	/**
	 * 只发布已启动的实例。直接 close 与 stopInstance 共享同一条释放路径。
	 * 锁序始终为 {@code Singleton.lock -> AppBase.lock}；{@code detach} 仅执行无锁 CAS，避免与 ShutdownHook 死锁。
	 */
	public static final class Singleton<T extends AppBase> {
		private final AtomicReference<@Nullable T> current = new AtomicReference<>();
		private final ReentrantLock lock = new ReentrantLock();
		private boolean starting;

		public T get() {
			var app = current.get();
			if (app == null || ((AppBase)app).state != State.STARTED)
				throw new IllegalStateException("App has not been started");
			return app;
		}

		/** 幂等启动：若实例已运行则直接返回现有实例（适用于无参默认配置入口）。 */
		public T start(Func0<T> create, Action1<T> start) throws Exception {
			return start(create, start, true);
		}

		/** 严格启动：若实例已运行则抛出异常，避免静默忽略带参入口的新配置。 */
		public T startFresh(Func0<T> create, Action1<T> start) throws Exception {
			return start(create, start, false);
		}

		private T start(Func0<T> create, Action1<T> start, boolean reuseRunning) throws Exception {
			lock.lock();
			try {
				while (true) {
					var existing = current.get();
					if (existing == null)
						break;
					AppBase managed = existing;
					managed.lock();
					try {
						if (managed.state == State.STARTED) {
							if (reuseRunning)
								return existing;
							throw new IllegalStateException("App is already started");
						}
						if (managed.state == State.STOPPING)
							throw new IllegalStateException("Reentrant singleton startup during stop");
						// 跨线程直接 close/ShutdownHook 停机完成后 state 为 STOPPED 且已 detach，继续创建新实例。
					} finally {
						managed.unlock();
					}
				}
				if (starting)
					throw new IllegalStateException("Reentrant singleton startup");
				starting = true;
				try {
					return publish(create.call(), start);
				} finally {
					starting = false;
				}
			} finally {
				lock.unlock();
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
			lock.lock();
			try {
				var app = current.get();
				if (app != null)
					app.stop();
			} finally {
				lock.unlock();
			}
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

	/** 按模块类清单收集动态扩展并实例化模块（含按需装载/生成 redirect 子类）。 */
	public final IModule[] createModules(Class<?>[] moduleClasses) {
		if (state != State.CREATED)
			throw new IllegalStateException("Cannot create modules in " + state);
		if (moduleClasses.length > 0)
			state = State.ASSEMBLING;
		try {
			return constructModules(moduleClasses);
		} catch (Throwable failure) {
			state = State.FAILED;
			throw failure;
		}
	}

	private IModule[] constructModules(Class<?>[] moduleClasses) {
		var zeze = getZeze();
		for (var moduleClass : moduleClasses) {
			var def = Schema.moduleDefOf(moduleClass);
			if (def == null || def.extensions().isEmpty())
				continue;
			if (zeze != null)
				zeze.registerExtensions(def.extensions());
			else
				runtimeExtensions.addAll(def.extensions());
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

	/** 构造末尾调用一次。所有兄弟模块均可查找，但未必已完成 Initialize。 */
	protected final void wireModules(IModule... ordered) throws Exception {
		if (state != State.CREATED && state != State.ASSEMBLING)
			throw new IllegalStateException("Cannot wire modules in " + state);
		state = State.WIRING;
		try {
			for (var module : ordered) {
				if (modules.putIfAbsent(module.getFullName(), module) != null)
					throw new IllegalStateException("duplicate module name: " + module.getFullName());
			}
			for (var module : ordered) {
				if (module instanceof GenModule.RedirectModule redirect)
					redirect.bindRedirect(requireZeze().requireRedirect());
			}
			for (var module : ordered)
				module.Register();
			for (var module : ordered)
				module.Initialize(this);
			state = State.READY;
		} catch (Throwable failure) {
			state = State.FAILED;
			throw failure;
		}
	}

	@Override
	public final void close() throws Exception {
		stop();
	}

	/** 仅允许在构造期间或持有应用锁的启动过程中登记。 */
	protected final void onStop(Action0 action) {
		if (state != State.CREATED && state != State.ASSEMBLING && state != State.WIRING
				&& state != State.READY && (state != State.STARTING || !isHeldByCurrentThread()))
			throw new IllegalStateException("Cannot register cleanup in " + state);
		cleanup.push(action);
	}

	protected final void startComponent(Action0 start, Action0 stop) throws Exception {
		if (state != State.STARTING || !isHeldByCurrentThread())
			throw new IllegalStateException("Cannot start component in " + state);
		onStop(stop);
		start.run();
	}

	protected void onStart() throws Exception {
	}

	public final void start() throws Exception {
		lock();
		try {
			if (state == State.STARTED)
				return;
			if (state != State.CREATED && state != State.READY)
				throw new IllegalStateException(getClass().getName() + " cannot start in " + state);
			state = State.STARTING;
			try {
				var zeze = getZeze();
				if (zeze != null)
					zeze.startRuntime();
				if (!runtimeExtensions.isEmpty()) {
					DynamicRegistry.registerExtensions(runtimeExtensions);
					runtimeExtensions.clear();
				}
				onStart();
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
		Application.checkStopAllowed();
		lock();
		try {
			if (state == State.STOPPED || state == State.STOPPING)
				return;
			if (state == State.STARTING || state == State.WIRING)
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
		if (zeze != null)
			errors.run(zeze::stopRuntime);
		state = State.STOPPED;
		if (detach != null) {
			detach.run();
			detach = null;
		}
	}
}
