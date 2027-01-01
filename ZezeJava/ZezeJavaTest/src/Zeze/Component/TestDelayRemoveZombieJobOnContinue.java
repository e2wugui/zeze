package Zeze.Component;

import static java.util.Objects.requireNonNull;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import Zeze.AppBase;
import Zeze.Application;
import Zeze.Builtin.DelayRemove.BJob;
import Zeze.Builtin.Game.Rank.BValueLong;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.Procedure;
import Zeze.Util.Task;
import harness.Fast;
import harness.Regression;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * FND5-21存量治理回归：addJob入口校验只防新增，continueJobs装载期负责清除修复前
 * 已持久化的僵尸行（未注册handleName）——否则走"startJob的NPE被任务框架吞→行不
 * 清理→每次启动重试再失败"的死循环。直接向_tJobs注入僵尸行（绕过addJob，模拟
 * 修复前存量数据），断言continueJobs后僵尸行被删除且合法Job不受影响。
 * @Isolated：与TestDelayRemoveAddJobBeforeStart同因（boot Application的测试并发，
 * 全局表注册互斥），独占运行。
 */
@Fast
@Isolated
public class TestDelayRemoveZombieJobOnContinue {
	@Test
	@Regression
	void managedRestartResumesOnlyExistingRegisteredJobsAfterStartup() throws Exception {
		Task.tryInitThreadPool();
		var conf = TakeoverTestEnv.newConf("off", 600_000, 600_000);
		var first = new Application("Jobs", conf);
		first.start();
		try {
			var dr = first.getDelayRemove();
			Assertions.assertEquals(0, first.newProcedure(() -> {
				for (var name : new String[]{"old", "unavailable"}) {
					var job = new BJob();
					job.setJobHandleName(name);
					dr._tJobs.getOrAdd(conf.getServerId()).getJobs().put(name, job);
				}
				return 0;
			}, "seedJobs").call());
		} finally {
			first.stop();
		}

		var received = new LinkedBlockingQueue<String>();
		class Managed extends AppBase {
			final Application app = new Application("Jobs", conf, this);
			final boolean fail;

			Managed(boolean fail) throws Exception {
				this.fail = fail;
			}

			@Override public Application getZeze() { return app; }

			@Override protected void onStart() {
				var dr = app.getDelayRemove();
				dr.register("old", (d, id, state) -> received.add("old"));
				if (fail)
					throw new IllegalStateException("fail before recovery");
				dr.register("new", (d, id, state) -> received.add("new"));
				Assertions.assertEquals(0, app.newProcedure(() -> {
					dr.addJob("new", EmptyBean.instance);
					return 0;
				}, "addDuringStartup").call());
			}
		}
		try (var failed = new Managed(true)) {
			Assertions.assertEquals("fail before recovery",
					Assertions.assertThrows(IllegalStateException.class, failed::start).getMessage());
			Assertions.assertNull(received.poll(200, TimeUnit.MILLISECONDS));
		}
		try (var managed = new Managed(false)) {
			managed.start();
			managed.start();
			var jobs = new java.util.HashSet<String>();
			jobs.add(received.poll(5, TimeUnit.SECONDS));
			jobs.add(received.poll(5, TimeUnit.SECONDS));
			Assertions.assertEquals(java.util.Set.of("new", "old"), jobs);
			Assertions.assertNull(received.poll(200, TimeUnit.MILLISECONDS));
			Assertions.assertEquals(0, managed.app.newProcedure(() -> {
				Assertions.assertEquals(3, managed.app.getDelayRemove().jobCount());
				return 0;
			}, "checkRetainedJobs").call());
		}
	}

