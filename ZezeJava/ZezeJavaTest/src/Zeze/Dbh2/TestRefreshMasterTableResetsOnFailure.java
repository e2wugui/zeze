package Zeze.Dbh2;

import org.jspecify.annotations.Nullable;

import harness.Extra;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import Zeze.Config;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Dbh2.Master.MasterTable;
import java.util.concurrent.atomic.AtomicInteger;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * FND21 GA-C02回归：startRefreshMasterTable任务体异常必须复位refreshMasterTableTask槽位。
 * bug：置null在reload之后且无异常保护——reload内getBuckets对master短暂不可达即抛
 * RuntimeException（拒绝风暴期间高发时刻），scheduleNow任务异常被Task框架吞掉记日志，
 * 置null永不执行；此后门槛if(null!=refreshMasterTableTask)对一个早已异常完结的Future
 * 永久成立，之后所有PrepareBatch拒绝触发的刷新成为no-op直到进程重启（路由缓存陈旧、
 * 每笔多付一轮refused→redirect，死桶agent不再回收）。
 * 修复=置null移入finally（reload失败记warn，下次拒绝重新触发，自愈）。
 * 钉住三件事：失败后槽位必须回到null；失败后再次触发必须真的重新执行reload（自愈）；
 * 成功路径行为不变（reload成功后槽位同样回到null）。
 * serverId 880段为本用例预留。形态：桩MasterAgent.getBuckets按脚本抛异常/回数据，
 * 持管理器锁反射观测私有槽位（不启真实master，@Fast无全局状态）。
 */
@Fast
@Extra
public class TestRefreshMasterTableResetsOnFailure {

	// 脚本化桩master：前failTimes次getBuckets抛异常（模拟master短暂不可达），之后返回空表。
	private static final class ScriptedMasterAgent extends MasterAgent {
		final AtomicInteger getBucketsCalls = new AtomicInteger();
		volatile int failTimes;

		ScriptedMasterAgent(int failTimes) {
			super(new Config());
			this.failTimes = failTimes;
		}

		@Override
		public MasterTable.Data getBuckets(String database, String table) {
			if (getBucketsCalls.incrementAndGet() <= failTimes)
				throw new RuntimeException("injected getBuckets failure (master unreachable)");
			return new MasterTable.Data();
		}

		@Override
		public void stop() {
			// 未start的服务：跳过service.stop()。
		}
	}

	@SuppressWarnings("unchecked")
	private static ConcurrentHashMap<String, MasterAgent> getMasterAgentMap(Dbh2AgentManager manager) throws Exception {
		Field field = Dbh2AgentManager.class.getDeclaredField("masterAgent");
		field.setAccessible(true);
		return (ConcurrentHashMap<String, MasterAgent>)field.get(manager);
	}

	private static @Nullable Future<?> getRefreshTask(Dbh2AgentManager manager) throws Exception {
		Field field = Dbh2AgentManager.class.getDeclaredField("refreshMasterTableTask");
		field.setAccessible(true);
		manager.lock();
		try {
			return (Future<?>)field.get(manager);
		} finally {
			manager.unlock();
		}
	}

	// 调度和任务体共用 manager 的可重入锁。先取到该轮 Future，再允许任务体进入。
	private static void refresh(Dbh2AgentManager manager) throws Exception {
		Future<?> task;
		manager.lock();
		try {
			manager.startRefreshMasterTable("127.0.0.1_1", "db1", "t1");
			task = java.util.Objects.requireNonNull(getRefreshTask(manager));
		} finally {
			manager.unlock();
		}
		task.get(10, java.util.concurrent.TimeUnit.SECONDS);
		Assertions.assertNull(getRefreshTask(manager), "reload 后刷新槽位必须复位");
	}

	@Test
	public void testSlotResetsAfterFailedReloadAndSelfHeals(@TempDir Path tempDir) throws Exception {
		Zeze.Util.Task.tryInitThreadPool(); // scheduleNow任务需要任务线程池
		// 远程提交模式配置：Dbh2AgentManager构造不创建本地Commit/CommitRocks（无磁盘副作用）。
		var config = Config.load(Dbh2AgentStubSupport.writeRemoteCommitConfig(tempDir).toString());
		var manager = new Dbh2AgentManager(new Dbh2AgentStubSupport.NullServiceAgent(), config, 880);
		try {
			var stub = new ScriptedMasterAgent(1); // 首次reload失败，第二次成功
			getMasterAgentMap(manager).put("127.0.0.1_1", stub);

			refresh(manager);
			Assertions.assertEquals(1, stub.getBucketsCalls.get());
			refresh(manager);
			Assertions.assertEquals(2, stub.getBucketsCalls.get());
		} finally {
			manager.stop();
		}
	}
}
