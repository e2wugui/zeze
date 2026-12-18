package Zeze.Services;

import org.jspecify.annotations.Nullable;

import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import Zeze.Services.GlobalCacheManagerAsyncServer;
import Zeze.Services.GlobalCacheManagerServer;
import Zeze.Util.Task;

/**
 * FND13 svc-01：GCM 同步/异步版 start() 在 newServerSocket 失败后 open 残留 true，
 * 调用方按"启动失败→重试"模式再调 start() 被幂等早退静默吞掉（假成功），服务永不监听。
 * 修复后失败路径复位 open，重试语义正确。
 * <p>
 * 构造性场景：非法端口（70000，InetSocketAddress 构造即抛 IllegalArgumentException，跨平台确定性，
 * 规避 Windows 双方 setReuseAddress 下端口占用可能不失败的歧义）触发启动段失败 →
 * 断言 open 复位 false（修复前残留 true，本用例红）；再以合法端口重试 start() →
 * 必须真正建立监听（修复前静默空转，serverSocket 恒 null）。
 */
@Fast
public class TestGcmStartFailureResetsOpen {

	@Test
	public final void testSyncStartFailureThenRetryListens() throws Exception {
		Task.tryInitThreadPool();
		var ctor = GlobalCacheManagerServer.class.getDeclaredConstructor(); // 单例类，私有构造
		ctor.setAccessible(true);
		var gcm = ctor.newInstance();
		Assertions.assertThrows(RuntimeException.class, () -> gcm.start(null, 70000, null));
		Assertions.assertFalse(openOf(gcm), "启动失败后open必须复位false（残留true使重试start幂等早退假成功）");
		try {
			gcm.start(null, 0, null);
			assertListening(gcm);
		} finally {
			gcm.stop();
		}
	}

	@Test
	public final void testAsyncStartFailureThenRetryListens() throws Exception {
		Task.tryInitThreadPool();
		var gcm = new GlobalCacheManagerAsyncServer();
		Assertions.assertThrows(RuntimeException.class, () -> gcm.start(null, 70000, null));
		Assertions.assertFalse(openOf(gcm), "启动失败后open必须复位false（残留true使重试start幂等早退假成功）");
		try {
			gcm.start(null, 0, null);
			assertListening(gcm);
		} finally {
			gcm.stop();
		}
	}

	/**
	 * R1-I01（svc-01的fix-the-fix）：失败路径必须拆除部分态。TcpSocket构造在bind前已对server
	 * 懒启动keepCheckTimer（KeepCheckPeriod>0时），只复位open会使后续stop()在!open早退失去
	 * server.stop()拆除路径，重试start替换server字段后旧Service的周期任务永久泄漏。
	 * 断言失败后server的keepCheckTimer已被取消置null（修复前非null，本用例红）。
	 */
	@Test
	public final void testStartFailureStopsKeepCheckTimer() throws Exception {
		Task.tryInitThreadPool();
		var config = new Zeze.Config();
		// ServerService未名单时回退复制defaultServiceConf的HandshakeOptions（Service.java:179）：
		// period=1启用TcpSocket构造内的懒启动。
		config.getDefaultServiceConf().getHandshakeOptions().setKeepCheckPeriod(1);
		var gcm = new GlobalCacheManagerAsyncServer();
		var loopback = java.net.InetAddress.getByName("127.0.0.1");
		try (var occupied = new java.net.ServerSocket(0, 1, loopback)) {
			var error = Assertions.assertThrows(Exception.class, () -> gcm.start(loopback, occupied.getLocalPort(), config));
			Throwable cause = error;
			while (cause.getCause() != null)
				cause = cause.getCause();
			Assertions.assertInstanceOf(java.net.BindException.class, cause);
			Assertions.assertNotNull(serverOf(gcm));
			Assertions.assertNull(keepCheckTimerOf(serverOf(gcm)), "失败server的keepCheckTimer必须被拆除取消");
		} finally {
			gcm.stop();
		}
	}

	private static void assertListening(Object gcm) throws Exception {
		var socket = (Zeze.Net.TcpSocket)serverSocketOf(gcm);
		Assertions.assertNotNull(socket);
		var local = java.util.Objects.requireNonNull(socket.getLocalInet());
		try (var client = new java.net.Socket()) {
			client.connect(new java.net.InetSocketAddress("127.0.0.1", local.getPort()), 5000);
			Assertions.assertTrue(client.isConnected());
		}
	}

	private static Object serverOf(GlobalCacheManagerAsyncServer gcm) throws Exception {
		var field = GlobalCacheManagerAsyncServer.class.getDeclaredField("server");
		field.setAccessible(true);
		return field.get(gcm);
	}

	private static @Nullable Object keepCheckTimerOf(Object service) throws Exception {
		var field = Zeze.Net.Service.class.getDeclaredField("keepCheckTimer");
		field.setAccessible(true);
		return field.get(service);
	}

	private static boolean openOf(Object gcm) throws Exception {
		var field = gcm.getClass().getDeclaredField("open");
		field.setAccessible(true);
		return field.getBoolean(gcm);
	}

	private static Object serverSocketOf(Object gcm) throws Exception {
		var field = gcm.getClass().getDeclaredField("serverSocket");
		field.setAccessible(true);
		return field.get(gcm);
	}
}
