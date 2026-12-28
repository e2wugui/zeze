package Zeze.Dbh2;

import static org.junit.jupiter.api.Assertions.*;

import harness.Fast;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Builtin.Dbh2.BBatch;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Config;
import Zeze.Net.Binary;
import Zeze.Raft.LogSequence;
import Zeze.Raft.Raft;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RaftLog;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 验证 Dbh2StateMachine.onTimer() 的锁序与原子 Resolve(tid) 驱动：
 * 1) restore/reset 持 raft.lock() 调用 timer.cancel(true) 时，onTimer() 严禁反取 raft.lock() 造成 ABBA 死锁；
 * 2) Leader 定时器调用 CommitAgent.resolve(tid) 获取终局（ABORT/COMMIT）后仅经 Raft 日志落盘，应用后清理事务。
 */
@Fast
public class TestRecoveryTimerLockOrder {

	private static final class Fixture implements AutoCloseable {
		final Dbh2StateMachine sm;
		final Raft raft;
		final AtomicInteger resolveDecision = new AtomicInteger(Commit.eResolveAbort);

		Fixture(Path home) throws Exception {
			Task.tryInitThreadPool();
			var conf = RaftConfig.loadFromString("""
					<raft Name="127.0.0.1:19640" DbHome="%s">
					    <node Host="127.0.0.1" Port="19640"/>
					    <node Host="127.0.0.1" Port="19641"/>
					    <node Host="127.0.0.1" Port="19642"/>
					</raft>
					""".formatted(home));
			var fakeDbh2 = org.mockito.Mockito.mock(Dbh2.class);
			var dbh2Conf = new Dbh2Config();
			var bucketMaxField = Dbh2Config.class.getDeclaredField("bucketMaxTime");
			bucketMaxField.setAccessible(true);
			bucketMaxField.setLong(dbh2Conf, -1L);
			org.mockito.Mockito.when(fakeDbh2.getDbh2Config()).thenReturn(dbh2Conf);

			sm = new Dbh2StateMachine(fakeDbh2);
			raft = new Raft(sm, null, conf, new Config());
			cancelTimer(raft, Raft.class, "timerTask");
			cancelTimer(sm, Dbh2StateMachine.class, "timer");
			raft.getLogSequence().trySetTerm(1);

			// 替换 commitAgent 为返回可控终局决策的桩
			var stubAgent = new CommitAgent(false) {
				@Override
				public int resolve(String host, int port, long tid, int rpcTimeout) {
					return resolveDecision.get();
				}
			};
			var caField = Dbh2StateMachine.class.getDeclaredField("commitAgent");
			caField.setAccessible(true);
			var oldCa = (CommitAgent)caField.get(sm);
			if (oldCa != null)
				oldCa.stop();
			caField.set(sm, stubAgent);

			var meta = new BBucketMeta.Data();
			meta.setBucketId(1L);
			meta.setEpoch(1L);
			meta.setDatabaseName("db");
			meta.setTableName("t");
			meta.setKeyFirst(Binary.Empty);
			meta.setKeyLast(Binary.Empty);
			var initArg = new Zeze.Builtin.Dbh2.BInitBucket.Data();
			initArg.setMeta(meta);
			initArg.setMigrationId(0L);
			assertEquals(0L, sm.initBucket(initArg));

			var batch = new BBatch.Data();
			batch.setTid(1L);
			batch.setQueryIp("127.0.0.1");
			batch.setQueryPort(7788);
			var req = new BPrepareBatch.Data("", "db", "t", 1L, 1L, batch);
			assertEquals(0L, sm.prepareBatch(req));
			assertTrue(sm.getTransactions().containsKey(1L));
		}

