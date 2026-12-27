package Zeze.Util;

import java.util.Objects;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;

import Zeze.Net.Protocol;
import Zeze.Net.ProtocolErrorHandle;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import org.jspecify.annotations.Nullable;

/**
 * 通过工厂方法创建任务，按需设置参数，最后选择执行方式。
 * 每个 TaskSpec 实例只能使用一次，不支持多线程共享。重复使用会抛出 {@link IllegalStateException}。
 *
 * <p>常用执行方式：
 * <ul>
 * <li>需要在当前线程同步取得结果时，使用 {@link #call()}。</li>
 * <li>普通业务异步任务优先使用 {@link #run()} 或不带 Now 的定时方法。
 *     事务内提交成功后才调度或注册，事务外立即调度或注册。</li>
 * <li>需要按 key 串行执行时，使用 executeOneByOne 系列，调用时立即入队。</li>
 * </ul>
 *
 * <p>
 * Now 系列立即调度或注册，不等待事务提交。
 *
 * <p>适用场景：
 * <ul>
 * <li>事务外提交任务，需要取得执行结果或取消句柄。</li>
 * <li>事务内需要提交成功后调度并保存任务句柄，
 *     在 Transaction.whileCommit 回调中调用。</li>
 * <li>特殊情况下，任务必须独立于外层事务立即调度，
 *     例如独立事务分配号段、非事务资源的超时清理。</li>
 * </ul>
 *
 * <p>一般业务代码避免在运行中的事务内直接调用 Now 系列。
 * 外层事务 rollback 不会撤销调度，redo 可能导致重复执行或注册。
 *
 * <p>提交成功后注册任务并保存句柄的示例：
 * <pre>{@code
 * Transaction.whileCommit(() -> {
 *     timer = TaskSpec.ofAction(this::refresh).scheduleNow(1000);
 * });
 * }</pre>
 *
 * <p>Now 只决定调度或注册时机，任务自身仍遵循其事务语义。
 * Period 表示按固定延迟重复调度。终结方法遇到不支持的参数组合时抛出 {@link IllegalArgumentException}。
 */
public final class TaskSpec<R extends @Nullable Object> {
	private final TaskBody<R> body; // 任务载荷；终结方法不做类型分派，统一委托 Task 的 core

	private boolean consumed;
	private @Nullable String name;
	private @Nullable DispatchMode dispatchMode; // null 等同 Normal
	private long timeoutMs = -1; // 哨兵值：<0 表示未设置，终结方法内取 Task.defaultTimeout
	private @Nullable Action0 onCancel; // 队列 shutdown(true) 丢弃本任务时的补偿回调；TaskOneByOneByKey2 不支持
	private boolean dispatchModeSet;
	private boolean timeoutSet;
	private boolean onCancelSet;

	private TaskSpec(TaskBody<R> body) {
		this.body = body;
	}

	/**
	 * 普通无返回值任务（异常吞掉只记日志），结果归一为 Long(0)。
	 *
	 * @param action 不能为空
	 */
	public static TaskSpec<Long> ofAction(Action0 action) {
		return new TaskSpec<>(new TaskBody.OfAction(Objects.requireNonNull(action)));
	}

	/**
	 * 返回 long 结果的任务（如返回错误码的处理器），异常翻错误码并走结果日志。
	 *
	 * @param func 不能为空
	 */
	public static TaskSpec<Long> ofFunc(FuncLong func) {
		return new TaskSpec<>(new TaskBody.OfFunc(Objects.requireNonNull(func)));
	}

	/**
	 * 协议版 ofFunc：额外携带关联协议 p（用于日志、统计与错误回发），可为空。
	 *
	 * @param func 不能为空
	 * @param p 关联协议，可为空
	 */
	public static TaskSpec<Long> ofFunc(FuncLong func, @Nullable Protocol<?> p) {
		return new TaskSpec<>(new TaskBody.OfProtocolFunc(Objects.requireNonNull(func), p, null));
	}

