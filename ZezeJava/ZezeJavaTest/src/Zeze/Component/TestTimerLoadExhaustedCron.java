package Zeze.Component;

import static java.util.Objects.requireNonNull;

import harness.FastServerIds;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.AppBase;
import Zeze.Application;
import Zeze.Builtin.Timer.BCronTimer;
import Zeze.Builtin.Timer.BIndex;
import Zeze.Builtin.Timer.BNode;
import Zeze.Builtin.Timer.BNodeRoot;
import Zeze.Builtin.Timer.BSimpleTimer;
import Zeze.Component.AbstractTimer;
import Zeze.Component.Timer;
import Zeze.Component.TimerHandle;
import Zeze.Component.TimerContext;
import Zeze.Component.TimerSpec;
import Zeze.Config;
import Zeze.Transaction.TableX;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import harness.Fast;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * FND14 comp-01回归：loadTimer坏行catch列表漏IllegalArgumentException——missfirePolicy=Nothing
 * 的耗尽cron行（表达式相对now已无可行后续时间）在装载路径L1604经CronTimerSpec.cronNextTime抛IAE
 * （FND4-46把null NPE改成IAE时未同步catch列表），冲出per-timer catch使整个装载事务失败：
 * 死行每次重启报错+1s延迟且永不被摘除，同节点其余定时器全部被跳过装载。
 * 修复：L1604窄化包裹，IAE翻译为ParseException复用既定摘行通道（不扩大外层catch列表，
 * 避免误摘try块内其他来源IAE的健康行）。
 * 构造：先以未来年份表达式正常建行（build时不拒绝），表手术改成已耗尽表达式+backdate
 * nextExpectedTime（模拟进程跨过年份边界后重启），重启Timer触发装载路径。
 * 断言：耗尽行被摘除（修复前红：行残留且装载事务失败）。
 */
@Fast
public class TestTimerLoadExhaustedCron {

	// 独立serverId+url：@Fast类并行时避免本地库互撞（对齐TestTimerLoadMissfireAsync）。
	private static final int ServerId = FastServerIds.TEST_TIMER_LOAD_EXHAUSTED_CRON;
	private static final AtomicInteger DB_RUN_SEQ = new AtomicInteger();

	private Application app;
	private Timer timer;

