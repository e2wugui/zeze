package Zeze;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Arch.Gen.GenModule;
import Zeze.Metadata.DynamicRegistry;
import Zeze.Metadata.Schema;
import Zeze.Util.Action0;
import Zeze.Util.Cleanup;
import org.jspecify.annotations.Nullable;

/**
 * 一次性应用基类：提供模块表、动态扩展、服务访问与统一启停生命周期。
 * 构造期间只组装依赖，start 串行启动，stop 逆序尝试全部清理。
 * 清理动作在启动前登记，必须能处理部分启动。失败保留首个异常，后续异常加入 suppressed。
 */
public abstract class AppBase implements AutoCloseable {
	private enum State { CREATED, CREATING, PROVIDED, WIRING, READY, FAILED, STARTING, STARTED, STOPPING, STOPPED }

	private final ReentrantLock lifecycleLock = new ReentrantLock();
	private final ArrayDeque<Action0> cleanup = new ArrayDeque<>();
	private final ArrayList<Schema.Extension> runtimeExtensions = new ArrayList<>();
	private volatile State state = State.CREATED;
	private IModule[] orderedModules = new IModule[0];
	private volatile Map<String, IModule> modules = Map.of();
	private int stopBeforeCount;

	protected AppBase() {
	}

	public abstract @Nullable Application getZeze();

	public final Application requireZeze() {
		var app = getZeze();
		if (app == null)
			throw new IllegalStateException("AppBase Zeze is not initialized");
		return app;
	}

	/** 批量创建并保存定义顺序。返回模块实例的数组副本。 */
	protected final IModule[] createModules(Class<?>[] moduleClasses) {
		if (state != State.CREATED)
			throw new IllegalStateException("Cannot create modules in " + state);
		state = State.CREATING;
		try {
			orderedModules = constructModules(moduleClasses);
			state = State.PROVIDED;
			return orderedModules.clone();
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

	/** 装配时一次发布，仅包含由本应用管理生命周期的模块。 */
	public final Map<String, IModule> getModules() {
		return modules;
	}

	public final @Nullable IModule getModule(String fullName) {
		return modules.get(fullName);
	}

	/** 手工提供模块，与 createModules 二选一。 */
	protected final void setModules(IModule... ordered) {
		if (state != State.CREATED)
			throw new IllegalStateException("Cannot set modules in " + state);
		orderedModules = ordered.clone();
		state = State.PROVIDED;
	}

	/** 构造末尾调用一次。所有兄弟模块均可查找，但未必已完成 Initialize。 */
	protected final void wireModules() throws Exception {
		if (state != State.CREATED && state != State.PROVIDED)
			throw new IllegalStateException("Cannot wire modules in " + state);
		state = State.WIRING;
		try {
			var byName = new LinkedHashMap<String, IModule>();
			for (var module : orderedModules) {
				if (byName.putIfAbsent(module.getFullName(), module) != null)
					throw new IllegalStateException("duplicate module name: " + module.getFullName());
			}
			modules = Collections.unmodifiableMap(byName);
			for (var module : orderedModules) {
				if (module instanceof GenModule.RedirectModule redirect)
					redirect.bindRedirect(requireZeze().requireRedirect());
			}
			for (var module : orderedModules)
				module.Register();
			for (var module : orderedModules)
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
	protected final void registerCleanup(Action0 action) {
		switch (state) {
		case CREATED, CREATING, PROVIDED, WIRING, READY:
			break;
		case STARTING:
			checkStarting();
			break;
		default:
			throw new IllegalStateException("Cannot register cleanup in " + state);
		}
		cleanup.push(action);
	}

	private void checkStarting() {
		if (state != State.STARTING || !lifecycleLock.isHeldByCurrentThread())
			throw new IllegalStateException("Cannot start component in " + state);
	}

	protected final void startComponent(Action0 start, Action0 stop) throws Exception {
		checkStarting();
		cleanup.push(stop);
		start.run();
	}

	protected final void startModules() throws Exception {
		checkStarting();
		for (var module : orderedModules)
			startComponent(module::Start, module::Stop);
	}

	protected final void startLastModules() throws Exception {
		checkStarting();
		if (stopBeforeCount != 0)
			throw new IllegalStateException("StartLast already called");
		for (var module : orderedModules) {
			++stopBeforeCount; // 部分启动失败的模块也要收到 StopBefore。
			module.StartLast();
		}
	}

	protected void onStart() throws Exception {
	}

	public final void start() throws Exception {
		lifecycleLock.lock();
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
			lifecycleLock.unlock();
		}
	}

	/** 异步回调需要将运行状态检查与操作放在同一临界区。持锁时不要等待网络应答。 */
	protected final ReentrantLock getLifecycleLock() {
		return lifecycleLock;
	}

	protected final boolean isRunning() {
		return state == State.STARTED;
	}

	public final void stop() throws Exception {
		Application.checkStopAllowed();
		lifecycleLock.lock();
		try {
			if (state == State.STOPPED || state == State.STOPPING)
				return;
			if (state == State.STARTING || state == State.CREATING || state == State.WIRING)
				throw new IllegalStateException("Reentrant stop during startup");
			var errors = new Cleanup();
			drain(errors);
			errors.throwIfFailed();
		} finally {
			lifecycleLock.unlock();
		}
	}

	/** 多服可提前执行 StopBefore；未提前执行的回调由停机或启动回滚统一处理。 */
	protected final void stopBeforeModules() {
		lifecycleLock.lock();
		try {
			if (!isRunning() || stopBeforeCount == 0)
				return;
			var errors = new Cleanup();
			stopBeforeModules(errors);
			errors.throwIfFailed();
		} finally {
			lifecycleLock.unlock();
		}
	}

	private void stopBeforeModules(Cleanup errors) {
		while (stopBeforeCount > 0)
			errors.run(orderedModules[--stopBeforeCount]::StopBefore);
	}

	private void drain(Cleanup errors) {
		state = State.STOPPING;
		stopBeforeModules(errors);
		while (!cleanup.isEmpty())
			errors.run(cleanup.pop());
		var zeze = getZeze();
		if (zeze != null)
			errors.run(zeze::stopRuntime);
		state = State.STOPPED;
	}
}