	/**
	 * 协议版 ofFunc：结果非 0 且协议是请求时执行 onError 回发错误码。
	 *
	 * @param func 不能为空
	 * @param p 关联协议，可为空
	 * @param onError 错误回发回调，可为空
	 */
	public static TaskSpec<Long> ofFunc(FuncLong func, @Nullable Protocol<?> p,
												 @Nullable ProtocolErrorHandle onError) {
		return new TaskSpec<>(new TaskBody.OfProtocolFunc(Objects.requireNonNull(func), p, onError));
	}

	/**
	 * 带返回值的任务，返回值与异常都经 Future 传播（区别于 ofAction 的异常吞掉只打日志）。
	 *
	 * @param func 不能为空
	 */
	public static <R extends @Nullable Object> TaskSpec<R> ofFunc0(Func0<R> func) {
		return new TaskSpec<>(new TaskBody.OfFunc0<>(Objects.requireNonNull(func)));
	}

	/**
	 * 存储过程任务。日志名固定使用 procedure.getActionName()（{@link #name} 对它无效）。
	 *
	 * @param procedure 不能为空
	 */
	public static TaskSpec<Long> ofProcedure(Procedure procedure) {
		return new TaskSpec<>(new TaskBody.OfProcedure(Objects.requireNonNull(procedure)));
	}

	/**
	 * 协议版 ofProcedure：额外携带触发协议 from（用于日志、统计与错误回发），可为空。
	 *
	 * @param procedure 不能为空
	 * @param from 触发本过程的原协议，可为空
	 */
	public static TaskSpec<Long> ofProcedure(Procedure procedure, @Nullable Protocol<?> from) {
		return new TaskSpec<>(new TaskBody.OfProtocolProcedure(Objects.requireNonNull(procedure), from, null));
	}

	/**
	 * 协议版 ofProcedure：结果非 0 且协议是请求时执行 onError 回发错误码。
	 *
	 * @param procedure 不能为空
	 * @param from 触发本过程的原协议，可为空
	 * @param onError 错误回发回调，可为空
	 */
	public static TaskSpec<Long> ofProcedure(Procedure procedure, @Nullable Protocol<?> from,
													  @Nullable ProtocolErrorHandle onError) {
		return new TaskSpec<>(new TaskBody.OfProtocolProcedure(Objects.requireNonNull(procedure), from, onError));
	}

	/**
	 * 过程内解码协议版 ofProcedure：协议由过程内部 decode 并经 outProtocol 带出
	 * （支持 redo 时重新解码，from 语义由带出后的协议承担），结果非 0 且是请求时执行 onError 回发错误码。
	 * 与 ofProcedure(proc, from[, onError]) 分开命名，避免字面量 null 的重载歧义。
	 *
	 * @param procedure 不能为空
	 * @param outProtocol 过程内部解码出的协议经它带出，不能为空
	 * @param onError 错误回发回调，可为空
	 */
	public static TaskSpec<Long> ofProcedureOut(Procedure procedure,
														 OutObject<Protocol<?>> outProtocol,
														 @Nullable ProtocolErrorHandle onError) {
		return new TaskSpec<>(new TaskBody.OfProcedureOut(Objects.requireNonNull(procedure),
				Objects.requireNonNull(outProtocol), onError));
	}

	/**
	 * @param name 任务名，用于日志与统计，默认使用载荷的类名；Procedure 载荷固定使用 getActionName()，此设置无效
	 */
	public TaskSpec<R> name(@Nullable String name) {
		checkNotConsumed();
		this.name = name;
		return this;
	}

	/**
	 * @param dispatchMode 异步分发目标（Normal=默认池 / Critical=关键池 / Direct=调用线程），null 等同 Normal；
	 *                     call() 与 schedule 族不消费它（显式设置会抛 IllegalArgumentException）
	 */
	public TaskSpec<R> dispatchMode(@Nullable DispatchMode dispatchMode) {
		checkNotConsumed();
		this.dispatchMode = dispatchMode;
		this.dispatchModeSet = true;
		return this;
	}

	/**
	 * @param timeoutMs 任务超时(毫秒)，不设置或小于0时，终结方法执行时取 Task.defaultTimeout；
	 *                call() 与 executeOneByOne 族不消费它（显式设置会抛 IllegalArgumentException）
	 */
	public TaskSpec<R> timeout(long timeoutMs) {
		checkNotConsumed();
		this.timeoutMs = timeoutMs;
		this.timeoutSet = true;
		return this;
	}