	@Test
	void resumedJobSeesCommittedProgressAndIsNotDispatchedOnRollback() throws Exception {
		Task.tryInitThreadPool();
		var conf = TakeoverTestEnv.newConf("dryrun", 600_000, 600_000);
		var app = new Application("TestDelayRemoveCommittedProgress", conf);
		try {
			app.start();
			var dr = app.getDelayRemove();
			var received = new LinkedBlockingQueue<Long>();
			dr.register("resume", (delayRemove, jobId, jobState) -> {
				var progress = new BValueLong();
				progress.decode(ByteBuffer.Wrap(jobState));
				received.add(progress.getValue());
			});
			var jobs = dr._tJobs;
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				var job = new BJob();
				job.setJobHandleName("resume");
				jobs.getOrAdd(conf.getServerId()).getJobs().put("job", job);
				dr.setJobState("job", new BValueLong(1));
				return Procedure.Success;
			}, "seedJob").call());
			Assertions.assertEquals(Procedure.LogicError, app.newProcedure(() -> {
				dr.continueJobs();
				dr.setJobState("job", new BValueLong(2));
				return Procedure.LogicError;
			}, "rollBackResume").call());
			Assertions.assertNull(received.poll(200, TimeUnit.MILLISECONDS));
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				dr.continueJobs();
				dr.setJobState("job", new BValueLong(3));
				return Procedure.Success;
			}, "commitResume").call());
			Assertions.assertEquals(3L, received.poll(5, TimeUnit.SECONDS));
			Assertions.assertNull(received.poll(200, TimeUnit.MILLISECONDS));

			// 独立应用的启动恢复有独立事务，重复调用不会再次派发。
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				Assertions.assertThrows(IllegalStateException.class, app::resumePendingJobs);
				return Procedure.Success;
			}, "rejectNestedRecovery").call());
			app.resumePendingJobs();
			app.resumePendingJobs();
			Assertions.assertEquals(3L, received.poll(5, TimeUnit.SECONDS));
			Assertions.assertNull(received.poll(200, TimeUnit.MILLISECONDS));
		} finally {
			app.stop();
		}
	}

	@Test
	public void testZombieJobDiscardedOnContinue() throws Exception {
		Task.tryInitThreadPool();
		var conf = TakeoverTestEnv.newConf("dryrun", 600_000, 600_000);
		var app = new Application("TestDelayRemoveZombie", conf);
		try {
			app.start();
			var dr = app.getDelayRemove();
			var serverId = app.getConfig().getServerId();
			var tJobs = dr._tJobs;
			dr.register("UnitTest.DelayRemoveZombie.legit", (delayRemove, jobId, jobState) -> {
			});

			// 合法Job：走正规addJob（行持久化）。
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				dr.addJob("UnitTest.DelayRemoveZombie.legit", EmptyBean.instance);
				return Procedure.Success;
			}, "addLegitJob").call());
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				Assertions.assertEquals(1, dr.jobCount(), "countAfterAdd");
				return Procedure.Success;
			}, "countAfterAdd").call());

			// 注入僵尸行：绕过addJob直接写_tJobs（模拟修复前已持久化的未注册handleName条目）。
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				var bJob = new BJob();
				bJob.setJobHandleName("UnitTest.DelayRemoveZombie.zombie");
				var bb = ByteBuffer.Allocate(16);
				EmptyBean.instance.encode(bb);
				bJob.setJobState(new Binary(bb));
				tJobs.getOrAdd(serverId).getJobs().put("injectedZombieJob", bJob);
				return Procedure.Success;
			}, "injectZombie").call());
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				Assertions.assertEquals(2, dr.jobCount(), "countAfterInject");
				return Procedure.Success;
			}, "countAfterInject").call());

			// 装载期治理：僵尸行被删除，合法Job不受影响。
			dr.continueJobs();
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				Assertions.assertNull(requireNonNull(tJobs.get(serverId)).getJobs().get("injectedZombieJob"),
						"僵尸Job行必须被continueJobs删除（FND5-21存量治理）");
				return Procedure.Success;
			}, "verifyAfterContinue").call());
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				Assertions.assertEquals(1, dr.jobCount(), "countAfterContinue");
				return Procedure.Success;
			}, "countAfterContinue").call());
		} finally {
			app.stop();
		}
	}
}
