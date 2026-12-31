package Zeze.Services;

import static java.util.Objects.requireNonNull;

import java.util.ArrayList;
import java.util.concurrent.Callable;
import Zeze.Builtin.ServiceManagerWithRaft.BServerState;
import Zeze.Builtin.ServiceManagerWithRaft.Edit;
import Zeze.Raft.Raft;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Services.ServiceManager.BServiceInfo;
import Zeze.Transaction.Procedure;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;

/** A real, timed-out removal remains unapplied until the follower locks are released. */
final class SmPendingLogScenario {
	private SmPendingLogScenario() {
	}

	static final String SERVICE = "SM.PendingLog.Service";
	static final long VERSION = 7;

	static BServiceInfo info(String identity) {
		return new BServiceInfo(SERVICE, identity, VERSION, "127.0.0.1", 7707);
	}

	static void add(SmRaftTestCluster.Peer peer, BServiceInfo info) throws Exception {
		var request = new Edit();
		request.Argument.getAdd().add(info);
		Assertions.assertEquals(0, peer.call(request));
	}

	/** 持住两个follower的Raft锁，使复制不能确认且选举不能越过故障窗口。 */
	static final class PendingRemoval implements AutoCloseable {
		final Raft leader;
		final long index;
		final long term;
		private final ArrayList<Raft> followers = new ArrayList<>();

		PendingRemoval(SmRaftTestCluster cluster, SmRaftTestCluster.Peer peer, BServiceInfo info) throws Exception {
			leader = cluster.nodes().stream().map(Rocks::getRaft).map(java.util.Objects::requireNonNull)
					.filter(Raft::isReadyLeader).findFirst().orElseThrow();
			try {
				for (var node : cluster.nodes()) {
					var raft = requireNonNull(node.getRaft());
					if (raft != leader) {
						raft.lock();
						followers.add(raft);
					}
				}
				term = leader.getLogSequence().getTerm();
				var remove = new Edit();
				remove.Argument.getRemove().add(info);
				Assertions.assertEquals(Procedure.RaftRetry, peer.call(remove), "多数派被阻塞时删除应超时返回RaftRetry");
				leader.lock();
				try {
					index = leader.getLogSequence().getLastIndex();
				} finally {
					leader.unlock();
				}
				assertPending();
			} catch (Throwable e) {
				close();
				throw e;
			}
		}

		void assertPending() {
			leader.lock();
			try {
				Assertions.assertFalse(leader.isLeader(), "未决超时后原 Leader 必须退位");
				Assertions.assertEquals(index, leader.getLogSequence().getUndeterminedPendingIndex());
				Assertions.assertEquals(index, leader.getLogSequence().getLastIndex(), "不得追加依赖旧基线的业务日志");
				Assertions.assertTrue(leader.getLogSequence().getLastApplied() < index, "前序删除必须仍未应用");
			} finally {
				leader.unlock();
			}
		}

		boolean awaitRemovalOutcome() throws Exception {
			var log = leader.getLogSequence();
			await(() -> !log.hasUndeterminedPendingLog() && log.getLastApplied() >= index,
					60_000, "恢复多数派后必须确定删除日志的命运");
			// 同索引同任期即原删除已提交；由更高任期覆盖则应用层需重试。
			var read = log.getClass().getDeclaredMethod("readLogHeader", long.class);
			read.setAccessible(true);
			var entry = (Zeze.Raft.RaftLog)read.invoke(log, index);
			Assertions.assertNotNull(entry);
			Assertions.assertTrue(entry.getTerm() >= term);
			return entry.getTerm() == term;
		}

		@Override
		public void close() {
			for (int i = followers.size() - 1; i >= 0; --i)
				followers.get(i).unlock();
			followers.clear();
		}
	}

	static void awaitReplicas(SmRaftTestCluster cluster, @Nullable BServiceInfo expected) throws Exception {
		var progress = new Zeze.Raft.CommitNotice();
		var nodes = cluster.nodes();
		await(() -> {
			nodes.forEach(progress::send);
			long commonIndex = -1;
			for (var node : cluster.nodes()) {
				var raft = requireNonNull(node.getRaft());
				raft.lock();
				try {
					Assertions.assertFalse(raft.isShutdown, "恢复后节点必须保持运行");
					var sequence = raft.getLogSequence();
					if (sequence.getLastApplied() != sequence.getLastIndex())
						return false;
					if (commonIndex >= 0 && commonIndex != sequence.getLastIndex())
						return false;
					commonIndex = sequence.getLastIndex();
				} finally {
					raft.unlock();
				}
			}
			return replicasContain(cluster, expected);
		}, 60_000, "三个节点必须追平日志，且版本桶与注册内容一致");
	}

	static boolean replicasContain(SmRaftTestCluster cluster, @Nullable BServiceInfo expected) throws Exception {
		for (var node : cluster.nodes()) {
			var table = requireNonNull(node.<String, BServerState>getTableTemplate("tServerState")).openTable();
			var matches = new boolean[]{expected == null};
			table.walk((name, state) -> {
				if (SERVICE.equals(name)) {
					var bucket = state.getServiceInfosVersion().get(VERSION);
					matches[0] = expected == null ? bucket == null
							: bucket != null && bucket.getServiceInfos().size() == 1
							&& bucket.getServiceInfos().get(expected.getServiceIdentity()) != null;
				}
				return true;
			});
			if (!matches[0])
				return false;
		}
		return true;
	}

	static void await(Callable<Boolean> condition, long timeoutMs, String message) throws Exception {
		long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
		while (!condition.call()) {
			Assertions.assertTrue(System.nanoTime() < deadline, message);
			Thread.sleep(50);
		}
	}
}
