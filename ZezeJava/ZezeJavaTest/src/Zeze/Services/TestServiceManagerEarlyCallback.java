package Zeze.Services;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Services.HandshakeClient;
import Zeze.Services.ServiceManager.AllocateId;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import harness.Fast;

/**
 * ServiceManagerServer曾在端口监听上线之后才发布回调依赖字段
 * （server/autoKeyTable等）——newServerSocket内部bind+OP_ACCEPT即上线（selector线程
 * 全局已运行），早到的连接在未认证TCP端口上Direct派发processAllocateId即读到
 * 未发布字段（数据竞争/NPE窗口）。修复后字段赋值先于newServerSocket。
 * <p>
 * 通过额外 Connector 的启动回调，在监听已开放但构造器尚未返回时完成真实分配，构造完成后再分配一次。
 */
@Fast
public class TestServiceManagerEarlyCallback {
	// 固定端口契约见TestTakeoverIdentifySuspect；26115避开26110-26114（SM同端口绑TCP+UDP）。
	private static final int PORT = 26115;

	private @Nullable ServiceManagerServer sm;
	private @Nullable Client client;

	@BeforeEach
	public void setUp() throws Exception {
		Task.tryInitThreadPool();
		client = new Client("sm-early.client");
		client.start();
	}

	@AfterEach
	public void tearDown() throws Exception {
		try {
			if (client != null)
				client.stop();
		} finally {
			if (sm != null)
				sm.close();
		}
	}

	private static final class Client extends HandshakeClient {
		Client(String name) {
			super(name, new Zeze.Config());
			AddFactoryHandle(AllocateId.TypeId_, new ProtocolFactoryHandle<>(
					AllocateId::new, null, TransactionLevel.None, DispatchMode.Direct));
		}
	}

	private static long allocate(AsyncSocket socket) {
		var rpc = new AllocateId();
		rpc.Argument.setName("smEarly");
		rpc.Argument.setCount(1);
		Assertions.assertTrue(rpc.SendForWait(socket, 5_000).await(5_000));
		Assertions.assertFalse(rpc.isTimeout());
		Assertions.assertEquals(0, rpc.getResultCode());
		Assertions.assertEquals(1, rpc.Result.getCount());
		Assertions.assertTrue(rpc.Result.getStartId() >= 1);
		return rpc.Result.getStartId();
	}

	@Test
	@Timeout(60)
	public void testFieldsPublishedBeforeListener(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
		var config = SmTestConfig.withDbHome(dir);
		var service = new Zeze.Net.ServiceConf();
		config.getServiceConfMap().put("Zeze.Services.ServiceManager", service);
		var early = new java.util.concurrent.atomic.AtomicLong();
		var constructing = new AtomicBoolean(true);
		// 构造器在 TCP bind 后同步调用 localServer.start()。用测试连接器在该调用返回前完成请求。
		service.addConnector(new Connector("127.0.0.1", PORT, false) {
			@Override
			public void start() {
				try {
					var id = allocate(connectOnce());
					Assertions.assertTrue(constructing.get());
					early.set(id);
				} catch (Exception e) {
					throw new AssertionError("构造期分配失败", e);
				}
			}
		});
		sm = new ServiceManagerServer(null, PORT, config);
		constructing.set(false);
		Assertions.assertTrue(early.get() > 0, "构造窗口未执行");
		var socket = requireNonNull(requireNonNull(client).GetSocket());
		Assertions.assertTrue(allocate(socket) > early.get(), "构造完成后同连接必须继续分配");
	}

	/** 对齐TestAllocateIdValidation的有界重试连接（addConnector后须start驱动建连）。 */
	private AsyncSocket connectOnce() throws Exception {
		for (int attempt = 1; ; ++attempt) {
			var connector = new Connector("127.0.0.1", PORT, false);
			requireNonNull(client).getConfig().addConnector(connector);
			client.start();
			try {
				return connector.WaitReady();
			} catch (Exception e) {
				if (!(e instanceof java.util.concurrent.TimeoutException) || attempt >= 6)
					throw e;
				client.getConfig().removeConnector(connector);
				connector.stop();
				//noinspection BusyWait
				Thread.sleep(200);
			}
		}
	}
}
