package Zeze.Transaction;

import java.nio.file.Path;
import Zeze.Application;
import Zeze.Config;
import Zeze.Util.Cleanup;
import java.util.ArrayList;
import java.util.List;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestApplicationInUseOwnership {
	@TempDir
	Path directory;

	private static final class Registration extends Database.NullOperates {
		boolean held;
		private final List<Registration> attempts;
		private final int rejectAt;

		Registration(List<Registration> attempts, int rejectAt) {
			this.attempts = attempts;
			this.rejectAt = rejectAt;
		}

		int clears;

		@Override
		public void setInUse(int serverId, String global) {
			attempts.add(this);
			if (attempts.size() == rejectAt) {
				held = true; // 另一部署已占用此次申请的库。
				throw new IllegalStateException("registration rejected");
			}
			held = true;
		}

		@Override
		public int clearInUse(int serverId, String global) {
			// 只计申请开始后的释放，忽略可选的启动前运维清理，避免修改 JVM 属性。
			if (attempts.isEmpty())
				return 0;
			clears++;
			held = false;
			return 0;
		}
	}

	private static class RegistrationDatabase extends Database {
		RegistrationDatabase(Registration registration) {
			super(null, new Config.DatabaseConf());
			setDirectOperates(registration);
		}

		@Override
		public Database.Table openTable(String name, int id) {
			throw new UnsupportedOperationException();
		}

		@Override
		public Database.Transaction beginTransaction() {
			throw new UnsupportedOperationException();
		}
	}

	private Application application() throws Exception {
		var conf = new Config();
		conf.setNoDatabase(true);
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.TEST_APPLICATION_IN_USE_OWNERSHIP);
		var database = new Config.DatabaseConf();
		database.setDatabaseType(Config.DbType.RocksDb);
		database.setDatabaseUrl(directory.resolve("database").toString());
		conf.getDatabaseConfMap().put("", database);
		var app = new Application("ApplicationInUseOwnership", conf);
		app.getDatabase("").close();
		app.getDatabases().clear();
		app.getConfig().setNoDatabase(false);
		return app;
	}

	@Test
	void physicalStartFailureClosesPartialAndEarlierDatabasesOnce() throws Exception {
		var app = application();
		var events = new ArrayList<String>();
		var failure = new IllegalStateException("physical start");
		var cleanup = new IllegalStateException("partial close");
		for (String name : List.of("first", "second", "unused")) {
			app.getDatabases().put(name, new RegistrationDatabase(new Registration(new ArrayList<>(), 0)) {
				@Override
				protected void startDatabase() {
					events.add("start " + name);
					if (name.equals("second"))
						throw failure;
				}

				@Override
				protected void closeDatabase(Cleanup errors) {
					events.add("close " + name);
					if (name.equals("second"))
						throw cleanup;
				}
			});
		}
		assertSame(failure, assertThrows(IllegalStateException.class, app::start));
		assertArrayEquals(new Throwable[]{cleanup}, failure.getSuppressed());
		app.stop();
		assertEquals(List.of("start first", "start second", "close second", "close first"), events);
	}

	@Test
	void rejectedRegistrationDoesNotClearExistingOwner() throws Exception {
		var attempts = new ArrayList<Registration>();
		var registration = new Registration(attempts, 1);
		registration.held = true;
		var app = application();
		try {
			app.getDatabases().put("", new RegistrationDatabase(registration));
			assertThrows(IllegalStateException.class, app::start);
			assertEquals(List.of(registration), attempts);
		} finally {
			app.stop();
		}
		assertTrue(registration.held);
		assertEquals(0, registration.clears);
	}

	@Test
	void partialStartOnlyClearsSuccessfullyAcquiredRegistrations() throws Exception {
		var attempts = new ArrayList<Registration>();
		var registrations = List.of(new Registration(attempts, 2), new Registration(attempts, 2),
				new Registration(attempts, 2));
		var app = application();
		try {
			app.getDatabases().put("", new RegistrationDatabase(registrations.get(0)));
			app.getDatabases().put("a", new RegistrationDatabase(registrations.get(1)));
			app.getDatabases().put("b", new RegistrationDatabase(registrations.get(2)));
			assertThrows(IllegalStateException.class, app::start);
			assertEquals(2, attempts.size());
			assertNotSame(attempts.get(0), attempts.get(1));
			assertEquals(Application.StartState.eStopped, app.getStartState());
			assertFalse(attempts.get(0).held);
			assertEquals(1, attempts.get(0).clears);
		} finally {
			app.stop();
		}
		var first = attempts.get(0);
		var refused = attempts.get(1);
		assertFalse(first.held);
		assertEquals(1, first.clears);
		assertTrue(refused.held);
		app.stop();
		for (var registration : registrations)
			assertEquals(registration == first ? 1 : 0, registration.clears);
	}
}
