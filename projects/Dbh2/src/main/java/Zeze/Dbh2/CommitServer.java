package Zeze.Dbh2;

import Zeze.Config;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;

/**
 * Dbh2 Commit 服务。构造时启动，可在进程内使用，也可通过 main 单独运行。
 */
public class CommitServer implements AutoCloseable {
	private final Dbh2AgentManager manager;

	public CommitServer() throws Exception {
		this(null);
	}

	CommitServer(@Nullable Config config) throws Exception {
		Task.tryInitThreadPool();
		manager = Dbh2AgentManager.newCommitServerManager(config, -1);
		try {
			manager.start();
		} catch (Throwable failure) {
			try {
				manager.stop();
			} catch (Throwable cleanupFailure) {
				failure.addSuppressed(cleanupFailure);
			}
			throw failure;
		}
	}

	@Override
	public void close() throws Exception {
		manager.stop();
	}

	public static void main(String[] args) throws Exception {
		try (var server = new CommitServer()) {
			synchronized (Thread.currentThread()) {
				Thread.currentThread().wait();
			}
		}
	}
}
