package Zeze.Dbh2;

import static org.mockito.Mockito.*;

import Zeze.Raft.RaftConfig;
import harness.Extra;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * DestroyBucket（建桶半失败回滚协议）的manager侧语义：对真实在册raft销毁——
 * 摘账（dbh2s/proxyServer派发）、关raft、删桶目录；桶目录里的raft.xml残留会被
 * Dbh2Manager.start()的目录扫描复活成幽灵raft，删除必须确定。幂等：已销毁（或
 * 从未建）重发同样成功。直驱destroyBucket（包内）——rpc链路由MasterDatabase
 * 回滚路径与全栈用例覆盖。
 */
@Extra
public class TestDbh2DestroyBucket {
	@Test
	@SuppressWarnings("unchecked")
	void bucketCloseFailureCannotBecomeSuccessAfterRemoval() throws Exception {
		var env = new Dbh2TestEnv();
		env.prepareNewEnvironment();
		try {
			var manager = env.managers.getFirst();
			var xmls = new ArrayList<File>();
			collectRaftXmls(env.managerHome(0).toFile(), xmls);
			var file = xmls.getFirst().toPath();
			var xml = Files.readString(file);
			var table = file.getParent().getParent().getParent();
			var names = RaftConfig.loadFromString(xml).getSortedNames();
			var field = Dbh2Manager.class.getDeclaredField("dbh2s");
			field.setAccessible(true);
			var buckets = (Map<String, Dbh2>)field.get(manager);
			var state = buckets.get(names).getStateMachine();
			var real = java.util.Objects.requireNonNull(state.getBucket());
			var failing = mock(Bucket.class, org.mockito.AdditionalAnswers.delegatesTo(real));
			var failure = new IllegalStateException("injected bucket close failure");
			doAnswer(call -> {
				real.close();
				throw failure;
			}).when(failing).close();
			var bucketField = Dbh2StateMachine.class.getDeclaredField("bucket");
			bucketField.setAccessible(true);
			bucketField.set(state, failing);
			var dbName = table.getParent().getFileName().toString();
			var tableName = table.getFileName().toString();
			var error = Assertions.assertThrows(RuntimeException.class, () -> manager.destroyBucket(dbName, tableName, xml));
			Assertions.assertSame(failure, error.getCause());
			Assertions.assertNull(state.getBucket());
			Assertions.assertFalse(buckets.containsKey(names));
			Assertions.assertThrows(IOException.class, () -> manager.destroyBucket(dbName, tableName, xml));
			verify(failing).close();
			Assertions.assertTrue(Files.exists(file));
		} finally {
			env.stopAll();
		}
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void directoryFailureCanRetryWithoutRestart(@TempDir Path home) throws Exception {
		var manager = new Dbh2Manager(home.toString(), "zeze0.xml");
		try {
			var xml = """
					<raft Name="127.0.0.1_25501"><node Host="127.0.0.1" Port="25501"/></raft>
					""";
			var dir = Files.createDirectories(home.resolve("db1/t1/25501"));
			var file = Files.createFile(dir.resolve("busy"));
			try (var ignored = Files.newByteChannel(file, StandardOpenOption.READ,
					com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE)) {
				Assertions.assertThrows(IllegalStateException.class, () -> manager.destroyBucket("db1", "t1", xml));
				Assertions.assertTrue(Files.exists(file));
			}
			manager.destroyBucket("db1", "t1", xml);
			Assertions.assertFalse(Files.exists(dir));
		} finally {
			manager.stop();
		}
	}

	@Test
	public void testDestroyBucketRemovesDirAndIdempotent() throws Exception {
		var env = new Dbh2TestEnv();
		env.prepareNewEnvironment();
		try {
			var manager = env.managers.get(0);
			// manager落盘的raft.xml即master发给它的同款替换后配置（destroyBucket按名字解析portId）。
			var raftXmls = new ArrayList<File>();
			collectRaftXmls(env.managerHome(0).toFile(), raftXmls);
			Assertions.assertFalse(raftXmls.isEmpty(), "env prepare后manager必须已持有真实bucket raft");
			var raftXml = raftXmls.get(0);
			var raftStr = Files.readString(raftXml.toPath());
			// 布局 home/<db>/<table>/<portId>/<nodeDir>/raft.xml：向上取db/table/portId三段。
			var nodeDir = raftXml.getParentFile();
			var portDir = nodeDir.getParentFile();
			var tableDir = portDir.getParentFile();
			var dbDir = tableDir.getParentFile();

			manager.destroyBucket(dbDir.getName(), tableDir.getName(), raftStr);

			Assertions.assertFalse(portDir.exists(), "桶目录必须删除——raft.xml残留会被start()扫描复活成幽灵raft");

			// 幂等：对已销毁（磁盘无目录、内存无raft）的目标重发同样成功。
			manager.destroyBucket(dbDir.getName(), tableDir.getName(), raftStr);
			Assertions.assertFalse(portDir.exists());
		} finally {
			env.stopAll();
		}
	}

	private static void collectRaftXmls(File dir, ArrayList<File> out) {
		var list = dir.listFiles();
		if (null == list)
			return;
		for (var f : list) {
			if (f.isDirectory())
				collectRaftXmls(f, out);
			else if (f.isFile() && f.getName().equals("raft.xml"))
				out.add(f);
		}
	}
}
