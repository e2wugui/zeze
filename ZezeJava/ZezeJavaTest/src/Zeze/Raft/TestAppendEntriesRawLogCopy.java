package Zeze.Raft;

import java.net.SocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Service;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Util.StableHash;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TimeThrottle;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证 Raft 日志复制直接复用 RocksDB 原始字节、仅解码头部以及不超读批量上限后的下一条日志，
 * 同时确认 Follower 侧 prevLog/conflictCheck 走头部解码而对新到达 entries 保持完整解码校验。
 */
@Fast
public class TestAppendEntriesRawLogCopy {
	private static final class StubAsyncSocket extends AsyncSocket {
		StubAsyncSocket(Service service) {
			super(service);
			setHandshakeDone(true);
		}

		@Override
		public Type getType() {
			return Type.eClient;
		}

		@Override
		protected void doClose(@Nullable Throwable ex, boolean gracefully) {
		}

		@Override
		public boolean Send(byte[] bytes, int offset, int length) {
			return true;
		}

		@Override
		public @Nullable TimeThrottle getTimeThrottle() {
			return null;
		}

		@Override
		public @Nullable SocketAddress getRemoteAddress() {
			return null;
		}
	}

	private static final class ReadyConnectorEx extends Server.ConnectorEx {
		@SuppressWarnings("unchecked")
		ReadyConnectorEx(String host, int port, AsyncSocket readySocket) throws Exception {
			super(host, port);
			var futureField = Zeze.Net.Connector.class.getDeclaredField("futureSocket");
			futureField.setAccessible(true);
			var future = (Zeze.Util.TaskCompletionSource<AsyncSocket>)futureField.get(this);
			future.setResult(readySocket);
		}
	}

	private static final class CountingLog extends Log {
		static final int TYPE_ID = StableHash.hash32(CountingLog.class.getName());

		private final AtomicInteger encodeCount;
		private final AtomicInteger decodeCount;
		private String payload;

		CountingLog(AtomicInteger encodeCount, AtomicInteger decodeCount, String payload) {
			super(null);
			this.encodeCount = encodeCount;
			this.decodeCount = decodeCount;
			this.payload = payload;
		}

		String getPayload() {
			return payload;
		}

		@Override
		public long typeId() {
			return TYPE_ID;
		}

		@Override
		public void apply(RaftLog holder, StateMachine stateMachine) {
		}

		@Override
		public void encode(ByteBuffer bb) {
			encodeCount.incrementAndGet();
			super.encode(bb);
			bb.WriteString(payload);
		}

		@Override
		public void decode(IByteBuffer bb) {
			decodeCount.incrementAndGet();
			super.decode(bb);
			payload = bb.ReadString();
		}
	}

	private static final class CountingStateMachine extends StateMachine {
		final AtomicInteger factoryCalls = new AtomicInteger();
		final AtomicInteger encodeCount = new AtomicInteger();
		final AtomicInteger decodeCount = new AtomicInteger();

		CountingStateMachine() {
			addFactory(CountingLog.TYPE_ID, () -> {
				factoryCalls.incrementAndGet();
				return new CountingLog(encodeCount, decodeCount, "");
			});
		}

		void resetCounters() {
			factoryCalls.set(0);
			encodeCount.set(0);
			decodeCount.set(0);
		}

		@Override
		public SnapshotResult snapshot(String path) {
			throw new UnsupportedOperationException();
		}

		@Override
		public void loadSnapshot(String path) {
		}
	}

	private static Raft newRaft(int portBase, Path home, CountingStateMachine sm) throws Exception {
		var name = "127.0.0.1:" + portBase;
		var conf = RaftConfig.loadFromString("""
				<raft Name="%s" DbHome="%s">
				  <node Host="127.0.0.1" Port="%d"/>
				  <node Host="127.0.0.1" Port="%d"/>
				  <node Host="127.0.0.1" Port="%d"/>
				</raft>
				""".formatted(name, home, portBase, portBase + 1, portBase + 2));
		return new Raft(sm, null, conf, new Config());
	}