		void setLeader(boolean value) throws Exception {
			var field = Raft.class.getDeclaredField("state");
			field.setAccessible(true);
			field.set(raft, value ? Raft.RaftState.Leader : Raft.RaftState.Follower);
			var readyTermField = Raft.class.getDeclaredField("leaderReadyTerm");
			readyTermField.setAccessible(true);
			readyTermField.setLong(raft, value ? 1L : 0L);
			if (value) {
				var recordAck = Zeze.Raft.Server.ConnectorEx.class.getDeclaredMethod("recordQuorumAck", long.class, long.class);
				recordAck.setAccessible(true);
				long nowBoot = Zeze.Util.BootClock.bootTimeNanos();
				raft.getServer().getConfig().forEachConnector(c -> {
					try {
						recordAck.invoke(c, 1L, nowBoot);
					} catch (Exception e) {
						throw new RuntimeException(e);
					}
				});
			}
		}

		void tick() throws Exception {
			var method = Dbh2StateMachine.class.getDeclaredMethod("onTimer");
			method.setAccessible(true);
			method.invoke(sm);
		}

		@Override
		public void close() throws Exception {
			raft.shutdown();
			sm.close();
		}
	}

	private static void cancelTimer(Object owner, Class<?> type, String name) throws Exception {
		var field = type.getDeclaredField(name);
		field.setAccessible(true);
		var timer = (Future<?>)field.get(owner);
		if (timer != null)
			timer.cancel(true);
		field.set(owner, null);
	}

	private static void checkCancelWhileRecoveryOwnsRaft(Path home, boolean leader) throws Exception {
		try (var fixture = new Fixture(home)) {
			fixture.setLeader(leader);
			var bodyEntered = new CountDownLatch(1);
			var bodyFinished = new CountDownLatch(1);
			var cancelFinished = new CountDownLatch(1);
			var failure = new AtomicReference<@Nullable Throwable>();
			fixture.raft.lock();
			var timer = TaskSpec.ofAction(() -> {
				bodyEntered.countDown();
				try {
					fixture.tick();
				} catch (Throwable e) {
					failure.set(e);
				} finally {
					bodyFinished.countDown();
				}
			}).schedulePeriodNow(0, 60_000);
			var cancelThread = Thread.ofVirtual().unstarted(() -> {
				timer.cancel(true);
				cancelFinished.countDown();
			});
			try {
				assertTrue(bodyEntered.await(5, TimeUnit.SECONDS));
				cancelThread.start();
				assertTrue(cancelFinished.await(1, TimeUnit.SECONDS),
						"snapshot recovery must be able to join the timer while owning the Raft mutex");
			} finally {
				fixture.raft.unlock();
				timer.cancel(true);
				cancelThread.join(10_000);
				assertFalse(cancelThread.isAlive());
				assertTrue(bodyFinished.await(10, TimeUnit.SECONDS));
			}
			assertNull(failure.get());
			assertTrue(fixture.sm.getTransactions().containsKey(1L), "skipped round retains live transaction");
		}
	}

	@Test
	public void leaderTimerCancelsWhileRecoveryOwnsRaftLock(@TempDir Path home) throws Exception {
		checkCancelWhileRecoveryOwnsRaft(home, true);
	}

	@Test
	public void followerTimerCancelsWhileRecoveryOwnsRaftLock(@TempDir Path home) throws Exception {
		checkCancelWhileRecoveryOwnsRaft(home, false);
	}

	@Test
	public void leaderTimerAppendsResolvedDecisionBeforeRemovingTransaction(@TempDir Path home) throws Exception {
		try (var fixture = new Fixture(home)) {
			fixture.setLeader(true);
			var sequence = fixture.raft.getLogSequence();
			var before = sequence.getLastIndex();
			fixture.tick();
			assertEquals(before + 1, sequence.getLastIndex(), "leader timer must append resolved UndoBatch log");
			assertTrue(fixture.sm.getTransactions().containsKey(1L), "append alone does not remove live txn before apply");
			var read = LogSequence.class.getDeclaredMethod("readLog", long.class);
			read.setAccessible(true);
			fixture.raft.lock();
			try {
				fixture.sm.apply((RaftLog)read.invoke(sequence, before + 1));
			} finally {
				fixture.raft.unlock();
			}
			assertFalse(fixture.sm.getTransactions().containsKey(1L), "applying resolved log cleans live transaction");
		}
	}
}
