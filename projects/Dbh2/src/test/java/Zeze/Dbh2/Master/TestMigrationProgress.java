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
	void queryAloneCannotPreventTimeout() throws Exception {
		active.lastProgressNanos -= TimeUnit.MINUTES.toNanos(11);
		assertEquals(Master.eMigrationInProgress, report(2, 3, 0, 0));
		assertEquals(1, db.abortStaleMigrations());
		assertEquals(0, db.abortStaleMigrations());
	}

	@Test
	void restartGrantsFreshGraceWithoutPersistingProgress() throws Exception {
		var before = table.encodeForRocks().Copy();
		report(2, 3, 10, 50);
		active.lastProgressNanos -= TimeUnit.MINUTES.toNanos(11);
		assertArrayEquals(before, table.encodeForRocks().Copy());
		var restored = new MasterTable.Data();
		restored.decodeFromRocks(ByteBuffer.Wrap(before), System.currentTimeMillis());
		var current = requireNonNull(restored.activeMigrations.get(1L));
		assertEquals(current.createTimeNanos, current.lastProgressNanos);
		db.getTables().put("t", restored);
		assertEquals(0, db.abortStaleMigrations());
	}
}