	/**
	 * @param onCancel 队列 shutdown(true) 丢弃本任务时的补偿回调，可为空；
	 *                 仅 executeOneByOne 的 base 家族（含全局队列）消费它
	 */
	public TaskSpec<R> onCancel(@Nullable Action0 onCancel) {
		checkNotConsumed();
		this.onCancel = onCancel;
		this.onCancelSet = true;
		return this;
	}

	private void checkNotConsumed() {
		if (consumed)
			throw new IllegalStateException("TaskSpec instance is single-use and has been consumed");
	}

	private void consume() {
		checkNotConsumed();
		consumed = true;
	}

	private long timeoutMsOrDefault() {
		return timeoutMs < 0 ? Task.defaultTimeout : timeoutMs;
	}

	private DispatchMode dispatchModeOrDefault() {
		return dispatchMode != null ? dispatchMode : DispatchMode.Normal;
	}

	/**
	 * 在当前线程同步执行，不进线程池，不设置超时。
	 *
	 * <p>适用于调用方需要立即取得结果才能继续执行的场景。
	 * ofAction 返回 0，ofFunc 和 ofProcedure 返回结果码，ofFunc0 返回计算结果或直接抛出异常。
	 *
	 * <p>显式设置 dispatchMode、timeout 或 onCancel 时抛出 IllegalArgumentException。
	 */
	public R call() {
		// 先校验后消费，参数非法时不使实例失效
		if (dispatchModeSet || timeoutSet || onCancelSet)
			throw new IllegalArgumentException("call() does not consume dispatchMode/timeout/onCancel");
		consume();
		return Task.callCore(body, name);
	}

	/**
	 * 事务内提交成功后调度，事务外立即调度。
	 *
	 * <p>适用于依赖业务事务提交的异步任务，例如数据更新成功后发送通知。
	 * 外层事务 rollback 时不执行，redo 时由新一轮重新注册。
	 *
	 * <p>Normal 和 Critical 将任务提交到线程池，可在任务中开启新事务。
	 * Direct 在当前线程执行。若延迟到提交回调中执行，此时事务已结束，不能访问表或开启新事务。
	 *
	 * <p>在运行中的事务内，ofProcedure 和 ofProcedureOut 不能配合 Direct 使用。
	 * 违反此限制或显式设置 onCancel 时，在消费实例前抛出 IllegalArgumentException。
	 */
	public void run() {
		checkRunOptions();
		var t = Transaction.getCurrent();
		if (body.isProcedurePayload() && dispatchMode == DispatchMode.Direct && t != null && t.isRunning())
			throw new IllegalArgumentException(
				"run() in a running transaction does not accept ofProcedure + dispatchMode(Direct)" +
				": procedure cannot run in commit callback; use runNow()/call() or another dispatchMode");
		consume();
		Task.runTxnAware(this::runNowInternal);
	}

	/**
	 * 立即调度，不等待事务提交。默认异步入池，Direct 在当前线程执行。
	 *
	 * <p>适用于网络事件派发等不依赖事务提交的任务。
	 * 普通业务异步任务优先使用 {@link #run()}。
	 *
	 * <p>外层事务 rollback 不会撤销调度，redo 可能导致重复执行。
	 * 显式设置 onCancel 时抛出 IllegalArgumentException。
	 */
	public void runNow() {
		checkRunOptions();
		consume();
		runNowInternal();
	}

	private void runNowInternal() {
		Task.executeCore(body, name, dispatchMode, timeoutMsOrDefault());
	}

	/**
	 * 立即调度并返回 Future，调度方式同 {@link #runNow()}。
	 *
	 * <p>适用于需要通过 Future 取得结果或取消任务的场景。
	 * 例如，调用方需要等待独立事务分配号段才能继续执行。
	 *
	 * <p>外层事务 rollback 不会撤销调度，redo 可能导致重复执行。
	 * 显式设置 onCancel 时抛出 IllegalArgumentException。
	 *
	 * <p>ofAction 的 Future 结果为 0，ofFunc 和 ofProcedure 为结果码。
	 * ofFunc0 的返回值与异常通过 Future 传递。
	 */
	public Future<R> submitNow() {
		checkRunOptions();
		consume();
		return Task.submitCore(body, name, dispatchMode, timeoutMsOrDefault());
	}

