package Zeze.Dbh2;

import Zeze.Util.Task;

/**
 * Dbh2 Commit 服务进程入口。
 */
public class CommitServer {
	public static void main(String[] args) throws Exception {
		Task.tryInitThreadPool();
		var dbh2AgentManager = new Dbh2AgentManager(null);
		dbh2AgentManager.start();
		synchronized (Thread.currentThread()) {
			Thread.currentThread().wait();
		}
	}
}