	private static void promoteToLeader(Raft raft) throws Exception {
		var stateField = Raft.class.getDeclaredField("state");
		stateField.setAccessible(true);
		stateField.set(raft, Raft.RaftState.Leader);
	}

	private static void setLongField(LogSequence seq, String fieldName, long value) throws Exception {
		var f = LogSequence.class.getDeclaredField(fieldName);
		f.setAccessible(true);
		f.setLong(seq, value);
	}

	private static RocksDatabase.Table logsTable(LogSequence seq) throws Exception {
		var f = LogSequence.class.getDeclaredField("logs");
		f.setAccessible(true);
		return requireNonNull((RocksDatabase.Table)f.get(seq));
	}

	private static void putRawLogBytes(LogSequence seq, long index, byte[] value) throws Exception {
		var key = ByteBuffer.Allocate(9);
		key.WriteLong(index);
		logsTable(seq).put(seq.getWriteOptions(), key.Bytes, 0, key.WriteIndex, value, 0, value.length);
	}

	private static void deleteRawLog(LogSequence seq, long index) throws Exception {
		var key = ByteBuffer.Allocate(9);
		key.WriteLong(index);
		logsTable(seq).delete(seq.getWriteOptions(), key.Bytes, 0, key.WriteIndex);
	}

	@Test
	void trySendAppendEntriesReusesRawBytesWithoutDecodeOrReencode(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var sm = new CountingStateMachine();
		var raft = newRaft(19790, home, sm);
		try {
			var seq = raft.getLogSequence();
			seq.trySetTerm(3);
			promoteToLeader(raft);

			var log1 = new RaftLog(2, 1, new CountingLog(sm.encodeCount, sm.decodeCount, "alpha"));
			var log2 = new RaftLog(3, 2, new CountingLog(sm.encodeCount, sm.decodeCount, "beta"));
			var log3 = new RaftLog(3, 3, new CountingLog(sm.encodeCount, sm.decodeCount, "gamma"));
			seq.saveLog(log1);
			seq.saveLog(log2);
			seq.saveLog(log3);
			setLongField(seq, "lastIndex", 3);

			var expected2 = new Binary(log2.encode());
			var expected3 = new Binary(log3.encode());
			sm.resetCounters();

			var connector = new ReadyConnectorEx("127.0.0.1", 19791, new StubAsyncSocket(raft.getServer()));
			connector.setNextIndex(2);

			raft.lock();
			try {
				seq.trySendAppendEntries(connector, null);
				var pending = connector.getPending();
				assertNotNull(pending);
				assertEquals(3, pending.Argument.getTerm());
				assertEquals(1, pending.Argument.getPrevLogIndex());
				assertEquals(2, pending.Argument.getPrevLogTerm());
				assertEquals(3, pending.Argument.getLastEntryIndex());
				assertEquals(2, pending.Argument.getEntries().size());
				assertEquals(expected2, pending.Argument.getEntries().get(0));
				assertEquals(expected3, pending.Argument.getEntries().get(1));
			} finally {
				raft.unlock();
			}

			assertEquals(0, sm.factoryCalls.get(), "日志复制不得通过 logFactory 构造业务 Log");
			assertEquals(0, sm.decodeCount.get(), "日志复制不得完整解码业务日志");
			assertEquals(0, sm.encodeCount.get(), "日志复制不得重新编码业务日志");
		} finally {
			raft.shutdown();
		}
	}

