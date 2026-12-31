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
			state.removeExpiredUniqueStubTables(now - 8L * 86400000);
			assertNotNull(state.getUniqueAppliedStub(request));
			state.removeExpiredUniqueStubTables(now - 7L * 86400000);
			assertNull(state.getUniqueAppliedStub(request));
		}
	}

}
