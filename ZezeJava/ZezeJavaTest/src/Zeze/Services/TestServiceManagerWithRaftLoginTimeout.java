package Zeze.Services;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import Zeze.Config;
import Zeze.Services.ServiceManagerAgentWithRaft;
import Zeze.Services.ServiceManager.BSubscribeInfo;
import Zeze.Util.Task;
import harness.Fast;
import harness.Regression;

/**
 * S1-4：SM-raft Agent waitLoginReady 的 login 超时必须是活超时。
 * <p>
 * await(remaining) 超时仅返回 false 不设置结果；旧实现超时后仍调用 get()，
 * 未完成的 TaskCompletionSource 上 get() 无限期 park，deadline 检查不可达——
 * SM raft 集群不可达（分区/全宕/配置错）时，subscribeService/editService/waitReady
 * 永久阻塞而非在 LoginTimeout 后抛 IllegalStateException("login timeout.")。
 * <p>
 * 只构造 agent 不 start()：不建立任何连接，raftOnSetLeader 永不触发，
 * loginFuture 永不完成，纯本地复现。外层用限时 get 防测试悬挂。
 */
@Fast
public class TestServiceManagerWithRaftLoginTimeout {
	// 端口仅用于构造RaftConfig，未start不监听不连接，选独立区间避免干扰。
	private static final String raftXmlString = """
			<?xml version="1.0" encoding="utf-8"?>
			<raft Name="s1_4_sm_login_timeout">
				<node Host="127.0.0.1" Port="19601"/>
				<node Host="127.0.0.1" Port="19602"/>
			</raft>
			""";
	private static @Nullable Path raftXmlFile;
	private static @Nullable ExecutorService workers;

	@BeforeAll
	public static void setUp() throws Exception {
		Task.tryInitThreadPool();
		raftXmlFile = Files.createTempFile("s1_4_sm_raft", ".xml");
		Files.writeString(raftXmlFile, raftXmlString);
		workers = Executors.newCachedThreadPool();
	}

	@AfterAll
	public static void tearDown() throws Exception {
		requireNonNull(workers).shutdownNow();
		Files.deleteIfExists(requireNonNull(raftXmlFile));
	}

	@Test
	void applicationSessionNameDoesNotChangeSharedConfig() throws Exception {
		var config = Config.load();
		config.setServiceManager("raft");
		var sm = requireNonNull(config.getServiceManagerConf());
		sm.setRaftXml(requireNonNull(raftXmlFile).toString());
		sm.setSessionName("");
		try (var first = requireNonNull(Zeze.Application.createServiceManager(config, "first"));
			 var second = requireNonNull(Zeze.Application.createServiceManager(config, "second"))) {
			Assertions.assertEquals("", sm.getSessionName());
			Assertions.assertNotSame(first, second);
		}
	}

	private static ServiceManagerAgentWithRaft newAgent(long loginTimeout) throws Exception {
		var config = Config.load();
		requireNonNull(config.getServiceManagerConf()).setRaftXml(requireNonNull(raftXmlFile).toString());
		config.getServiceManagerConf().setSessionName("UnitTest.S1_4.LoginTimeout");
		config.getServiceManagerConf().setLoginTimeout(loginTimeout);
		return new ServiceManagerAgentWithRaft(config);
	}

	private static Future<@Nullable Throwable> subscribeInWorker(ServiceManagerAgentWithRaft agent) {
		return requireNonNull(workers).submit(() -> {
			try {
				agent.subscribeService(new BSubscribeInfo("UnitTest.S1_4.Svc"));
				return null;
			} catch (Throwable e) {
				return e;
			}
		});
	}

	private static Object awaitLoginWaiter(ServiceManagerAgentWithRaft agent) throws Exception {
		var field = ServiceManagerAgentWithRaft.class.getDeclaredField("loginFuture");
		field.setAccessible(true);
		var future = requireNonNull(field.get(agent));
		var head = Zeze.Util.TaskCompletionSource.class.getDeclaredField("waitHead");
		head.setAccessible(true);
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
		while (head.get(future) == null) {
			Assertions.assertTrue(System.nanoTime() < deadline, "未进入登录等待");
			Thread.sleep(1);
		}
		return future;
	}

	@Test
	@Timeout(60)
	public void testLoginTimeoutMustThrowNotHang() throws Exception {
		var agent = newAgent(1000);
		try {
			long begin = System.nanoTime();
			var f = subscribeInWorker(agent);
			try {
				// begin从submit起算：deadline锚定在worker进入等待（≈submit+ε），脚手架耗时
				// （submit到get之间的调度）不影响elapsed与deadline的相对关系——负载把这段
				// 拖过deadline时，get后起算会elapsed≈0误判"提前失败"。
				// 修复前这里永久park，get超时后f.cancel(true)中断线程才勉强返回——
				// 断言ex非空即失败。修复后约1s返回IllegalStateException。
				var ex = f.get(30, TimeUnit.SECONDS);
				long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
				Assertions.assertNotNull(ex, "subscribeService must fail when SM raft unreachable");
				Assertions.assertInstanceOf(IllegalStateException.class, ex, "expect login timeout, but: " + ex);
				Assertions.assertTrue(requireNonNull(ex.getMessage()).contains("login timeout"), ex::toString);
				Assertions.assertTrue(elapsed >= 900, "must not fail before loginTimeout, elapsed=" + elapsed);
				// 防挂起护栏（非精确时序）：负载下唤醒/调度延迟可远超1s，放宽到25s，
				// 真挂起由get(30s)与@Timeout(60)双兜底。
				Assertions.assertTrue(elapsed < 25_000, "must fail near loginTimeout(1s), elapsed=" + elapsed);
			} finally {
				f.cancel(true);
			}
		} finally {
			agent.close();
		}
	}