	@Test
	void trySendAppendEntriesRespectsMaxCountWithoutOverReadingNextEntry(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var sm = new CountingStateMachine();
		var raft = newRaft(19793, home, sm);
		try {
			var seq = raft.getLogSequence();
			seq.trySetTerm(1);
			promoteToLeader(raft);
			raft.getRaftConfig().setMaxAppendEntriesCount(2);

			seq.saveLog(new RaftLog(1, 1, new CountingLog(sm.encodeCount, sm.decodeCount, "e1")));
			seq.saveLog(new RaftLog(1, 2, new CountingLog(sm.encodeCount, sm.decodeCount, "e2")));
			// 第 3 条故意写入截断坏字节；若循环在达到 maxCount=2 后仍多读下一条，decodeTermIndex 会立刻抛异常。
			putRawLogBytes(seq, 3, new byte[0]);
			seq.saveLog(new RaftLog(1, 4, new CountingLog(sm.encodeCount, sm.decodeCount, "e4")));
			setLongField(seq, "lastIndex", 4);
			sm.resetCounters();

			var connector = new ReadyConnectorEx("127.0.0.1", 19794, new StubAsyncSocket(raft.getServer()));
			connector.setNextIndex(1);

			raft.lock();
			try {
				seq.trySendAppendEntries(connector, null);
				var pending = connector.getPending();
				assertNotNull(pending);
				assertEquals(0, pending.Argument.getPrevLogIndex());
				assertEquals(0, pending.Argument.getPrevLogTerm());
				assertEquals(2, pending.Argument.getEntries().size());
				assertEquals(2, pending.Argument.getLastEntryIndex());
			} finally {
				raft.unlock();
			}

			assertEquals(0, sm.factoryCalls.get());
			assertEquals(0, sm.decodeCount.get());
			assertEquals(0, sm.encodeCount.get());
		} finally {
			raft.shutdown();
		}
	}

	@Test
	void trySendAppendEntriesStopsAtLogHoleAndFailsCleanlyOnTruncatedHeader(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var sm = new CountingStateMachine();
		var raft = newRaft(19796, home, sm);
		try {
			var seq = raft.getLogSequence();
			seq.trySetTerm(1);
			promoteToLeader(raft);

			seq.saveLog(new RaftLog(1, 1, new CountingLog(sm.encodeCount, sm.decodeCount, "e1")));
			seq.saveLog(new RaftLog(1, 2, new CountingLog(sm.encodeCount, sm.decodeCount, "e2")));
			seq.saveLog(new RaftLog(1, 3, new CountingLog(sm.encodeCount, sm.decodeCount, "e3")));
			seq.saveLog(new RaftLog(1, 4, new CountingLog(sm.encodeCount, sm.decodeCount, "e4")));
			deleteRawLog(seq, 3);
			setLongField(seq, "lastIndex", 4);
			sm.resetCounters();

			var connector = new ReadyConnectorEx("127.0.0.1", 19797, new StubAsyncSocket(raft.getServer()));
			connector.setNextIndex(1);

			raft.lock();
			try {
				seq.trySendAppendEntries(connector, null);
				var pending = connector.getPending();
				assertNotNull(pending);
				assertEquals(2, pending.Argument.getEntries().size());
				assertEquals(2, pending.Argument.getLastEntryIndex());

				// nextIndex 对应截断头部时抛出异常，且已清空 pending 槽位不阻塞后续重试。
				putRawLogBytes(seq, 4, new byte[0]);
				connector.setNextIndex(4);
				assertThrows(IllegalStateException.class, () -> seq.trySendAppendEntries(connector, pending));
				assertNull(connector.getPending());
			} finally {
				raft.unlock();
			}
		} finally {
			raft.shutdown();
		}
	}

