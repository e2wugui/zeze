package Zeze.Dbh2;

import java.nio.file.Path;
import java.time.*;
import java.util.TimeZone;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Raft.RaftLog;
import Zeze.Raft.LogSequence;
import Zeze.Util.RocksDatabase;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

public class TestAppliedCalendar {
	private TimeZone zone;
	@BeforeEach void before() { zone = TimeZone.getDefault(); }
	@AfterEach void after() { TimeZone.setDefault(zone); }

	private static CommitBatch save(RocksDatabase db, Dbh2AppliedState state, long time) throws Exception {
		var r = new CommitBatch();
		r.getUnique().setRequestId(100);
		r.getUnique().setClientId("test");
		r.setCreateTime(time);
		var log = new RaftLog(1, 1, new LogCommitBatch(r));
		try (var batch = db.newBatch()) {
			state.addToBatch(log, batch);
			batch.commit(RocksDatabase.getDefaultWriteOptions());
		}
		assertNotNull(state.getUniqueAppliedStub(r));
		return r;
	}

	@Test void autumnDay(@TempDir Path home) throws Exception {
		var z = ZoneId.of("America/New_York");
		TimeZone.setDefault(TimeZone.getTimeZone(z));
		long create = LocalDateTime.of(2026,11,1,23,50).atZone(z).toInstant().toEpochMilli();
		long now = LocalDateTime.of(2026,11,8,23,20).atZone(z).toInstant().toEpochMilli();
		var valid = LogSequence.class.getDeclaredMethod("isUniqueRequestCreateTimeValid",long.class,long.class,int.class);
		valid.setAccessible(true);
		assertEquals(true, valid.invoke(null,create,now,7));
		try (var db = new RocksDatabase(home.resolve("autumn").toString())) {
			var state = new Dbh2AppliedState(db);
			var request = save(db,state,create);
			// 旧版本按纽约当地日期写入回拨日表。保留 UTC 新表也会掩盖旧表被误删。
			var utc = db.getTableMap().get("Zeze.Dbh2.UniqueApplied.unique.2026.11.2");
			var legacy = db.getOrAddTable("Zeze.Dbh2.UniqueApplied.unique.2026.11.1");
			var key = Zeze.Serialize.ByteBuffer.Allocate();
			request.getUnique().encode(key);
			legacy.put(key.Copy(), utc.get(key.Copy()));
			utc.delete(key.Copy());
			state.removeExpiredUniqueStubTables(now - 8L * 86400000);
			assertNotNull(state.getUniqueAppliedStub(request));
			state.removeExpiredUniqueStubTables(now - 6L * 86400000);
			assertNull(state.getUniqueAppliedStub(request));
		}
	}

	@Test void reopenInDifferentZone(@TempDir Path home) throws Exception {
		long create = Instant.parse("2026-12-01T20:00:00Z").toEpochMilli();
		var path = home.resolve("zone").toString();
		TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
		CommitBatch r;
		try (var db = new RocksDatabase(path)) {
			r = save(db,new Dbh2AppliedState(db),create);
		}
		TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
		try (var db = new RocksDatabase(path)) {
			var state = new Dbh2AppliedState(db);
			assertNotNull(state.getUniqueAppliedStub(r));
			var old = db.getOrAddTable("Zeze.Dbh2.UniqueApplied.unique.2026.12.2");
			var key = Zeze.Serialize.ByteBuffer.Allocate();
			r.getUnique().encode(key);
			var utc = db.getTableMap().get("Zeze.Dbh2.UniqueApplied.unique.2026.12.1");
			var bytes = utc.get(key.Copy());
			old.put(key.Copy(), bytes);
			utc.delete(key.Copy());
			TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
			assertNotNull(state.getUniqueAppliedStub(r));
		}
	}
}