	private void checkRunOptions() {
		if (onCancelSet)
			throw new IllegalArgumentException("run family does not consume onCancel");
	}

	/**
	 * 注册单次任务，从注册时起延迟 delayMs 毫秒触发。
	 *
	 * <p>适用于业务提交后延迟执行一次的任务。
	 * 事务内提交成功后才注册，rollback 时不注册。
	 *
	 * <p>此方法不返回句柄。需要在提交后注册并保存取消句柄时，
	 * 在 {@link Transaction#whileCommit(Runnable)} 回调中调用 {@link #scheduleNow}。
	 *
	 * <p>显式设置 dispatchMode 或 onCancel 时抛出 IllegalArgumentException。
	 */
	public void schedule(long delayMs) {
		consumeSchedule();
		var timeoutMs = timeoutMsOrDefault();
		Task.runTxnAware(() -> Task.scheduleCore(delayMs, body, name, timeoutMs));
	}

	/**
	 * 注册周期任务，延迟 delayMs 毫秒首次触发，此后每次执行结束后等待 periodMs 毫秒再触发。
	 *
	 * <p>适用于业务提交后开始的周期任务，例如定期检查处理进度。
	 * 事务内提交成功后才注册，rollback 时不注册。
	 *
	 * <p>此方法不返回句柄。需要在提交后注册并保存取消句柄时，
	 * 在 {@link Transaction#whileCommit(Runnable)} 回调中调用 {@link #schedulePeriodNow}。
	 *
	 * <p>{@code periodMs <= 0} 或显式设置 dispatchMode 或 onCancel 时抛出 IllegalArgumentException。
	 */
	public void schedulePeriod(long delayMs, long periodMs) {
		consumeSchedulePeriod(periodMs);
		var timeoutMs = timeoutMsOrDefault();
		Task.runTxnAware(() -> Task.schedulePeriodCore(delayMs, periodMs, body, name, timeoutMs));
	}

	/**
	 * 立即注册单次任务，从注册时起延迟 delayMs 毫秒触发。
	 *
	 * <p>适用于为已创建的非事务资源注册超时清理。
	 * 需要等事务提交后再注册且无需句柄时，使用 {@link #schedule}。
	 *
	 * <p>外层事务 rollback 不会取消注册，redo 可能导致重复注册。
	 * ofFunc 和 ofProcedure 的结果码通过返回的 Future 传递。
	 *
	 * <p>显式设置 dispatchMode 或 onCancel 时抛出 IllegalArgumentException。
	 *
	 * @return 用于取得结果或取消任务的句柄
	 */
	public ScheduledFuture<R> scheduleNow(long delayMs) {
		consumeSchedule();
		return Task.scheduleCore(delayMs, body, name, timeoutMsOrDefault());
	}

	/**
	 * 立即注册周期任务，延迟 delayMs 毫秒首次触发，此后每次执行结束后等待 periodMs 毫秒再触发。
	 *
	 * <p>适用于组件启动时注册心跳或监控任务，停止时通过句柄取消。
	 * 需要等事务提交后再注册且无需句柄时，使用 {@link #schedulePeriod}。
	 *
	 * <p>外层事务 rollback 不会取消注册，redo 可能导致重复注册。
	 * 每个周期任务都需要单独取消。任务的返回值会被丢弃，日志和统计照常记录。
	 *
	 * <p>{@code periodMs <= 0} 或显式设置 dispatchMode 或 onCancel 时抛出 IllegalArgumentException。
	 *
	 * @return 用于取消周期任务的句柄
	 */
	public TimerFuture<R> schedulePeriodNow(long delayMs, long periodMs) {
		consumeSchedulePeriod(periodMs);
		return Task.schedulePeriodCore(delayMs, periodMs, body, name, timeoutMsOrDefault());
	}