	@Test
	void followerHeartbeatAndConflictCheckDecodeHeaderOnlyWhileValidatingIncomingEntries(@TempDir Path home)
			throws Exception {
		Task.tryInitThreadPool();
		var sm = new CountingStateMachine();
		var raft = newRaft(19799, home, sm);
		try {
			var seq = raft.getLogSequence();
			raft.lock();
			try {
				seq.trySetTerm(1);
				var log1 = new RaftLog(1, 1, new CountingLog(sm.encodeCount, sm.decodeCount, "v1"));
				var log2 = new RaftLog(1, 2, new CountingLog(sm.encodeCount, sm.decodeCount, "v2"));
				var log3 = new RaftLog(1, 3, new CountingLog(sm.encodeCount, sm.decodeCount, "v3"));
				seq.saveLog(log1);
				seq.saveLog(log2);
				seq.saveLog(log3);
				setLongField(seq, "lastIndex", 3);

				var raw2 = new Binary(log2.encode());
				var raw3Same = new Binary(log3.encode());
				var raw3Conflict = new Binary(
						new RaftLog(2, 3, new CountingLog(sm.encodeCount, sm.decodeCount, "v3-new")).encode());
				sm.resetCounters();

				// 1. 空心跳：prevLog 只解头部，不触发业务解码。
				var heartbeat = new AppendEntries();
				heartbeat.Argument.setTerm(1);
				heartbeat.Argument.setLeaderId("127.0.0.1:19800");
				heartbeat.Argument.setPrevLogIndex(3);
				heartbeat.Argument.setPrevLogTerm(1);
				heartbeat.Argument.setLeaderCommit(0);
				seq.followerOnAppendEntries(heartbeat);
				assertTrue(heartbeat.Result.getSuccess());
				assertEquals(0, sm.factoryCalls.get(), "心跳校验 prevLog 不得触发完整解码");
				assertEquals(0, sm.decodeCount.get());

				// 2. 重叠无冲突批次：本地 prevLog 与 conflictCheck 只解头部，仅新到达的 2 条 entries 完整解码校验。
				var overlap = new AppendEntries();
				overlap.Argument.setTerm(1);
				overlap.Argument.setLeaderId("127.0.0.1:19800");
				overlap.Argument.setPrevLogIndex(1);
				overlap.Argument.setPrevLogTerm(1);
				overlap.Argument.setLeaderCommit(0);
				overlap.Argument.getEntries().add(raw2);
				overlap.Argument.getEntries().add(raw3Same);
				overlap.Argument.setLastEntryIndex(3);
				seq.followerOnAppendEntries(overlap);
				assertTrue(overlap.Result.getSuccess());
				assertEquals(2, sm.factoryCalls.get(), "仅 incoming entries 完整解码校验，本地 prevLog/conflictCheck 不解码");
				assertEquals(2, sm.decodeCount.get());

				// 3. 冲突覆盖：本地 idx=2 匹配跳过、idx=3 term 冲突截断替换。
				sm.resetCounters();
				var conflict = new AppendEntries();
				conflict.Argument.setTerm(2);
				conflict.Argument.setLeaderId("127.0.0.1:19800");
				conflict.Argument.setPrevLogIndex(1);
				conflict.Argument.setPrevLogTerm(1);
				conflict.Argument.setLeaderCommit(0);
				conflict.Argument.getEntries().add(raw2);
				conflict.Argument.getEntries().add(raw3Conflict);
				conflict.Argument.setLastEntryIndex(3);
				seq.followerOnAppendEntries(conflict);
				assertTrue(conflict.Result.getSuccess());
				assertEquals(3, seq.getLastIndex());
				// 2 条 incoming entries 完整解码 + 1 次 removeLog(3) 解码清理唯一请求存根；本地 prevLog/conflictCheck 均未全量解码。
				assertEquals(3, sm.decodeCount.get());

				var replaced3 = seq.readLog(3);
				assertNotNull(replaced3);
				assertEquals(2, replaced3.getTerm());
				assertEquals("v3-new", ((CountingLog)requireNonNull(replaced3.getLog())).getPayload());
			} finally {
				raft.unlock();
			}
		} finally {
			raft.shutdown();
		}
	}

	@Test
	void waitLogFateDeterminedChecksHeaderWithoutFullDecode(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var sm = new CountingStateMachine();
		var raft = newRaft(19802, home, sm);
		try {
			var seq = raft.getLogSequence();
			raft.lock();
			try {
				seq.trySetTerm(1);
				seq.saveLog(new RaftLog(1, 1, new CountingLog(sm.encodeCount, sm.decodeCount, "a1")));
				seq.saveLog(new RaftLog(1, 2, new CountingLog(sm.encodeCount, sm.decodeCount, "a2")));
				setLongField(seq, "lastIndex", 2);
				setLongField(seq, "commitIndex", 2);
				setLongField(seq, "lastApplied", 2);
			} finally {
				raft.unlock();
			}
			sm.resetCounters();

			assertEquals(LogSequence.LogFate.Applied, seq.waitLogFateDetermined(2, 100, 1));
			assertEquals(LogSequence.LogFate.Removed, seq.waitLogFateDetermined(2, 100, 2));
			assertEquals(LogSequence.LogFate.Removed, seq.waitLogFateDetermined(3, 100, 1));
			assertEquals(0, sm.factoryCalls.get(), "waitLogFateDetermined 仅查头部/存在性，不得完整解码");
			assertEquals(0, sm.decodeCount.get());
		} finally {
			raft.shutdown();
		}
	}

