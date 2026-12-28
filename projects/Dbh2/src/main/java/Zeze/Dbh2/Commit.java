package Zeze.Dbh2;

import java.net.InetAddress;
import Zeze.Builtin.Dbh2.Commit.DummyImportBean;
import Zeze.Config;
import Zeze.Net.TcpSocket;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.LeaseFence;
import Zeze.Util.DispatchModeAnnotation;
import Zeze.Util.KVNotNull;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.rocksdb.RocksDBException;
import org.jspecify.annotations.Nullable;

/**
 * Dbh2 事务提交服务，组合本地 CommitRocks 存储与网络协议处理。
 */
public class Commit extends AbstractCommit {
	private static final Logger logger = LogManager.getLogger(Commit.class);
	private volatile @Nullable CommitRocks rocks;
	private final CommitService service;

	public Commit(Dbh2AgentManager manager, Config config) throws RocksDBException {
		rocks = new CommitRocks(manager, config.getServerId());
		service = new CommitService(config);
		RegisterProtocols(service);
	}

	public void start() throws Exception {
		// 先启动 CommitService 网络监听（立即可响应桶的 Query 查询），再异步调度 CommitRocks 历史提交点重做
		service.start();
		//noinspection DataFlowIssue
		rocks.start();
	}

	public void stop() throws Exception {
		lock();
		try {
			service.stop(); // 网络先关闭。否则请求过来访问rocks会导致jvm-crash。
			if (null != rocks) {
				rocks.close();
				rocks = null;
			}
		} finally {
			unlock();
		}
	}

	public @Nullable CommitRocks getRocks() {
		return rocks;
	}

	public CommitService getService() {
		return service;
	}

	/** 从本实例持有的 CommitService 监听配置解析实际绑定的 IP 与端口（不经 Dbh2AgentManager.commit 避免停机竞态 NPE）。 */
	public KVNotNull<String, Integer> commitServiceAcceptor() {
		var ip = new String[1];
		var port = new int[1];
		service.getConfig().forEachAcceptor2((a) -> {
			ip[0] = a.getIp();
			// Port=0 自动分配时回读活 socket 的实际绑定端口
			var local = a.getSocket() instanceof TcpSocket tcp ? tcp.getLocalInet() : null;
			port[0] = local != null ? local.getPort() : a.getPort();
			return false;
		});
		if (ip[0] == null || port[0] == 0)
			throw new RuntimeException("Commit Query Acceptor Not Set.");
		var advertisedIp = resolveAdvertisedIp(ip[0]);
		return KVNotNull.create(advertisedIp, port[0]);
	}

	private static String resolveAdvertisedIp(String ip) {
		if (ip.isEmpty() || "0.0.0.0".equals(ip) || "::".equals(ip) || "::0".equals(ip) || "0:0:0:0:0:0:0:0".equals(ip)) {
			try {
				var resolved = InetAddress.getLocalHost().getHostAddress();
				logger.warn("Commit query acceptor bound to wildcard '{}'; advertising '{}' instead. "
						+ "Configure an explicit reachable Acceptor IP in production.", ip, resolved);
				return resolved;
			} catch (Exception ex) {
				logger.warn("Commit query acceptor wildcard '{}' resolve failed, fallback to 127.0.0.1", ip, ex);
				return "127.0.0.1";
			}
		}
		return ip;
	}

	@Override
	protected long ProcessCommitRequest(Zeze.Builtin.Dbh2.Commit.Commit r) throws Exception {
		if (r.Argument.getDatas().isEmpty()) {
			r.SendResult();
			return 0;
		}
		var localRocks = rocks;
		if (localRocks == null)
			throw new IllegalStateException("Dbh2 CommitRocks stopped.");
		var query = commitServiceAcceptor();
		// 串行完成 decide 与 deliver 后再应答 0，确保写后读线性一致；deliver 失败抛非 0 不确定错并调度快速 redo
		final CommitRocks.CommitDecision decision;
		try {
			decision = localRocks.commitDecide(query.getKey(), query.getValue(), r.Argument);
		} catch (LeaseFence.FenceRejectedException ex) {
			return errorCode(eFenceRejected);
		} catch (CommitRocks.PreCommitConflictException ex) {
			if (!ex.getStaleTables().isEmpty())
				r.Result.getStaleTables().addAll(ex.getStaleTables());
			r.setResultCode(errorCode(ePreCommitConflict));
			r.SendResult();
			return 0;
		}
		localRocks.commitDeliver(decision);
		if (!decision.staleTables.isEmpty())
			r.Result.getStaleTables().addAll(decision.staleTables);
		r.SendResult();
		return 0;
	}

	@Override
	protected long ProcessDummyImportBean(DummyImportBean p) {
		return 0;
	}

	@DispatchModeAnnotation(mode = DispatchMode.Critical)
	@Override
	protected long ProcessQueryRequest(Zeze.Builtin.Dbh2.Commit.Query r) throws Exception {
		var localRocks = rocks;
		if (localRocks == null)
			throw new IllegalStateException("Dbh2 CommitRocks stopped.");
		var state = localRocks.query(r.Argument.getTid());
		if (null == state)
			r.Result.setState(Commit.eCommitNotExist);
		else
			r.Result = state;
		r.SendResult();
		return 0;
	}
}
