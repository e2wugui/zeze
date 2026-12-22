package Zeze.Transaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.invoke.MethodHandles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import Zeze.Application;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Logs.LogLong;
import harness.Fast;
import harness.Regression;
import harness.ForkedJvmExtension;
import harness.FastServerIds;
import harness.proc.Procs;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Fast
public class TestListenerCollectionFailureAfterApply {
	@Regression
	@Test
	void assertionAfterApplyUsesFatalSave(@TempDir Path directory) throws Exception {
		int serverId = FastServerIds.takeoverPoolNext();
		for (var mode : CheckpointMode.values())
			checkFatalSave(directory, serverId, mode);
	}

	private static void checkFatalSave(Path directory, int serverId, CheckpointMode mode) throws Exception {
		var output = directory.resolve("listener-collection-" + mode + ".log");
		var args = Procs.shortLivedJavaArgs("-ea", "-cp", ForkedJvmExtension.frameworkClasspath(Probe.class),
				Probe.class.getName(), Integer.toString(serverId), mode.name());
		args.addFirst(Procs.JAVAW);
		var child = new ProcessBuilder(args)
				.redirectErrorStream(true).redirectOutput(output.toFile()).start();
		try {
			assertTrue(child.waitFor(45, TimeUnit.SECONDS), "fatal save did not terminate the process");
			var log = Files.readString(output);
			ForkedJvmExtension.checkLinkage(log);
			assertTrue(log.contains("APPLIED_BEFORE_COLLECTION"), log);
			String marker = mode == CheckpointMode.Table ? "FATAL_SAVE_ENCODE" : "IMMEDIATE_FLUSH_ENCODE";
			assertTrue(log.indexOf(marker) > log.indexOf("APPLIED_BEFORE_COLLECTION"), log);
			assertFalse(log.contains("COMMIT_RETURNED"), log);
			var expected = System.getProperty("os.name").startsWith("Windows") ? 543543 : 543543 & 255;
			assertEquals(expected, child.exitValue(), log);
		} finally {
			if (child.isAlive())
				assertTrue(child.destroyForcibly().waitFor(5, TimeUnit.SECONDS), "child still alive: " + output);
		}
	}

	public static class Probe {
		public static void main(String[] args) throws Exception {
			var conf = new Config();
			conf.setServerId(Integer.parseInt(args[0]));
			conf.setCheckpointMode(CheckpointMode.valueOf(args[1]));
			conf.setCheckpointPeriod(3_600_000);
			conf.setServiceManager("disable");
			conf.setTakeoverMode("off");
			conf.setDefaultTableConf(new Config.TableConf());
			var db = new Config.DatabaseConf();
			db.setDatabaseUrl("listener_collection_failure_" + conf.getServerId() + "_" + args[1]);
			conf.getDatabaseConfMap().put("", db);
			var app = new Application("ListenerCollectionFailure", conf);
			app.start();
			var table = new TableDynamic<>(app, "listener_collection_records", (Long key) -> {
				var bb = ByteBuffer.Allocate(9);
				bb.WriteLong(key);
				return bb;
			}, ByteBuffer::ReadLong, () -> new FailingBean(app), false, null, Long.class, FailingBean.class);
			table.getChangeListenerMap().addListener((key, change) -> { });
			var handle = MethodHandles.lookup().findVarHandle(FailingBean.class, "value", long.class);
			app.newProcedure(() -> {
				var row = table.getOrAdd(1L);
				Transaction.getCurrentVerifyWrite(row).putLog(new LogLong(row, 1, handle, 10));
				return Procedure.Success;
			}, "ListenerCollectionFailure.write").call();
			System.out.println("COMMIT_RETURNED");
			Runtime.getRuntime().halt(99);
		}
	}

	private static final class FailingBean extends EmptyBean {
		private final Application app;
		private long value;

		FailingBean(Application app) {
			this.app = app;
		}

		@Override
		public void encode(ByteBuffer bb) {
			super.encode(bb);
			// Table 在致命保存时编码，Immediately 在传播 Error 前同步补刷。
			if (value == 10) {
				System.out.println(app.isFatalStopping() ? "FATAL_SAVE_ENCODE" : "IMMEDIATE_FLUSH_ENCODE");
				System.out.flush();
			}
		}

		@Override
		public BeanChange createChange(@Nullable TransactionLog finalLog) {
			if (value == 10) {
				System.out.println("APPLIED_BEFORE_COLLECTION");
				System.out.flush();
			}
			throw new AssertionError("listener log collection failed");
		}
	}
}
