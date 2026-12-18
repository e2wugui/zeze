package Zeze.Net;

import static java.util.Objects.requireNonNull;

import java.net.SocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import Zeze.Application;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Rpc;
import Zeze.Net.Service;
import Zeze.Transaction.Checkpoint;
import Zeze.Transaction.CheckpointMode;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import Zeze.Util.FuncLong;
import Zeze.Util.Reflect;
import Zeze.Util.TimeThrottle;
import demo.Module1.BValue;

/**
 * FND-N1-1 回归：Rpc/manualContext 的超时清理必须与注册的即时性对称。
 * 注册（addRpcContext / manualContexts.putIfAbsent）不随事务回滚撤销，但原实现的清理用事务感知
 * schedule（回滚即丢弃注册）→ 事务内发送后回滚时超时任务永不注册，应答丢失则上下文永驻、
 * SendForWait 永久挂起。修复为 scheduleNow（不等提交立即注册）后，回滚不影响超时兜底。
 * 两个测试均在事务内注册上下文（模拟 dispatchProtocol 把 handler 包进过程）后强制 Abort：
 * 修复前超时后条目仍在（红），修复后被超时任务清理并回调（绿）。
 */
@Fast
public class TestRpcTimeoutScheduleOnRollback {
	private static @Nullable Application app;

	@BeforeAll
	public static void setUp() throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		config.setNoDatabase(true);
		app = new Application("TestRpcTimeoutScheduleOnRollback", config);
		// perform 要求 getCheckpoint() 非 null；NoDatabase 轻量模式不创建，注入一个未 start 的。
		var field = Application.class.getDeclaredField("checkpoint");
		field.setAccessible(true);
		field.set(app, new Checkpoint(app, CheckpointMode.Table, 0));
	}

	@AfterAll
	static void stop() throws Exception {
		if (app != null)
			app.stop();
	}

	public static class TestRpc extends Rpc<BValue, BValue> {
		public TestRpc() {
			Argument = new BValue();
			Result = new BValue();
		}

		@Override
		public int getModuleId() {
			return 1;
		}

		@Override
		public int getProtocolId() {
			return -2;
		}
	}

	/** 假socket：Send恒成功——注册上下文+超时任务（不实际发网络），上下文保留。 */
	private static final class OkSocket extends AsyncSocket {
		OkSocket(Service service) {
			super(service);
		}

		@Override
		public Type getType() {
			return Type.eClient;
		}

		@Override
		public @Nullable SocketAddress getRemoteAddress() {
			return null;
		}

		@Override
		public @Nullable TimeThrottle getTimeThrottle() {
			return null;
		}

		@Override
		public boolean isClosed() {
			return false;
		}

		@Override
		protected void doClose(@Nullable Throwable ex, boolean gracefully) {
		}

		@Override
		public boolean Send(byte [] bytes, int offset, int length) {
			return true;
		}
	}

	private static void callInProcedureAndAbort(FuncLong action) {
		// throwAbort 置事务 state=Abort，perform 返回 Procedure.AbortException 错误码，
		// call() 以非零返回码结束（不抛出）——过程已回滚正是要构造的终局。
		var rc = new Procedure(requireNonNull(app), action, "TestRpcTimeoutScheduleOnRollback.Rollback", null).call();
		Assertions.assertEquals(Procedure.AbortException, rc, "procedure should abort");
	}

	@Test
	public final void testManualContextTimeoutSurvivesRollback() throws Exception {
		var service = new Service("TestRpcTimeoutScheduleOnRollback.Manual");
		try {
			var removed = new AtomicReference<Service.@Nullable ManualContext>();
			var removedByTimeout = new AtomicBoolean();
			var removalCompleted = new CountDownLatch(1);
			var context = new Service.ManualContext() {
				@Override
				public void onRemoved() {
					removed.set(this);
					removedByTimeout.set(isTimeout());
					removalCompleted.countDown();
				}
			};
			var sessionId = new long[1];
			callInProcedureAndAbort(() -> {
				sessionId[0] = service.addManualContextWithTimeout(context, 200);
				Assertions.assertSame(context, service.tryGetManualContext(sessionId[0]));
				requireNonNull(Transaction.getCurrent()).throwAbort("force abort after manual context registered", null);
				return Procedure.Success; // 不可达：throwAbort 必抛
			});
			// 修复点：超时清理的注册不得随回滚丢弃——超时后条目被移除、onRemoved(isTimeout=true) 被回调
			Assertions.assertTrue(removalCompleted.await(5, TimeUnit.SECONDS), "manual context removal callback did not complete");
			Assertions.assertNull(service.tryGetManualContext(sessionId[0]));
			Assertions.assertSame(context, removed.get());
			Assertions.assertTrue(removedByTimeout.get());
		} finally {
			service.stop();
		}
	}

	@Test
	public final void testRpcContextTimeoutSurvivesRollback() throws Exception {
		Assumptions.assumeFalse(Reflect.inDebugMode, "debug 模式下 Rpc.schedule 将超时放宽10分钟，等待断言无意义");
		var service = new Service("TestRpcTimeoutScheduleOnRollback.Rpc");
		try {
			var rpc = new TestRpc();
			var so = new OkSocket(service);
			service.AddFactoryHandle(rpc.getTypeId(), new Service.ProtocolFactoryHandle<>(TestRpc::new));
			var timedOut = new java.util.concurrent.CompletableFuture<Long>();
			var sessionId = new long[1];
			callInProcedureAndAbort(() -> {
				Assertions.assertTrue(rpc.Send(so, r -> {
					timedOut.complete(r.getResultCode());
					return Procedure.Success;
				}, 200));
				sessionId[0] = rpc.getSessionId();
				Assertions.assertSame(rpc, service.getRpcContext(sessionId[0]));
				requireNonNull(Transaction.getCurrent()).throwAbort("force abort after rpc context registered", null);
				return Procedure.Success; // 不可达：throwAbort 必抛
			});
			// 修复点：回滚不丢弃超时兜底——超时后条目被超时任务消费移除并标记 isTimeout
			Assertions.assertEquals(Procedure.Timeout, timedOut.get(5, TimeUnit.SECONDS));
			Assertions.assertTrue(service.getRpcContexts(p -> p == rpc).isEmpty());
			Assertions.assertTrue(rpc.isTimeout());
		} finally {
			service.stop();
		}
	}
}
