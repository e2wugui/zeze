package Zeze.Dbh2.Master;

import java.nio.file.Path;
import Zeze.Builtin.Dbh2.Master.TryLock;
import Zeze.Config;
import Zeze.Util.Task;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@harness.Fast
public class TestLockLeaseRecovery {
	private static final class TimedMaster extends Master implements AutoCloseable {
		private final long millis;

		TimedMaster(Path home, long millis) throws Exception {
			super(home.toString(), new Config());
			this.millis = millis;
		}

		@Override
		long lockWallTimeMillis() {
			return millis;
		}
	}

	@Test
	void restartDuringLastFractionOfLease(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		long start = 1_800_000_000_999L;
		long end = start + Master.LOCK_LEASE_SECONDS * 1000;
		var first = new TryLock();
		try (var master = new TimedMaster(home, start)) {
			assertEquals(0, master.ProcessTryLockRequest(first));
		}
		try (var master = new TimedMaster(home, end - 999)) {
			assertEquals(master.errorCode(TryLock.eLockNotExists), master.ProcessTryLockRequest(new TryLock()));
		}
		try (var master = new TimedMaster(home, end + 1)) {
			var second = new TryLock();
			assertEquals(0, master.ProcessTryLockRequest(second));
			assertEquals(first.Result.getLockId() + 1, second.Result.getLockId());
		}
	}
}