	/**
	 * 注册单次任务，在注册后的下一个 hour:minute 触发。
	 *
	 * <p>适用于业务提交后在指定时刻执行一次的任务。
	 * 事务内提交成功后才注册，rollback 时不注册。
	 *
	 * <p>此方法不返回句柄。需要在提交后注册并保存取消句柄时，
	 * 在 {@link Transaction#whileCommit(Runnable)} 回调中调用 {@link #scheduleAtNow}。
	 *
	 * <p>显式设置 dispatchMode 或 onCancel 时抛出 IllegalArgumentException。
	 */
	public void scheduleAt(int hour, int minute) {
		consumeSchedule();
		var timeoutMs = timeoutMsOrDefault();
		Task.runTxnAware(() -> Task.scheduleCore(Task.delayUntilNextDaily(hour, minute), body, name, timeoutMs));
	}

	/**
	 * 注册周期任务，在注册后的下一个 hour:minute 首次触发，此后每次执行结束后等待 periodMs 毫秒再触发。
	 *
	 * <p>适用于业务提交后从指定时刻开始的周期任务。
	 * 事务内提交成功后才注册，rollback 时不注册。
	 *
	 * <p>此方法不返回句柄。需要在提交后注册并保存取消句柄时，
	 * 在 {@link Transaction#whileCommit(Runnable)} 回调中调用 {@link #scheduleAtPeriodNow}。
	 *
	 * <p>{@code periodMs <= 0} 或显式设置 dispatchMode 或 onCancel 时抛出 IllegalArgumentException。
	 */
	public void scheduleAtPeriod(int hour, int minute, long periodMs) {
		consumeSchedulePeriod(periodMs);
		var timeoutMs = timeoutMsOrDefault();
		Task.runTxnAware(() -> Task.schedulePeriodCore(Task.delayUntilNextDaily(hour, minute), periodMs, body, name, timeoutMs));
	}

	/**
	 * 立即注册单次任务，在注册后的下一个 hour:minute 触发。
	 *
	 * <p>适用于在指定时刻执行一次且可能需要取消的任务。
	 * 需要等事务提交后再注册且无需句柄时，使用 {@link #scheduleAt}。
	 *
	 * <p>外层事务 rollback 不会取消注册，redo 可能导致重复注册。
	 * ofFunc 和 ofProcedure 的结果码通过返回的 Future 传递。
	 *
	 * <p>显式设置 dispatchMode 或 onCancel 时抛出 IllegalArgumentException。
	 *
	 * @return 用于取得结果或取消任务的句柄
	 */
	public ScheduledFuture<R> scheduleAtNow(int hour, int minute) {
		consumeSchedule();
		return Task.scheduleCore(Task.delayUntilNextDaily(hour, minute), body, name, timeoutMsOrDefault());
	}

	/**
	 * 立即注册周期任务，在注册后的下一个 hour:minute 首次触发，此后每次执行结束后等待 periodMs 毫秒再触发。
	 *
	 * <p>适用于组件启动时安排定期清理，停止时通过句柄取消。
	 * 需要等事务提交后再注册且无需句柄时，使用 {@link #scheduleAtPeriod}。
	 *
	 * <p>外层事务 rollback 不会取消注册，redo 可能导致重复注册。
	 * 每个周期任务都需要单独取消。任务的返回值会被丢弃，日志和统计照常记录。
	 *
	 * <p>{@code periodMs <= 0} 或显式设置 dispatchMode 或 onCancel 时抛出 IllegalArgumentException。
	 *
	 * @return 用于取消周期任务的句柄
	 */
	public TimerFuture<R> scheduleAtPeriodNow(int hour, int minute, long periodMs) {
		consumeSchedulePeriod(periodMs);
		return Task.schedulePeriodCore(Task.delayUntilNextDaily(hour, minute), periodMs, body, name, timeoutMsOrDefault());
	}

	private void consumeSchedule() {
		if (dispatchModeSet || onCancelSet)
			throw new IllegalArgumentException("schedule family does not consume dispatchMode/onCancel");
		consume();
	}

	private void consumeSchedulePeriod(long periodMs) {
		if (periodMs <= 0)
			throw new IllegalArgumentException("period must be > 0");
		consumeSchedule();
	}

