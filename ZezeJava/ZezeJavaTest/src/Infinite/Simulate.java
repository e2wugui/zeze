package Infinite;

import org.jspecify.annotations.Nullable;
import java.util.Objects;
import java.util.ArrayList;
import java.util.concurrent.Future;
import Zeze.Transaction.DatabaseMemory;
import Zeze.Util.PerfCounter;
import Zeze.Util.Task;
import Zeze.Util.ZezeCounter;
import demo.Module1.BValue;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NewClassNamingConvention")
public final class Simulate {
	static {
		System.getProperties().putIfAbsent("log4j2.contextSelector",
				"org.apache.logging.log4j.core.async.AsyncLoggerContextSelector");
	}

	static final Logger logger = LogManager.getLogger(Simulate.class);

	public final static int AppCount = 5;
	public final static int BatchTaskCount = 20000;
	public final static int CacheCapacity = 1000;
	public final static int AccessKeyBound = (int)(CacheCapacity * 1.2f);
	private static @Nullable Simulate instance;

	public static Simulate getInstance() {
		return Objects.requireNonNull(instance);
	}

	private final ArrayList<App> Apps = new ArrayList<>();
	private long BatchNumber;
	private final long seed = Long.getLong("zeze.simulate.seed", 20261219L);
	private final java.util.Random applications = new java.util.Random(seed);
	public boolean Infinite; // 当使用本目录的Main独立启动时，可以设置为true。

	public Simulate() {
		instance = this;
	}

	public App randApp() {
		return randApp(Apps.size());
	}

	public App randApp(int max) {
		return Apps.get(applications.nextInt(Math.min(max, Apps.size())));
	}

	public void Before() throws Exception {
		After();
		try {
			startApps();
		} catch (Throwable failure) {
			new Zeze.Util.Cleanup(failure).run(this::After);
			throw failure;
		}
	}

	private void startApps() throws Exception {
		for (int serverId = 10; serverId < AppCount + 10; serverId++)
			Apps.add(new App(serverId));

		for (var app : Apps)
			app.Start();

		var allTFlush = new ArrayList<Zeze.Transaction.TableX<Long, BValue>>();
		var allTable1 = new ArrayList<Zeze.Transaction.TableX<Long, BValue>>();
		for (var app : Apps) {
			allTFlush.add(app.app.demo_Module1.getTflush());
			allTable1.add(app.app.demo_Module1.getTable1());
		}
		for (var app : Apps) {
			app.app.demo_Module1.getTflush().getSimulateTables = () -> allTFlush;
			app.app.demo_Module1.getTable1().getSimulateTables = () -> allTable1;
		}
	}

	@AfterEach
	public void After() throws Exception {
		if (Apps.isEmpty())
			return;
		logger.fatal("After");
		for (var app : Apps) {
			app.app.demo_Module1.getTflush().getSimulateTables = null;
			app.app.demo_Module1.getTable1().getSimulateTables = null;
		}
		var errors = new Zeze.Util.Cleanup();
		for (var app : Apps.reversed())
			errors.run(app::Stop);
		Apps.clear();
		errors.throwIfFailed();
	}

	final ArrayList<Future<?>> RunningTasks = new ArrayList<>(Simulate.BatchTaskCount);

	public void WaitAllRunningTasksAndClear() {
		Task.waitAll(RunningTasks);
		RunningTasks.clear();
	}

	@Test
	public void matchesExpectedStateAfterRandomTransactions() throws Exception {
		Before();
		try {
			testMain();
		} finally {
			Tasks.clearAllCounters();
		}
	}

	void testMain() throws Exception {
		var perf = (PerfCounter)ZezeCounter.instance;
		var perfScheduled = perf.cancelScheduledLog();
		var taskDefTimeout = Task.defaultTimeout;
		var operations = new java.util.Random(seed + BatchNumber);
		var recent = new java.util.ArrayDeque<String>();
		logger.fatal("Prepare seed={}", seed);
		try {
			Task.defaultTimeout = 86400_000;
			Tasks.prepare();
			++BatchNumber;
			logger.fatal("Run {}", BatchNumber);
			perf.resetCounter();
			logger.info("timeNow={}", CollectionWorkload.timeNow);
			for (int i = 0; i < BatchTaskCount; i++) {
				var operation = Tasks.randCreateTask(operations);
				var app = operation.Run();
				if (recent.size() == 100)
					recent.removeFirst();
				recent.addLast(i + ":" + operation.getClass().getSimpleName() + "@" + app.getServerId());
				if (((i + 1) % 3) == 0)
					RunningTasks.add(app.collectionWorkload.submitTasks(i));

				//*
				if (((i + 1) % 100) == 0) {
					WaitAllRunningTasksAndClear();
				}
				// */
			}
			logger.fatal("Wait {}", BatchNumber);
			WaitAllRunningTasksAndClear();
			for (var app : Apps) {
				logger.fatal("Finish {}-{}", BatchNumber, app.getServerId());
			}
			logger.fatal("Verify {}", BatchNumber);
			for (var app : Apps)
				app.app.getZeze().checkpointRun();
			Tasks.verify();
			logger.fatal("Done!!!!!!");
		} catch (Exception | AssertionError ex) {
			logger.error("seed={} batch={} recent={}", seed, BatchNumber, recent, ex);
			throw ex;
		} finally {
			Task.defaultTimeout = taskDefTimeout;
			if (perfScheduled)
				perf.tryStartScheduledLog();
		}
	}

	public static void main(String[] args) throws Exception {
		var simulate = new Simulate();
		simulate.Infinite = !"false".equalsIgnoreCase(System.getProperty("Infinite"));
		do {
			simulate.Before();
			try {
				simulate.testMain();
			} catch (Throwable e) { // print stacktrace. rethrow
				logger.fatal("main exception:", e);
				throw e;
			} finally {
				simulate.After();
				Tasks.clearAllCounters();
				DatabaseMemory.clear();
			}
		} while (simulate.Infinite);
	}
}
