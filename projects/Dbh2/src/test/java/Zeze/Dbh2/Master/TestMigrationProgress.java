package Zeze.Dbh2.Master;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

import harness.Fast;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Builtin.Dbh2.Master.QueryMigration;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.Task;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Fast
public class TestMigrationProgress {
	private Master master;
	private MasterDatabase db;
	private final MasterTable.Data table = new MasterTable.Data();
	private MasterTable.ActiveMigration active;

	@BeforeEach
	void setup(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		master = new Master(home.toString(), new Config());
		db = new MasterDatabase(master, "db");
		var plan = new BMigrationPlan.Data();
		plan.setSourceBucketId(1);
		plan.setSourceEpoch(2);
		plan.setMigrationId(3);
		active = new MasterTable.ActiveMigration(plan, System.currentTimeMillis());
		table.activeMigrations.put(1L, active);
		db.getTables().put("t", table);
	}

	@AfterEach
	void close() {
		if (db != null)
			db.close();
		if (master != null)
			master.close();
	}

	private int report(long epoch, long id, long token, long seq) throws Exception {
		var query = new QueryMigration();
		query.Argument.setDatabaseName("db");
		query.Argument.setTableName("t");
		query.Argument.setSourceBucketId(1);
		query.Argument.setSourceEpoch(epoch);
		query.Argument.setMigrationId(id);
		query.Argument.setImportFenceToken(token);
		query.Argument.setProgressSeq(seq);
		assertEquals(0, db.queryMigration(query));
		return query.Result.getStatus();
	}

	@Test
	void onlyNewConfirmedProgressRefreshesTimeout() throws Exception {
		assertEquals(600_000, master.getDbh2Config().getMigrationTimeoutMs());
		assertEquals(Master.eMigrationInProgress, report(2, 3, 10, 5));
		long stale = System.nanoTime() - TimeUnit.MINUTES.toNanos(11);
		active.lastProgressNanos = stale;
		assertEquals(Master.eMigrationInProgress, report(2, 3, 0, 0));
		report(2, 3, 0, 10);
		report(2, 3, 11, 0);
		report(2, 3, 10, 5);
		report(2, 3, 10, 4);
		report(2, 3, 9, 500);
		report(1, 3, 12, 6);
		assertEquals(Master.eMigrationAborted, report(2, 4, 12, 6));
		assertEquals(stale, active.lastProgressNanos);
		report(2, 3, 10, 6);
		assertTrue(active.lastProgressNanos > stale);
		assertEquals(0, db.abortStaleMigrations());
	}

	@Test
	void newAttemptStartsAtOneAndOldLeaderCannotKeepItAlive() throws Exception {
		report(2, 3, 10, 100);
		long stale = System.nanoTime() - TimeUnit.MINUTES.toNanos(11);
		active.lastProgressNanos = stale;
		report(2, 3, 11, 1);
		assertTrue(active.lastProgressNanos > stale);
		active.lastProgressNanos = stale;
		report(2, 3, 10, 101);
		assertEquals(1, db.abortStaleMigrations());
		assertEquals(Master.eMigrationAborted, report(2, 3, 12, 1));
		assertTrue(table.activeMigrations.isEmpty());
	}

	@Test
	void onlyTwoAttemptsCanRefreshWhileReplayingTheSamePrefix() throws Exception {
		report(2, 3, 10, 100);
		long stale = System.nanoTime() - TimeUnit.MINUTES.toNanos(11);
		for (long token = 11; token <= 12; token++) {
			for (long seq : new long[]{1, 50, 100}) {
				active.lastProgressNanos = stale;
				report(2, 3, token, seq);
				assertTrue(active.lastProgressNanos > stale);
			}
		}
		active.lastProgressNanos = stale;
		report(2, 3, 13, 1);
		report(2, 3, 12, 101); // 旧代次即使突破最高点也无效
		report(2, 3, 13, 100);
		report(2, 3, 14, 100);
		assertEquals(stale, active.lastProgressNanos);
		assertEquals(1, db.abortStaleMigrations());
		assertEquals(Master.eMigrationAborted, report(2, 3, 15, 101));
	}

	@Test
	void exceedingHighWaterMarkRestoresBothCatchUpAttempts() throws Exception {
		long stale = System.nanoTime() - TimeUnit.MINUTES.toNanos(11);
		report(2, 3, 10, 100);
		for (long token = 11; token <= 13; token++)
			report(2, 3, token, 50);
		active.lastProgressNanos = stale;
		report(2, 3, 13, 99);
		assertEquals(stale, active.lastProgressNanos);
		report(2, 3, 13, 101);
		assertTrue(active.lastProgressNanos > stale);
		for (long token = 14; token <= 15; token++) {
			active.lastProgressNanos = stale;
			report(2, 3, token, 1);
			assertTrue(active.lastProgressNanos > stale);
		}
		active.lastProgressNanos = stale;
		report(2, 3, 16, 101);
		assertEquals(stale, active.lastProgressNanos);
		report(2, 3, 17, 102);
		assertTrue(active.lastProgressNanos > stale);
		assertEquals(0, db.abortStaleMigrations());
	}

	@Test
	void queryAloneCannotPreventTimeout() throws Exception {
		active.lastProgressNanos -= TimeUnit.MINUTES.toNanos(11);
		assertEquals(Master.eMigrationInProgress, report(2, 3, 0, 0));
		assertEquals(1, db.abortStaleMigrations());
		assertEquals(0, db.abortStaleMigrations());
	}

	@Test
	void restartGrantsFreshGraceWithoutPersistingProgress() throws Exception {
		var before = table.encodeForRocks().Copy();
		for (long token = 10; token <= 13; token++)
			report(2, 3, token, 50);
		active.lastProgressNanos -= TimeUnit.MINUTES.toNanos(11);
		assertArrayEquals(before, table.encodeForRocks().Copy());
		var restored = new MasterTable.Data();
		restored.decodeFromRocks(ByteBuffer.Wrap(before), System.currentTimeMillis());
		var current = requireNonNull(restored.activeMigrations.get(1L));
		assertEquals(current.createTimeNanos, current.lastProgressNanos);
		db.getTables().put("t", restored);
		assertEquals(0, db.abortStaleMigrations());
		current.lastProgressNanos -= TimeUnit.MINUTES.toNanos(11);
		report(2, 3, 14, 1);
		assertEquals(0, db.abortStaleMigrations());
	}
}