	@Regression
	@Test
	@Timeout(60)
	public void testReplacedFutureKeepWaitingUntilDeadline() throws Exception {
		var agent = newAgent(3000);
		try {
			long begin = System.nanoTime();
			var f = subscribeInWorker(agent);
			try {
				// begin从submit起算（理由同test1）：deadline锚定在worker进入等待的~3s后，
				// 脚手架（等待入场+invoke）耗时与elapsed解耦，负载下脚手架拖过deadline时
				// invoke后起算会elapsed≈0误判"cancel被当超时立即失败"。
				// 工作线程进入等待后，模拟raftOnSetLeader里的startNewLogin：
				// cancel旧future并替换。被cancel不是失败，必须重读最新future继续等到deadline。
				var original = awaitLoginWaiter(agent);
				Method startNewLogin = ServiceManagerAgentWithRaft.class.getDeclaredMethod("startNewLogin");
				startNewLogin.setAccessible(true);
				startNewLogin.invoke(agent);
				Assertions.assertNotSame(original, awaitLoginWaiter(agent));

				var ex = f.get(30, TimeUnit.SECONDS);
				long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
				Assertions.assertNotNull(ex, "subscribeService must fail when SM raft unreachable");
				Assertions.assertInstanceOf(IllegalStateException.class, ex, "expect login timeout, but: " + ex);
				Assertions.assertTrue(requireNonNull(ex.getMessage()).contains("login timeout"), ex::toString);
				// cancel发生在等待入场后，deadline在~3s：立即失败说明cancel被误当超时，违反重读语义。
				Assertions.assertTrue(elapsed >= 2000, "must keep waiting on replaced future until deadline, elapsed=" + elapsed);
				// 防挂起护栏（非精确时序）：负载下唤醒延迟可远超3s，放宽到25s，
				// 真挂起由get(30s)与@Timeout(60)双兜底。
				Assertions.assertTrue(elapsed < 25_000, "must fail near deadline(3s), elapsed=" + elapsed);
			} finally {
				f.cancel(true);
			}
		} finally {
			agent.close();
		}
	}

	@Test
	@Timeout(60)
	public void testCloseWithPendingLoginDoesNotRecurse() throws Exception {
		var agent = newAgent(30_000);
		try {
			var raftClientField = ServiceManagerAgentWithRaft.class.getDeclaredField("raftClient");
			raftClientField.setAccessible(true);
			var raftClient = (Zeze.Raft.Agent)requireNonNull(raftClientField.get(agent));

			var requestIds = Zeze.Raft.Agent.class.getDeclaredMethod("requestIds");
			requestIds.setAccessible(true);
			var gen = (Zeze.Util.PersistentAtomicLong)requireNonNull(requestIds.invoke(raftClient));
			long idBefore = gen.next();

			var pendingField = Zeze.Raft.Agent.class.getDeclaredField("pending");
			pendingField.setAccessible(true);
			var pending = (Zeze.Util.ConcurrentHashMapOrdered<?, ?>)requireNonNull(pendingField.get(raftClient));

			var onSetLeader = ServiceManagerAgentWithRaft.class.getDeclaredMethod("raftOnSetLeader", Zeze.Raft.Agent.class);
			onSetLeader.setAccessible(true);
			onSetLeader.invoke(agent, raftClient);
			Assertions.assertEquals(1, pending.size(), "Login rpc must be pending before close");

			// 修复前：close -> raftClient.stop 同步触发超时回调 -> raftOnSetLeader -> agent.send(stopped) 无限递归 StackOverflowError
			Assertions.assertDoesNotThrow(agent::close);
			Assertions.assertTrue(pending.isEmpty(), "pending must be drained on close");
			long idAfter = gen.next();
			Assertions.assertTrue(idAfter - idBefore <= 5,
					"close must not recursively allocate requestIds, consumed=" + (idAfter - idBefore));
		} finally {
			agent.close();
		}
	}

	@Test
	@Timeout(60)
	public void testCloseUnblocksWaitingCallerImmediately() throws Exception {
		var agent = newAgent(30_000);
		try {
			var f = subscribeInWorker(agent);
			try {
				awaitLoginWaiter(agent);
				long closeAt = System.nanoTime();
				agent.close();

				var ex = f.get(15, TimeUnit.SECONDS);
				long elapsedAfterClose = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - closeAt);
				Assertions.assertNotNull(ex, "waiting caller must fail after close");
				Assertions.assertInstanceOf(IllegalStateException.class, ex, "expect closed exception, but: " + ex);
				Assertions.assertTrue(requireNonNull(ex.getMessage()).contains("closed"),
						"expect closed message, but: " + ex.getMessage());
				Assertions.assertTrue(elapsedAfterClose < 10_000,
						"waitLoginReady must exit immediately on close instead of spinning until loginTimeout(30s), elapsed="
								+ elapsedAfterClose);
			} finally {
				f.cancel(true);
			}
		} finally {
			agent.close();
		}
	}
}
