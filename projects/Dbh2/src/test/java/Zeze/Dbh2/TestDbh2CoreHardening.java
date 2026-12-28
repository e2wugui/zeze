package Zeze.Dbh2;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Config;
import Zeze.Net.Binary;
import Zeze.Raft.Raft;
import Zeze.Raft.RaftConfig;
import Zeze.Transaction.Procedure;
import Zeze.Util.Task;
import harness.Fast;
import harness.RaftTestConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回归测试：Dbh2 Core / Manager / Split-Move 状态机前置不变式加固。
 */
@Fast
public class TestDbh2CoreHardening {
	@TempDir
	Path tempDir;

	@BeforeAll
	public static void initPool() {
		Task.tryInitThreadPool();
	}

	private static Binary bin(String s) {
		return new Binary(s.getBytes(StandardCharsets.UTF_8));
	}

	private static BBucketMeta.Data meta(String first, String last, String raft) {
		var m = new BBucketMeta.Data();
		m.setDatabaseName("db");
		m.setTableName("tbl");
		m.setKeyFirst(bin(first));
		m.setKeyLast(bin(last));
		m.setRaftConfig(raft);
		return m;
	}

	private Raft createHeadlessRaft(Dbh2StateMachine sm, int serverId) throws Exception {
		RaftConfig rc = RaftTestConfig.newRaftConfig(serverId, tempDir.resolve("node-" + serverId).toString());
		var raft = new Raft(sm, RaftTestConfig.raftName(serverId), rc, new Config());
		sm.openBucket();
		return raft;
	}

	@Test
	public void testSetSplittingMetaPreconditionsRejectInvalidAndStaleLogs() throws Exception {
		var sm = new Dbh2StateMachine(null);
		var raft = createHeadlessRaft(sm, 9201);
		try {
			// bucketMeta 未设置时拒绝
			var logNoMeta = new LogSetSplittingMeta(meta("m", "z", "raft-to"));
			logNoMeta.apply(null, sm);
			assertEquals(Procedure.RaftRetry, logNoMeta.getApplyResultCode());

			// 设置当前桶 [b, z)
			sm.setBucketMeta(meta("b", "z", "raft-src"));

			// 越界 / keyLast 不等均被拒绝
			assertFalse(sm.setSplittingMeta(meta("a", "z", "raft-to")), "keyFirst < curMeta.keyFirst must be rejected");
			assertFalse(sm.setSplittingMeta(meta("m", "y", "raft-to")), "keyLast != curMeta.keyLast must be rejected");
			assertFalse(sm.setSplittingMeta(meta("z", "z", "raft-to")), "keyFirst >= curMeta.keyLast must be rejected");

			// 合法分裂 [m, z) 通过
			var validLog = new LogSetSplittingMeta(meta("m", "z", "raft-to"));
			validLog.apply(null, sm);
			assertEquals(0L, validLog.getApplyResultCode());
			assertNotNull(Objects.requireNonNull(sm.getBucket()).getSplittingMeta());

			// 已有 splittingMeta 时拒绝覆盖（防并发/跨任期迟到 LogSetSplittingMeta 覆写）
			var dupLog = new LogSetSplittingMeta(meta("n", "z", "raft-other"));
			dupLog.apply(null, sm);
			assertEquals(Procedure.RaftRetry, dupLog.getApplyResultCode());
			assertEquals(bin("m"), sm.getBucket().getSplittingMeta().getKeyFirst());

			// 错配目标的 endSplit / endMove 必须被拒绝
			assertFalse(sm.endSplit(meta("b", "n", "raft-src"), meta("n", "z", "raft-other"), 0L));
			assertFalse(sm.endMove(meta("b", "z", "raft-other"), 0L));

			// 合法 endSplit 成功，留下 pendingSettle
			assertTrue(sm.endSplit(meta("b", "m", "raft-src"), meta("m", "z", "raft-to"), 0L));
			assertEquals(bin("m"), sm.getBucket().getBucketMeta().getKeyLast());
			assertNotNull(sm.getBucket().getPendingSettle());

			// pendingSettle 未清时拒绝新 LogSetSplittingMeta
			assertFalse(sm.setSplittingMeta(meta("e", "m", "raft-to2")));

			// 旧范围迟到 LogEndSplit / LogEndMove 必须被拒绝
			assertFalse(sm.endSplit(meta("b", "m", "raft-src"), meta("m", "z", "raft-to"), 0L));
			assertFalse(sm.endMove(meta("b", "z", "raft-to"), 0L));

			// 清掉 pendingSettle 后可执行 endMove([b, m))
			sm.clearPendingSettle(meta("m", "z", "raft-to"));
			assertTrue(sm.setSplittingMeta(meta("b", "m", "raft-move")));
			assertTrue(sm.endMove(meta("b", "m", "raft-move"), 0L));

			// 死桶后任何 setSplittingMeta / endMove / endSplit 均被拒绝
			assertFalse(sm.setSplittingMeta(meta("b", "m", "raft-again")));
			assertFalse(sm.endMove(meta("b", "m", "raft-move"), 0L));
		} finally {
			raft.shutdown();
			sm.close();
		}
	}

	@Test
	public void testStateMachineLoadNullBucketSafe() throws Exception {
		var sm = new Dbh2StateMachine(null);
		var raft = createHeadlessRaft(sm, 9202);
		try {
			sm.counterGet.incrementAndGet();
			raft.shutdown();
			sm.close();
			assertNull(sm.getBucket());
			assertEquals(0.0, sm.load(), "load() must safely return 0.0 when bucket is closed/restoring");
		} finally {
			sm.close();
		}
	}

	@Test
	public void testParsePortIdSupportsIpv4AndIpv6() {
		assertEquals(10001, Dbh2Manager.parsePortId("127.0.0.1_10001"));
		assertEquals(10002, Dbh2Manager.parsePortId("fe80::1_eth0_10002"));
		assertThrows(IllegalArgumentException.class, () -> Dbh2Manager.parsePortId("noport"));
		assertThrows(IllegalArgumentException.class, () -> Dbh2Manager.parsePortId("trailing_"));
	}
}
