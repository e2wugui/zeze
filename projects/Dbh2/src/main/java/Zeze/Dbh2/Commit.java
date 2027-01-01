package Zeze.Dbh2;

import java.net.InetAddress;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Builtin.Dbh2.Commit.DummyImportBean;
import Zeze.Builtin.Dbh2.Commit.Resolve;
import Zeze.Config;
import Zeze.Net.TcpSocket;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.LeaseFence;
import Zeze.Util.DispatchModeAnnotation;
import Zeze.Util.KVNotNull;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.rocksdb.RocksDBException;

/**
 * Dbh2 事务提交服务：组合本地 {@link CommitRocks} 与 {@link CommitService}，处理 Commit 与原子 Resolve RPC。
 */
public class Commit extends AbstractCommit {
	private final ReentrantLock stopLock = new ReentrantLock();

	private static final Logger logger = LogManager.getLogger(Commit.class);
	private volatile @Nullable CommitRocks rocks;
	private volatile boolean draining;
	private final AtomicInteger activeCommits = new AtomicInteger();
	private volatile @Nullable KVNotNull<String, Integer> cachedAcceptor;
	private final CommitService service;

	public Commit(CommitRocks.CoordinatorHost host, Config config) throws RocksDBException {
		rocks = new CommitRocks(host, config.getServerId());
		service = new CommitService(config);
		RegisterProtocols(service);
	}

	public void start() throws Exception {
		// 先启动监听响应桶侧 Resolve，缓存已解析端点，再异步启动历史提交点重做
		service.start();
		cachedAcceptor = resolveAcceptor();
		//noinspection DataFlowIssue
		rocks.start();
	}

	public void stop() throws Exception {
		// 先置 draining=true 令在途刚入站的新请求直接返回 eServerDraining 以便客户端无感 failover，
		// 且待 service.stop() 后再清空 cachedAcceptor 避免停机窗口抛非预期异常
		draining = true;
		stopLock.lock();
		try {
			service.stop();
			cachedAcceptor = null;
			if (null != rocks) {
				rocks.close();
				rocks = null;
			}
		} finally {
			stopLock.unlock();
		}
	}

	public boolean isDraining() {
		return draining;
	}

	public void beginDrain() {
		draining = true;
	}

	public int getActiveCommitCount() {
		return activeCommits.get();
	}

	public @Nullable CommitRocks getRocks() {
		return rocks;
	}

	public CommitService getService() {
		return service;
	}

	public KVNotNull<String, Integer> commitServiceAcceptor() {
		var cached = cachedAcceptor;
		return cached != null ? cached : resolveAcceptor();
	}

	private KVNotNull<String, Integer> resolveAcceptor() {
		var ip = new String[1];
		var port = new int[1];
		service.forEachAcceptor2((a) -> {
			ip[0] = a.getIp();
			var local = a.getSocket() instanceof TcpSocket tcp ? tcp.getLocalInet() : null;
			port[0] = local != null ? local.getPort() : a.getPort();
			return false;
		});
		if (ip[0] == null || port[0] == 0)
			throw new RuntimeException("Commit Query Acceptor Not Set.");
		return KVNotNull.create(resolveAdvertisedIp(ip[0]), port[0]);
	}

	private static String resolveAdvertisedIp(String ip) {
		if (ip.isEmpty() || "0.0.0.0".equals(ip) || "::".equals(ip) || "::0".equals(ip) || "0:0:0:0:0:0:0:0".equals(ip)) {
			try {
				var resolved = InetAddress.getLocalHost().getHostAddress();
				logger.warn("Commit acceptor bound to wildcard '{}'; advertising '{}'. Configure an explicit IP in production.",
						ip, resolved);
				return resolved;
			} catch (Exception ex) {
				logger.warn("Commit acceptor wildcard '{}' resolve failed, fallback to 127.0.0.1", ip, ex);
				return "127.0.0.1";
			}
		}
		return ip;
	}

	@Override
	protected long ProcessCommitRequest(Zeze.Builtin.Dbh2.Commit.Commit r) throws Exception {
		// 先递增在途计数再检查 draining（与 beginDrain 的 draining=true -> 读 activeCommits 形成严格内存栅栏），
		// 杜绝请求卡在 nextTransactionId 尚未进入 inFlightTids 时 drain() 误判排空完成
		activeCommits.incrementAndGet();
		try {
			if (draining)
				return errorCode(eServerDraining);
			if (r.Argument.getDatas().isEmpty()) {
				r.SendResult();
				return 0;
			}
			var localRocks = rocks;
			if (localRocks == null)
				throw new IllegalStateException("Dbh2 CommitRocks stopped.");
			var query = commitServiceAcceptor();
			final CommitRocks.CommitDecision decision;
			try {
				decision = localRocks.commitDecide(query.getKey(), query.getValue(), r.Argument);
			} catch (LeaseFence.FenceRejectedException ex) {
				return errorCode(eFenceRejected);
			} catch (CommitRocks.EpochMismatchException ex) {
				return errorCode(eEpochMismatch);
			} catch (CommitRocks.BucketMigratingException ex) {
				return errorCode(eBucketMigrating);
			} catch (CommitRocks.PreCommitConflictException ex) {
				return errorCode(ePreCommitConflict);
			}
			localRocks.commitDeliver(decision);
			r.SendResult();
			return 0;
		} finally {
			activeCommits.decrementAndGet();
		}
	}

	@Override
	protected long ProcessDummyImportBean(DummyImportBean p) {
		return 0;
	}

	@DispatchModeAnnotation(mode = DispatchMode.Critical)
	@Override
	protected long ProcessResolveRequest(Resolve r) throws Exception {
		var localRocks = rocks;
		if (localRocks == null)
			throw new IllegalStateException("Dbh2 CommitRocks stopped.");
		r.Result.setDecision(localRocks.resolve(r.Argument.getTid()));
		r.SendResult();
		return 0;
	}
}