	@BeforeEach
	public void setUp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(ServerId);
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("timer_load_exhausted_cron_" + ServerId + "_" + DB_RUN_SEQ.getAndIncrement());
		conf.getDatabaseConfMap().putIfAbsent("", dbConf);
		conf.setTakeoverMode("off");
		app = new Application("TestTimerLoadExhaustedCron", conf);
		timer = new TakeoverTestEnv.AccessibleTimer(new AppBase() {
			@Override
			public Application getZeze() {
				return app;
			}
		});
		app.start();
		timer.loadCustomClassAnd(); // 初始化nodeId/timerId/timerSerial AutoKey（demo.App同型调用）
	}

	@AfterEach
	public void tearDown() throws Exception {
		timer.stop();
		app.stop();
	}

	/** 占位回调句柄（类由Timer按名字反射实例化，须有默认构造；本用例不期待触发）。 */
	public static class NoopHandle implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
		}
	}

	@Test
	void loadReleasesNamesBeyondEndTimeAndKeepsExactDeadline() throws Exception {
		timer.start();
		assertEquals(Procedure.Success, app.newProcedure(() -> {
			timer.scheduleNamed("simple", TimerSpec.ofDelay(600_000).period(600_000)
					.missfirePolicy(AbstractTimer.eMissfirePolicyNothing), NoopHandle.class);
			for (var id : List.of("expired", "equal"))
				timer.scheduleNamed(id, TimerTestEnv.pendingCron()
						.missfirePolicy(AbstractTimer.eMissfirePolicyNothing), NoopHandle.class);
			return Procedure.Success;
		}, "register").call());
		timer.stop();
		assertEquals(Procedure.Success, app.newProcedure(() -> {
			var node = requireNonNull(tNodes().get(requireNonNull(tIndexs().get("simple")).getNodeId()));
			var timers = node.getTimers();
			var simple = (BSimpleTimer)requireNonNull(timers.get("simple")).getTimerObj().getBean();
			long now = System.currentTimeMillis();
			simple.setNextExpectedTime(now - 1);
			simple.setEndTime(now + 60_000);
			for (var id : List.of("expired", "equal")) {
				var cron = (BCronTimer)requireNonNull(timers.get(id)).getTimerObj().getBean();
				cron.setEndTime(cron.getNextExpectedTime() - (id.equals("expired") ? 1 : 0));
				cron.setNextExpectedTime(now - 1);
			}
			return Procedure.Success;
		}, "simulateDowntime").call());
		timer.start();
		assertEquals(java.util.Set.of("equal"), timer.timerFutures.keySet());
		assertEquals(Procedure.Success, app.newProcedure(() -> {
			var node = requireNonNull(tNodes().get(requireNonNull(tIndexs().get("equal")).getNodeId()));
			assertEquals(java.util.Set.of("equal"), node.getTimers().keySet());
			for (var id : List.of("expired", "simple")) {
				assertNull(tIndexs().get(id));
				assertTrue(timer.scheduleNamed(id, TimerSpec.ofDelay(600_000), NoopHandle.class));
			}
			return Procedure.Success;
		}, "reuseNames").call());
	}

	@Test
	void olderMajorVersionSkipsNewerTimersAcrossSignBit() throws Exception {
		var higher = Zeze.Util.Str.parseVersion("32768");
		app.getConfig().setAppVersion(higher);
		timer.start();
		assertEquals(Procedure.Success, app.newProcedure(() -> {
			timer.scheduleNamed("later", TimerSpec.ofDelay(600_000), NoopHandle.class);
			timer.scheduleNamed("calendar", TimerTestEnv.pendingCron(), NoopHandle.class);
			assertEquals(higher, timer._tNodeRoot.get(ServerId).getVersion());
			return Procedure.Success;
		}, "register").call());
		timer.stop();
		app.getConfig().setAppVersion(Zeze.Util.Str.parseVersion("32767"));
		timer.start();
		assertEquals(0, timer.timerFutures.size());
		timer.stop();
		app.getConfig().setAppVersion(higher);
		timer.start();
		assertEquals(2, timer.timerFutures.size());
	}

	@Test
	@Timeout(60)
	public void testExhaustedCronRowRemovedOnLoad() throws Exception {
		timer.start();
		// 以未来年份表达式正常建行（build时有效；模拟"跨过年份边界前"的持久化状态）
		var timerIdHolder = new String[1];
		var rc = app.newProcedure(() -> {
			timerIdHolder[0] = timer.schedule(
					TimerSpec.ofCron("0 0 0 1 1 ? 2040")
							.missfirePolicy(AbstractTimer.eMissfirePolicyNothing),
					NoopHandle.class, null);
			return Procedure.Success;
		}, "TestTimerLoadExhaustedCron.schedule").call();
		assertEquals(Procedure.Success, rc);
		var timerId = timerIdHolder[0];

		// 表手术：表达式改成已耗尽的过去年份 + backdate nextExpectedTime（模拟停机迟到）
		var nodeIdHolder = new long[1];
		rc = app.newProcedure(() -> {
			var index = tIndexs().get(timerId);
			assertTrue(index != null, "index行必须存在");
			nodeIdHolder[0] = index.getNodeId();
			var node = tNodes().get(index.getNodeId());
			assertTrue(node != null, "node行必须存在");
			var cronTimer = (BCronTimer)requireNonNull(node.getTimers().get(timerId)).getTimerObj().getBean();
			cronTimer.setCronExpression("0 0 0 1 1 ? 2020");
			cronTimer.setNextExpectedTime(System.currentTimeMillis() - 60_000);
			return Procedure.Success;
		}, "TestTimerLoadExhaustedCron.surgery").call();
		assertEquals(Procedure.Success, rc);

		// 重启Timer：loadTimer发现missfire（Nothing分支）→cronNextTime对耗尽表达式抛IAE
		timer.stop();
		timer.start();

		// 核心断言：耗尽行经统一取消路径清除——只摘node内行会遗留孤儿index（offline
		// 簿记同理），offline同名重调发现index却找不到custom恒false，名字永久占用。
		var removedHolder = new boolean[1];
		rc = app.newProcedure(() -> {
			assertTrue(tIndexs().get(timerId) == null,
					"耗尽cron必须清tIndexs（孤儿index永久占用名字，offline同名重调恒false）");
			var node = tNodes().get(nodeIdHolder[0]);
			if (node != null) // 空节点走delayRemove，立即读通常仍在；容忍已被回收
				removedHolder[0] = !node.getTimers().containsKey(timerId);
			return Procedure.Success;
		}, "TestTimerLoadExhaustedCron.verify").call();
		assertEquals(Procedure.Success, rc);
		assertTrue(removedHolder[0], "耗尽cron的node内行必须摘除");
	}

	@Test
	@Timeout(60)
	public void testBadTimersWithMissingHandleClassRemovedOnLoad() throws Exception {
		timer.start();
		var cronTimerIdHolder = new String[1];
		var simpleTimerIdHolder = new String[1];
		var rc = app.newProcedure(() -> {
			cronTimerIdHolder[0] = timer.schedule(
					TimerSpec.ofCron("0 0 0 1 1 ? 2040")
							.missfirePolicy(AbstractTimer.eMissfirePolicyNothing),
					NoopHandle.class, null);
			simpleTimerIdHolder[0] = timer.schedule(
					TimerSpec.ofDelay(600_000).period(60_000)
							.missfirePolicy(AbstractTimer.eMissfirePolicyNothing),
					NoopHandle.class, null);
			return Procedure.Success;
		}, "TestTimerLoadExhaustedCron.scheduleMissingHandle").call();
		assertEquals(Procedure.Success, rc);
		var cronTimerId = cronTimerIdHolder[0];
		var simpleTimerId = simpleTimerIdHolder[0];

		var nodeIdHolder = new long[1];
		rc = app.newProcedure(() -> {
			var cronIndex = requireNonNull(tIndexs().get(cronTimerId));
			nodeIdHolder[0] = cronIndex.getNodeId();
			var node = requireNonNull(tNodes().get(cronIndex.getNodeId()));

			var cronBTimer = requireNonNull(node.getTimers().get(cronTimerId));
			cronBTimer.setHandleName("non.existent.DeletedCronTimerHandle");
			var cronTimer = (BCronTimer)cronBTimer.getTimerObj().getBean();
			cronTimer.setCronExpression("0 0 0 1 1 ? 2020");
			cronTimer.setNextExpectedTime(System.currentTimeMillis() - 60_000);

			var simpleBTimer = requireNonNull(node.getTimers().get(simpleTimerId));
			simpleBTimer.setHandleName("non.existent.DeletedSimpleTimerHandle");
			var simpleTimer = (BSimpleTimer)simpleBTimer.getTimerObj().getBean();
			simpleTimer.setPeriod(Long.MAX_VALUE);
			simpleTimer.setNextExpectedTime(System.currentTimeMillis() - 60_000);
			return Procedure.Success;
		}, "TestTimerLoadExhaustedCron.surgeryMissingHandle").call();
		assertEquals(Procedure.Success, rc);

		// 重启 Timer：坏行对应 handle 类已不存在时，loadTimer 不得因 ClassNotFoundException 中断启动
		timer.stop();
		timer.start();

		rc = app.newProcedure(() -> {
			assertNull(tIndexs().get(cronTimerId), "缺失 handle 的耗尽 cron 索引必须清除");
			assertNull(tIndexs().get(simpleTimerId), "缺失 handle 的溢出 simple 索引必须清除");
			var node = tNodes().get(nodeIdHolder[0]);
			if (node != null) {
				assertTrue(node.getTimers().isEmpty(), "坏定时器条目必须从节点中摘除");
			}
			var root = tNodeRoot().get(ServerId);
			assertNotNull(root);
			assertEquals(0L, root.getHeadNodeId(), "空节点摘链后 headNodeId 应归零");
			assertEquals(0L, root.getTailNodeId(), "空节点摘链后 tailNodeId 应归零");
			return Procedure.Success;
		}, "TestTimerLoadExhaustedCron.verifyMissingHandle").call();
		assertEquals(Procedure.Success, rc);
	}

	@Test
	@Timeout(60)
	public void testOrphanTimerRemovedAndEmptyNodeUnlinkedOnLoad() throws Exception {
		timer.start();
		var timerIdHolder = new String[1];
		var rc = app.newProcedure(() -> {
			timerIdHolder[0] = timer.schedule(
					TimerSpec.ofCron("0 0 0 1 1 ? 2040")
							.missfirePolicy(AbstractTimer.eMissfirePolicyNothing),
					NoopHandle.class, null);
			return Procedure.Success;
		}, "TestTimerLoadExhaustedCron.scheduleOrphan").call();
		assertEquals(Procedure.Success, rc);
		var timerId = timerIdHolder[0];

		var nodeIdHolder = new long[1];
		rc = app.newProcedure(() -> {
			var index = requireNonNull(tIndexs().get(timerId));
			nodeIdHolder[0] = index.getNodeId();
			// 仅删除 _tIndexs，在 _tNodes 中制造孤儿条目
			tIndexs().remove(timerId);
			return Procedure.Success;
		}, "TestTimerLoadExhaustedCron.removeIndexOnly").call();
		assertEquals(Procedure.Success, rc);

		timer.stop();
		timer.start();

		rc = app.newProcedure(() -> {
			var node = tNodes().get(nodeIdHolder[0]);
			if (node != null)
				assertTrue(node.getTimers().isEmpty(), "孤儿条目必须从节点中移除");
			var root = tNodeRoot().get(ServerId);
			assertNotNull(root);
			assertEquals(0L, root.getHeadNodeId(), "孤儿条目清空后的空节点必须摘链（head=0）");
			assertEquals(0L, root.getTailNodeId(), "孤儿条目清空后的空节点必须摘链（tail=0）");
			return Procedure.Success;
		}, "TestTimerLoadExhaustedCron.verifyOrphanUnlink").call();
		assertEquals(Procedure.Success, rc);
	}

	@Test
	@Timeout(60)
	public void testCancelRemoteServerTimerWithoutProviderAppDoesNotThrowNpe() throws Exception {
		timer.start();
		assertNull(app.getProviderApp(), "本测试环境未装配 ProviderApp");
		var timerIdHolder = new String[1];
		var rc = app.newProcedure(() -> {
			timerIdHolder[0] = timer.schedule(
					TimerSpec.ofDelay(600_000),
					NoopHandle.class, null);
			return Procedure.Success;
		}, "TestTimerLoadExhaustedCron.scheduleRemoteCancel").call();
		assertEquals(Procedure.Success, rc);
		var timerId = timerIdHolder[0];

		// 模拟共享数据库中该定时器归属另一台 serverId
		rc = app.newProcedure(() -> {
			var index = requireNonNull(tIndexs().get(timerId));
			index.setServerId(ServerId + 10_000);
			return Procedure.Success;
		}, "TestTimerLoadExhaustedCron.setRemoteServerId").call();
		assertEquals(Procedure.Success, rc);

		var txnLogger = (Logger)LogManager.getLogger(Transaction.class);
		var appender = new RecordingAppender();
		appender.start();
		txnLogger.addAppender(appender);
		var canceledHolder = new boolean[1];
		try {
			rc = app.newProcedure(() -> {
				canceledHolder[0] = timer.cancel(timerId);
				return Procedure.Success;
			}, "TestTimerLoadExhaustedCron.cancelRemoteTimer").call();
		} finally {
			txnLogger.removeAppender(appender);
			appender.stop();
		}
		assertEquals(Procedure.Success, rc);
		assertTrue(canceledHolder[0], "取消远端归属定时器应返回 true");

		var npeEvents = appender.events.stream()
				.filter(e -> e.getLevel().isMoreSpecificThan(Level.ERROR)
						|| e.getThrown() instanceof NullPointerException)
				.toList();
		assertTrue(npeEvents.isEmpty(), "无 ProviderApp 时 tryRedirectCancel 不得抛 NullPointerException: " + npeEvents);

		rc = app.newProcedure(() -> {
			assertNull(tIndexs().get(timerId), "定时器索引应已删除");
			return Procedure.Success;
		}, "TestTimerLoadExhaustedCron.verifyRemoteCancel").call();
		assertEquals(Procedure.Success, rc);
	}

	private static final class RecordingAppender extends AbstractAppender {
		final List<LogEvent> events = new CopyOnWriteArrayList<>();

		RecordingAppender() {
			super("timer-txn-recorder", null, null, true, Property.EMPTY_ARRAY);
		}

		@Override
		public void append(LogEvent event) {
			events.add(event.toImmutable());
		}
	}

	@SuppressWarnings("unchecked")
	private TableX<String, BIndex> tIndexs() {
		var t = app.getTable("Zeze_Builtin_Timer_tIndexs");
		assertTrue(t != null);
		return (TableX<String, BIndex>)t;
	}

	@SuppressWarnings("unchecked")
	private TableX<Long, BNode> tNodes() {
		var t = app.getTable("Zeze_Builtin_Timer_tNodes");
		assertTrue(t != null);
		return (TableX<Long, BNode>)t;
	}

	@SuppressWarnings("unchecked")
	private TableX<Integer, BNodeRoot> tNodeRoot() {
		var t = app.getTable("Zeze_Builtin_Timer_tNodeRoot");
		assertTrue(t != null);
		return (TableX<Integer, BNodeRoot>)t;
	}

	@Test
	public void unknownTimerDefersWhileKnownSiblingIsProcessed() throws Exception {
		timer.start();
		var ids = new String[2];
		assertEquals(0, app.newProcedure(() -> {
			for (int i = 0; i < ids.length; i++)
				ids[i] = timer.schedule(TimerSpec.ofDelay(600_000).period(60_000)
						.missfirePolicy(AbstractTimer.eMissfirePolicyNothing), NoopHandle.class, null);
			return 0;
		}, "scheduleSiblings").call());
		assertEquals(0, app.newProcedure(() -> {
			var node = requireNonNull(tNodes().get(requireNonNull(tIndexs().get(ids[0])).getNodeId()));
			for (var id : ids) {
				var row = requireNonNull(node.getTimers().get(id));
				var spec = (BSimpleTimer)row.getTimerObj().getBean();
				spec.setPeriod(Long.MAX_VALUE);
				spec.setNextExpectedTime(System.currentTimeMillis() - 60_000);
			}
			var bytes = Zeze.Serialize.ByteBuffer.Allocate();
			bytes.WriteLong(12345);
			bytes.WriteByte(0);
			requireNonNull(node.getTimers().get(ids[0])).getCustomData().decode(bytes);
			return 0;
		}, "expireSiblings").call());
		timer.stop();
		timer.start();
		assertEquals(0, app.newProcedure(() -> {
			assertTrue(requireNonNull(timer.getTimer(ids[0])).getCustomData().isUnknown());
			assertNotNull(tIndexs().get(ids[0]));
			assertNull(tIndexs().get(ids[1]));
			return 0;
		}, "verifyDeferredTimer").call());
	}
}