	/**
	 * 提交到全局系统 one-by-one 队列（{@link DispatchMode#Critical} 走独立 {@code criticalSystemOneByOne}，
	 * 其余走 {@code systemOneByOne}；one-by-one 队列始终入池派发，不内联 {@link DispatchMode#Direct}）。
	 * 轮询的方式从固定数量的并发 key 中选择一个，避免一下子产生太多线程，又具有一定并发度。
	 */
	public void executeSystemOneByOne() {
		if (dispatchMode == DispatchMode.Critical)
			executeOneByOne(Task.nextCriticalSystemOneByOneKey(), Task.getCriticalSystemOneByOne());
		else
			executeOneByOne(Task.nextSystemOneByOneKey(), Task.getSystemOneByOne());
	}

	/**
	 * 提交到全局 {@link Task#getOneByOne()}，相同 key 的任务串行执行。
	 * 显式设置过 timeout 时抛 IllegalArgumentException（队列引擎无此概念）。
	 */
	public void executeOneByOne(Object key) {
		executeOneByOne(key, Task.getOneByOne());
	}

	/**
	 * 提交到全局 {@link Task#getOneByOne()}，int key 不装箱。
	 */
	public void executeOneByOne(int key) {
		executeOneByOne(key, Task.getOneByOne());
	}

	/**
	 * 提交到全局 {@link Task#getOneByOne()}，long key 不装箱。
	 */
	public void executeOneByOne(long key) {
		executeOneByOne(key, Task.getOneByOne());
	}

	/**
	 * 提交到指定 {@link TaskOneByOneBase}（TaskOneByOneByKey / TaskOneByOneByKeyLru 等），相同 key 串行。
	 * 重载绑定与旧 Execute 一致：字面量 int/long 绑原生版本，显式包装类型走 Object 版（hashCode）。
	 * 显式设置过 timeout 时抛 IllegalArgumentException。ofFunc0 载荷的结果丢弃（队列语义无返回值消费者）。
	 */
	public void executeOneByOne(Object key, TaskOneByOneBase queue) {
		consumeBase();
		queue.execute(key, newQueueTask());
	}

	/**
	 * 提交到指定 {@link TaskOneByOneBase}，int key 不装箱。
	 */
	public void executeOneByOne(int key, TaskOneByOneBase queue) {
		consumeBase();
		queue.execute(key, newQueueTask());
	}

	/**
	 * 提交到指定 {@link TaskOneByOneBase}，long key 不装箱。
	 */
	public void executeOneByOne(long key, TaskOneByOneBase queue) {
		consumeBase();
		queue.execute(key, newQueueTask());
	}

	/**
	 * 提交到指定 {@link TaskOneByOneByKey2}（Object key 取 hashCode 后委托 int 核心，与旧重载一致）。
	 * 显式设置过 timeout 时抛 IllegalArgumentException；onCancel 不支持 Key2。
	 */
	public void executeOneByOne(Object key, TaskOneByOneByKey2 queue) {
		consumeKey2();
		executeKey2(key.hashCode(), queue);
	}

	/**
	 * 提交到指定 {@link TaskOneByOneByKey2}，int key 不装箱（直传 int 核心）。
	 */
	public void executeOneByOne(int key, TaskOneByOneByKey2 queue) {
		consumeKey2();
		executeKey2(key, queue);
	}

	/**
	 * 提交到指定 {@link TaskOneByOneByKey2}，long key 取 Long.hashCode 后委托 int 核心（与旧重载一致）。
	 */
	public void executeOneByOne(long key, TaskOneByOneByKey2 queue) {
		consumeKey2();
		executeKey2(Long.hashCode(key), queue);
	}

	private void consumeBase() {
		if (timeoutSet)
			throw new IllegalArgumentException("executeOneByOne does not consume timeout");
		consume();
	}

	private void consumeKey2() {
		if (onCancel != null)
			throw new IllegalArgumentException("onCancel is not supported by TaskOneByOneByKey2");
		consumeBase();
	}

	private TaskOneByOneQueue.Task newQueueTask() {
		return new TaskOneByOneQueue.TaskBodyTask(body, name, onCancel, dispatchModeOrDefault());
	}

	private void executeKey2(int hashKey, TaskOneByOneByKey2 queue) {
		queue.executeCore(hashKey, body, name, dispatchModeOrDefault());
	}
}
