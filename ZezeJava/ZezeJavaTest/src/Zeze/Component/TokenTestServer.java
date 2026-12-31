package Zeze.Component;

import java.nio.file.Path;
import Zeze.Config;
import Zeze.Net.AcceptorConf;
import Zeze.Net.ServiceConf;
import Zeze.Services.Token;

// 调用方持有 @ResourceLock("token.rocksdb")。启动途中失败也必须恢复进程属性。
final class TokenTestServer implements AutoCloseable {
	final Token token = new Token();
	private final String previous;

	TokenTestServer(Path dir) {
		previous = System.setProperty("token.rocksdb", dir.resolve("token_db").toString());
	}

	int start() throws Exception {
		return start(new Config().loadAndParse());
	}

	int start(Config config) throws Exception {
		var listener = new AcceptorConf(0, "127.0.0.1");
		config.getServiceConfMap().computeIfAbsent("TokenServer", __ -> {
			// 与 Service.initConfig 相同，新增监听器时保留默认的握手和套接字配置。
			var service = new ServiceConf();
			service.setSocketOptions(config.getDefaultServiceConf().getSocketOptions());
			service.setHandshakeOptions(config.getDefaultServiceConf().getHandshakeOptions());
			return service;
		}).addAcceptor(listener);
		token.start(config, null, 0);
		return java.util.Objects.requireNonNull(token.getService()).getOneAcceptorAddress().getValue();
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
