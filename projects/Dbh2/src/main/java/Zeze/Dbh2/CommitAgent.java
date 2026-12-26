package Zeze.Dbh2;

import java.util.Objects;

import java.util.concurrent.ConcurrentHashMap;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.Commit.BTransactionState;
import Zeze.Builtin.Dbh2.Commit.Commit;
import Zeze.Builtin.Dbh2.Commit.Query;
import Zeze.Config;
import Zeze.IModule;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Transaction.LeaseFence;
import Zeze.Util.OutObject;

/**
 * Dbh2 客户端访问 Commit 服务的代理，提供事务状态查询与提交。
 */
public class CommitAgent extends AbstractCommitAgent {
	public static final String eServiceName = "Zeze.Dbh2.CommitAgent";

	private final ConcurrentHashMap<String, Connector> agents = new ConcurrentHashMap<>();

	public static class Service extends Zeze.Net.Service {
		public Service(Config config) {
			super(eServiceName, config);
		}
	}

	private final Service service;

	private AsyncSocket connect(String host, int port) {
		var name = host + "_" + port;
		var connector = agents.computeIfAbsent(name, __ -> {
			var out = new OutObject<Connector>();
			if (service.getConfig().tryGetOrAddConnector(host, port, true, out)) {
				try {
					//noinspection DataFlowIssue
					out.value.start();
				} catch (Exception e) {
					throw new RuntimeException(e);
				}
			}
			return Objects.requireNonNull(out.value);
		});
		return connector.GetReadySocket();
	}

	public CommitAgent() {
		service = new Service(new Config());
		RegisterProtocols(service);
	}

	public void startAndWaitConnectionReady() throws Exception {
		service.start();
		service.getConfig().forEachConnector(Connector::WaitReady);
	}

	public void stop() throws Exception {
		service.stop();
	}

	public BTransactionState.Data query(String host, int port, long tid, int rpcTimeout) {
		var r = new Query();
		r.Argument.setTid(tid);
		r.SendForWait(connect(host, port), rpcTimeout).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("query state error=" + IModule.getErrorCode(r.getResultCode()));
		return r.Result;
	}

	public void commit(String host, int port, BPrepareBatches.Data batches, int rpcTimeout) {
		var r = new Commit();
		r.Argument = batches;
		r.SendForWait(connect(host, port), rpcTimeout).await();
		if (r.getResultCode() == errorCode(eFenceRejected))
			throw new LeaseFence.FenceRejectedException(0L, -1, 0L, "dbh2 commit server rejected lease fence");
		if (r.getResultCode() == errorCode(ePreCommitConflict))
			throw new CommitRocks.PreCommitConflictException(new RuntimeException("dbh2 commit server pre-commit conflict"));
		if (r.getResultCode() != 0)
			throw new RuntimeException("commit error=" + IModule.getErrorCode(r.getResultCode()));
	}
}
