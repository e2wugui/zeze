package Zeze.Dbh2;

import Zeze.Builtin.Dbh2.Commit.DummyImportBean;
import Zeze.Config;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.LeaseFence;
import Zeze.Util.DispatchModeAnnotation;
import org.rocksdb.RocksDBException;
import org.jspecify.annotations.Nullable;

/**
 * Dbh2 事务提交服务，组合本地 CommitRocks 存储与网络协议处理。
 */
public class Commit extends AbstractCommit {
	private @Nullable CommitRocks rocks;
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

	@Override
	protected long ProcessCommitRequest(Zeze.Builtin.Dbh2.Commit.Commit r) throws Exception {
		if (r.Argument.getDatas().isEmpty()) {
			r.SendResult();
			return 0;
		}
		//noinspection DataFlowIssue
		var query = rocks.getManager().commitServiceAcceptor();
		// 串行完成 decide 与 deliver 后再应答，使正常提交返回即可读；deliver 失败仍应答 0，由 redoTimer 兜底重发
		final CommitRocks.CommitDecision decision;
		try {
			decision = rocks.commitDecide(query.getKey(), query.getValue(), r.Argument);
		} catch (LeaseFence.FenceRejectedException ex) {
			return errorCode(eFenceRejected);
		} catch (CommitRocks.PreCommitConflictException ex) {
			return errorCode(ePreCommitConflict);
		}
		rocks.commitDeliver(decision);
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
		//noinspection DataFlowIssue
		var state = rocks.query(r.Argument.getTid());
		if (null == state)
			r.Result.setState(Commit.eCommitNotExist);
		else
			r.Result = state;
		r.SendResult();
		return 0;
	}
}
