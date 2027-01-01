package Zeze.Arch;

import java.io.OutputStream;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import Zeze.Config;
import Zeze.Transaction.Procedure;
import demo.SimpleApp;
import org.junit.jupiter.api.Test;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

/** 使用集成环境的 SM 自注册回投和 GlobalCoordinator，在模块启动期间关闭一个真实的直连探测连接。 */
public class TestProviderStartupDiscovery {
	private static final int SERVER_ID = 92;

	@Test
	void selfDiscoveryAndSocketCloseCanFinishDuringStartLast() throws Exception {
		// RocksDb 会禁用 GlobalCoordinator，该后端下保留集成环境的原始共享库配置。
		var app = new SimpleApp(SERVER_ID, 0, 20000, new Config.DbType[]{Config.DbType.RocksDb}) {
			final CountDownLatch selfReady = new CountDownLatch(1);

			@Override
			protected void beforeStartLast() {
				requireNonNull(getProviderApp().providerDirectService)
						.waitDirectServerReady(SERVER_ID, selfReady::countDown);
			}

			@Override
			protected void onProviderReady() throws Exception {
				var provider = getProviderApp();
				var direct = requireNonNull(provider.providerDirectService);
				assertTrue(provider.isStartLast());
				assertFalse(provider.isOnlineReady());
				assertNotNull(getZeze().getGlobalAgent());
				try (var probe = new Socket("127.0.0.1", provider.directPort)) {
					probe.setSoTimeout(5000);
					var input = probe.getInputStream();
					assertNotEquals(-1, input.read(), "等待直连服务发出握手包");
					// 回投先在 PDS 锁内发布本机会话，再取 ProviderApp 锁读取模块，最后通知 ready。
					var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
					while (direct.providerByServerId.get(SERVER_ID) == null && System.nanoTime() < deadline)
						Thread.sleep(10);
					assertNotNull(direct.providerByServerId.get(SERVER_ID), "未收到 SM 自注册回投");
					probe.shutdownOutput();
					// 服务端 OnSocketClose 返回后才会关闭 channel。限定等 EOF 的时间，避免卡死测试进程。
					input.transferTo(OutputStream.nullOutputStream());
				}
				assertTrue(selfReady.await(5, TimeUnit.SECONDS), "本机直连就绪不应依赖 StartLast 返回");
				assertEquals(Procedure.Success, getZeze().newProcedure(() -> {
					getZeze().getTimer().getTimerIndex("provider-startup-discovery");
					return Procedure.Success;
				}, "ProviderStartupDiscovery").call());
			}
		};
		try {
			app.start();
			assertTrue(app.getProviderApp().isOnlineReady());
		} finally {
			app.stop();
		}
	}
}
