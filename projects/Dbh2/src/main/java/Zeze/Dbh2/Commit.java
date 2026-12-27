package Zeze.Dbh2;

import Zeze.Builtin.Dbh2.Commit.DummyImportBean;
import Zeze.Config;
import Zeze.Net.TcpSocket;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.LeaseFence;
import Zeze.Util.DispatchModeAnnotation;
import Zeze.Util.KVNotNull;
import org.rocksdb.RocksDBException;
import org.jspecify.annotations.Nullable;

/**
 * Dbh2 事务提交服务，组合本地 CommitRocks 存储与网络协议处理。
 */
public class Commit extends AbstractCommit {
	private volatile @Nullable CommitRocks rocks;
	private final CommitService service;

	public Commit(Dbh2AgentManager manager, Config config) throws RocksDBException {
		rocks = new CommitRocks(manager, config.getServerId());
		service = new CommitService(config);
		RegisterProtocols(service);
	}

	public void start() throws Exception {
		//noinspection DataFlowIssue
		rocks.start();
		service.start(); // 网络后启动。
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
		return KVNotNull.create(ip[0], port[0]);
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
			return errorCode(ePreCommitConflict);
		}
		localRocks.commitDeliver(decision);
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
