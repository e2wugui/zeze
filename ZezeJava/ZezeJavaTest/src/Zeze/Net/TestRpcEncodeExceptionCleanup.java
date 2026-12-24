package Zeze.Net;

import harness.Fast;
import java.net.SocketAddress;
import java.util.concurrent.CountDownLatch;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Protocol;
import Zeze.Net.Rpc;
import Zeze.Net.Service;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.TimeThrottle;
import demo.Module1.BValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * 验证 Rpc.Send / SendForWait 在 encode() 阶段抛异常时立即回收 rpcContext 并取消超时定时器，
 * 不滞留上下文也不误触发 Timeout 回调；false 路径行为保持不变（双参 remove 与定时器互斥）。
 */
@Fast
public class TestRpcEncodeExceptionCleanup {

	/** encode必抛的Argument bean：制造addRpcContext之后、super.Send内部的确定性异常源。 */
	public static class ThrowingBean implements Serializable {
		protected boolean throwOnEncode() {
			return true;
		}

		@Override
		public void encode(ByteBuffer bb) {
			if (throwOnEncode())
				throw new IllegalStateException("boom-encode-fnd851");
		}

		@Override
		public void decode(IByteBuffer bb) {
		}
	}

	public static class EncodeFailRpc extends Rpc<ThrowingBean, BValue> {
		public static final long TypeId_ = Protocol.makeTypeId(94, 51);

		public EncodeFailRpc() {
			Argument = new ThrowingBean();
			Result = new BValue();
		}

		@Override
		public int getModuleId() {
			return 94;
		}

		@Override
		public int getProtocolId() {
			return 51;
		}
	}

	/** 直发即成功返回true的桩socket：encode在AsyncSocket.Send(p)内先抛，不触达传输。 */
	private static final class StubSocket extends AsyncSocket {
		StubSocket(Service service) {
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

	// Send / SendForWait：编码异常字节未发出，应立即清理上下文并撤销超时任务，不误触发 Timeout 回调
	@Test
	public void testSendEncodeExceptionCleansContextImmediately() throws Exception {
		Zeze.Util.Task.tryInitThreadPool();
		var service = new Service("rpc-encode.a");
		var callbacks = new CountDownLatch(1);
		service.AddFactoryHandle(EncodeFailRpc.TypeId_, new Service.ProtocolFactoryHandle<>(EncodeFailRpc::new,
				r -> Procedure.Success, TransactionLevel.None, DispatchMode.Direct));
		try {
			var stub = new StubSocket(service);
			var rpc = new EncodeFailRpc();
			Assertions.assertThrows(IllegalStateException.class,
					() -> rpc.Send(stub, r -> {
						callbacks.countDown();
						return 0;
					}, 200), "编码异常必须照常同步抛给直接调用方");

			Assertions.assertTrue(service.getRpcContextsToSender(stub).isEmpty(), "编码异常必须立即清理 rpcContext");
			Assertions.assertNull(rpc.getTimeoutTask(), "编码异常必须同步撤销超时任务");
			Assertions.assertEquals(1, callbacks.getCount(), "编码异常不得误触发 Timeout 回调");

			var waitRpc = new EncodeFailRpc();
			Assertions.assertThrows(IllegalStateException.class,
					() -> waitRpc.SendForWait(stub, 200), "SendForWait 编码异常必须同步抛出");
			Assertions.assertTrue(service.getRpcContextsToSender(stub).isEmpty(), "SendForWait 编码异常必须立即清理 rpcContext");
			Assertions.assertNull(waitRpc.getTimeoutTask(), "SendForWait 编码异常必须同步撤销超时任务");
			Assertions.assertTrue(java.util.Objects.requireNonNull(waitRpc.getFuture()).isCompletedExceptionally(),
					"SendForWait 编码异常应将 future 标记为异常完成");
		} finally {
			service.stop();
		}
	}

	// 回归红线：Send返回false的正常失败路径行为不变——上下文即时清理，超时定时器到期空转不双发
	@Test
	public void testSendFalsePathStillCleansContext() throws Exception {
		Zeze.Util.Task.tryInitThreadPool();
		var service = new Service("rpc-encode.c");
		var callbacks = new CountDownLatch(1);
		service.AddFactoryHandle(EncodeFailRpc.TypeId_, new Service.ProtocolFactoryHandle<>(EncodeFailRpc::new,
				r -> Procedure.Success, TransactionLevel.None, DispatchMode.Direct));
		try {
			var stub = new AsyncSocket(service) {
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
					return false; // 传输失败：正常false路径
				}
			};
			var rpc = new EncodeFailRpc();
			rpc.Argument = new ThrowingBean() {
				@Override
				protected boolean throwOnEncode() {
					return false; // 本用例编码成功、传输层返回false
				}
			};
			Assertions.assertFalse(rpc.Send(stub, r -> {
				callbacks.countDown();
				return 0;
			}, 200), "false路径返回值不变");
			Assertions.assertTrue(service.getRpcContextsToSender(stub).isEmpty(), "false路径上下文即时清理");
			Assertions.assertNull(rpc.getTimeoutTask(), "发送失败应同步撤销超时任务");
			Assertions.assertEquals(1, callbacks.getCount(), "超时定时器不得在上下文已清理后派发回调");
		} finally {
			service.stop();
		}
	}
}
