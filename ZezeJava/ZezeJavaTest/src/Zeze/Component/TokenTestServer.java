package Zeze.Component;

import java.nio.file.Path;
import Zeze.Config;
import Zeze.Net.Acceptor;
import Zeze.Net.ServiceConf;
import Zeze.Net.TcpSocket;
import Zeze.Services.Token;

// 调用方持有 @ResourceLock("token.rocksdb")。启动途中失败也必须恢复进程属性。
final class TokenTestServer implements AutoCloseable {
	final Token token = new Token();
	private final String previous;

	TokenTestServer(Path dir) {
		previous = System.setProperty("token.rocksdb", dir.resolve("token_db").toString());
	}

	int start(Config config) throws Exception {
		var listener = new Acceptor(0, "127.0.0.1");
		config.getServiceConfMap().computeIfAbsent("TokenServer", __ -> new ServiceConf()).addAcceptor(listener);
		token.start(config, null, 0);
		return ((TcpSocket)listener.getSocket()).getLocalInet().getPort();
	}

	@Override
	public void close() throws Exception {
		try {
			try {
				token.stop();
			} finally {
				token.closeDb();
			}
		} finally {
			if (previous == null)
				System.clearProperty("token.rocksdb");
			else
				System.setProperty("token.rocksdb", previous);
		}
	}
}
