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
	private enum State {
		NEW, ASSEMBLING, MODULES_PROVIDED, READY, ASSEMBLY_FAILED,
		STARTING, MODULES_STARTING, MODULES_STARTED, MODULES_STARTED_LAST,
		RUNNING, STOPPING, STOPPED;

		boolean isStarting() {
			return switch (this) {
			case STARTING, MODULES_STARTING, MODULES_STARTED, MODULES_STARTED_LAST -> true;
			default -> false;
			};
		}
	}

	private final ReentrantLock lifecycleLock = new ReentrantLock();
	private final ArrayDeque<Action0> cleanup = new ArrayDeque<>();
	private final ArrayList<Schema.Extension> runtimeExtensions = new ArrayList<>();
	private volatile State state = State.NEW;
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
		if (state != State.NEW)
			throw new IllegalStateException("Cannot create modules in " + state);
		state = State.ASSEMBLING;
		try {
			orderedModules = constructModules(moduleClasses);
			state = State.MODULES_PROVIDED;
			return orderedModules.clone();
		} catch (Throwable failure) {
			state = State.ASSEMBLY_FAILED;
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
		if (state != State.NEW)
			throw new IllegalStateException("Cannot set modules in " + state);
		orderedModules = ordered.clone();
		state = State.MODULES_PROVIDED;
	}

	/** 构造末尾调用一次。所有兄弟模块均可查找，但未必已完成 Initialize。 */
	protected final void wireModules() throws Exception {
		if (state != State.NEW && state != State.MODULES_PROVIDED)
			throw new IllegalStateException("Cannot wire modules in " + state);
		state = State.ASSEMBLING;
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
				module.Initialize();
			state = State.READY;
		} catch (Throwable failure) {
			state = State.ASSEMBLY_FAILED;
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
		case NEW, ASSEMBLING, MODULES_PROVIDED, READY:
			break;
		default:
			checkStarting();
		}
		cleanup.push(action);
	}

	private void checkStarting() {
		if (!state.isStarting() || !lifecycleLock.isHeldByCurrentThread())
			throw new IllegalStateException("Cannot start component in " + state);
	}

	protected final void startComponent(Action0 start, Action0 stop) throws Exception {
		checkStarting();
		cleanup.push(stop);
		start.run();
	}

	protected final void startModules() throws Exception {
		checkStarting();
		if (state != State.STARTING)
			throw new IllegalStateException("Cannot start modules in " + state);
		state = State.MODULES_STARTING;
		for (var module : orderedModules)
			startComponent(module::Start, module::Stop);
		state = State.MODULES_STARTED;
	}

	protected final void startLastModules() throws Exception {
		checkStarting();
		if (state != State.MODULES_STARTED)
			throw new IllegalStateException("Cannot start last modules in " + state);
		state = State.MODULES_STARTING;
		for (var module : orderedModules) {
			++stopBeforeCount; // 部分启动失败的模块也要收到 StopBefore。
			module.StartLast();
		}
		state = State.MODULES_STARTED_LAST;
	}

	protected void onStart() throws Exception {
	}

	public final void start() throws Exception {
		lifecycleLock.lock();
		try {
			if (state == State.RUNNING)
				return;
			if (state != State.NEW && state != State.READY)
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
				if (orderedModules.length != 0 && state != State.MODULES_STARTED && state != State.MODULES_STARTED_LAST)
					throw new IllegalStateException("Incomplete module startup: " + state);
				if (zeze != null)
					zeze.resumeRuntimeJobs();
				state = State.RUNNING;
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
		return state == State.RUNNING;
	}

	public final void stop() throws Exception {
		Application.checkStopAllowed();
		lifecycleLock.lock();
		try {
			if (state == State.STOPPED || state == State.STOPPING)
				return;
			if (state.isStarting() || state == State.ASSEMBLING)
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