	@SuppressWarnings("unchecked")
	private static void attachReadySocket(Server.ConnectorEx connector, AsyncSocket socket) throws Exception {
		var futureField = Zeze.Net.Connector.class.getDeclaredField("futureSocket");
		futureField.setAccessible(true);
		var future = (Zeze.Util.TaskCompletionSource<AsyncSocket>)futureField.get(connector);
		future.setResult(socket);
	}

	@Test
	void appendLogPassesEncodedBinaryDirectlyToFollowers(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var sm = new CountingStateMachine();
		var raft = newRaft(19805, home, sm);
		try {
			var seq = raft.getLogSequence();
			seq.trySetTerm(2);
			promoteToLeader(raft);

			var connectors = new ArrayList<Server.ConnectorEx>();
			raft.getServer().getConfig().forEachConnector(c -> connectors.add((Server.ConnectorEx)c));
			assertEquals(2, connectors.size());
			for (var c : connectors) {
				attachReadySocket(c, new StubAsyncSocket(raft.getServer()));
				c.setNextIndex(1);
			}
			sm.resetCounters();

			// 1. 两个 follower 均跟上进度：appendLog 编码一次，双方共享同一份只读 Binary，不回读不重编码。
			seq.appendLog(new CountingLog(sm.encodeCount, sm.decodeCount, "rt-1"), null);
			assertEquals(1, sm.encodeCount.get(), "appendLog 仅应编码一次");
			assertEquals(0, sm.decodeCount.get());
			assertEquals(0, sm.factoryCalls.get());

			var p0 = connectors.get(0).getPending();
			var p1 = connectors.get(1).getPending();
			assertNotNull(p0);
			assertNotNull(p1);
			assertEquals(1, p0.Argument.getEntries().size());
			assertEquals(1, p1.Argument.getEntries().size());
			assertSame(p0.Argument.getEntries().get(0), p1.Argument.getEntries().get(0),
					"跟上进度的 follower 应直接共享 appendLog 刚编码的 Binary");
			var stored1 = requireNonNull(seq.readLog(1));
			assertEquals(new Binary(stored1.encode()), p0.Argument.getEntries().get(0));

			// 2. follower0 已推进到 nextIndex=2，follower1 仍落后在 nextIndex=1：
			//    再次 appendLog 写 index=2，follower0 直传 [2]，follower1 读 [1] + 直传复用 [2]。
			connectors.get(0).setPending(null);
			connectors.get(0).setNextIndex(2);
			connectors.get(1).setPending(null);
			connectors.get(1).setNextIndex(1);
			sm.resetCounters();

			seq.appendLog(new CountingLog(sm.encodeCount, sm.decodeCount, "rt-2"), null);
			assertEquals(1, sm.encodeCount.get(), "第二次 appendLog 也仅应编码一次");
			assertEquals(0, sm.decodeCount.get());
			assertEquals(0, sm.factoryCalls.get());

			var q0 = connectors.get(0).getPending();
			var q1 = connectors.get(1).getPending();
			assertNotNull(q0);
			assertNotNull(q1);
			assertEquals(1, q0.Argument.getPrevLogIndex());
			assertEquals(2, q0.Argument.getPrevLogTerm());
			assertEquals(1, q0.Argument.getEntries().size());
			assertEquals(2, q0.Argument.getLastEntryIndex());

			assertEquals(0, q1.Argument.getPrevLogIndex());
			assertEquals(0, q1.Argument.getPrevLogTerm());
			assertEquals(2, q1.Argument.getEntries().size());
			assertEquals(2, q1.Argument.getLastEntryIndex());
			assertSame(q0.Argument.getEntries().get(0), q1.Argument.getEntries().get(1),
					"落后追赶批次尾部命中本次写入时也应复用同一份直传 Binary");
			var stored2 = requireNonNull(seq.readLog(2));
			assertEquals(new Binary(stored2.encode()), q0.Argument.getEntries().get(0));
		} finally {
			raft.shutdown();
		}
	}
}
