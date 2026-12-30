package Zeze.Dbh2;

import Zeze.Config;
import Zeze.Net.AsyncSocket;
import org.jspecify.annotations.Nullable;

/**
 * Dbh2 Commit 服务的网络服务封装。
 */
public class CommitService extends Zeze.Net.Service {
	static final int MIN_COMMIT_BUFFER_SIZE = 100 * 1024 * 1024;

	public CommitService(Config config) {
		super("Zeze.Dbh2.Commit", config);
		enableNoDelayByDefault(config);
		setNoProcedure(true);
		var socketOptions = getConfig().getSocketOptions();
		if (socketOptions.getInputBufferMaxProtocolSize() < MIN_COMMIT_BUFFER_SIZE)
			socketOptions.setInputBufferMaxProtocolSize(MIN_COMMIT_BUFFER_SIZE);
		if (socketOptions.getOutputBufferMaxSize() < MIN_COMMIT_BUFFER_SIZE)
			socketOptions.setOutputBufferMaxSize(MIN_COMMIT_BUFFER_SIZE);
	}

	@Override
	public void OnSocketClose(AsyncSocket so, @Nullable Throwable e) throws Exception {
		super.OnSocketClose(so, e);
	}
}
