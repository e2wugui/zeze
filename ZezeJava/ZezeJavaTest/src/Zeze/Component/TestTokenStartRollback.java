package Zeze.Component;

import java.net.ServerSocket;
import java.nio.file.Path;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import Zeze.Services.Token;
import Zeze.Util.Task;
import harness.Fast;

/**
 * FND4-69：Token.start 半途失败（端口占用等）时service字段残留，重入检查把
 * "未运行的服务"当已启动直接返回——二次start假成功，服务永不监听、清理任务未注册。
 * 修复为全有或全无：失败清空已建状态，二次start真实重启。
 */
@Fast
@ResourceLock("token.rocksdb") // Token经全局System property定位DB目录，与同族测试并行互相覆盖路径
public class TestTokenStartRollback {

	@Test
	public void testStartFailureThenRestart(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		try (var server = new TokenTestServer(tempDir)) {
			var token = server.token;
			int port;
			try (var blocker = new ServerSocket(0)) {
				port = blocker.getLocalPort();
				Assertions.assertThrows(Exception.class, () -> token.start(new Zeze.Config(), "127.0.0.1", port),
						"端口占用下首次start应抛异常");
			}
			Assertions.assertNull(token.getService(), "失败后service必须清空，否则二次start假成功");

			// 端口释放后二次start：必须真实启动（监听+清理任务注册）
			token.start(new Zeze.Config(), "127.0.0.1", port);
			Assertions.assertNotNull(token.getService(), "二次start真实启动");

			// 二次start真实启动的守护注册证据：两个周期守护必须非关门态
			var mapDaemonField = Token.class.getDeclaredField("cleanTokenMapDaemon");
			mapDaemonField.setAccessible(true);
			Assertions.assertFalse(((Zeze.Util.DaemonTimer)mapDaemonField.get(token)).isShutdown(),
					"cleanTokenMap守护必须已启动（修复前为null）");
			var tableDaemonField = Token.class.getDeclaredField("cleanTokenMapTableDaemon");
			tableDaemonField.setAccessible(true);
			Assertions.assertFalse(((Zeze.Util.DaemonTimer)tableDaemonField.get(token)).isShutdown(),
					"cleanTokenMapTable守护必须已启动");

			// 端口可连接=真实监听
			try (var sock = new java.net.Socket("127.0.0.1", port)) {
				Assertions.assertTrue(sock.isConnected());
			}
		}
	}
}
