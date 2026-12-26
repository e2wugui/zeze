package Zeze.Net;

import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import Zeze.Net.AsyncSocket;
import Zeze.Net.BufferCodec;
import Zeze.Net.Compress;
import Zeze.Net.CompressZstd;
import Zeze.Net.Protocol;
import Zeze.Net.Service;
import Zeze.Net.TcpSocket;
import Zeze.Serialize.ByteBuffer;
import Zeze.Services.Handshake.Constant;
import Zeze.Util.Task;
import java.io.OutputStream;
import java.net.Socket;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * FND-N1-2 回归：解压输入路径的流式增长上限。
 * 恶意高放大率压缩数据在解压 sink 侧达到 InputBufferMaxProtocolSize 即抛异常关闭连接，
 * 而不是先无上限解压进 codecBuf 再检查（压缩放大 DoS，单包可放大百倍内存）。
 */
@Fast
public class TestTcpSocketInputLimit {
	static {
		Task.tryInitThreadPool();
	}

	public static class Server extends Service {
		final CountDownLatch codecReady = new CountDownLatch(1);
		public final int compressType;
		public final CountDownLatch closed = new CountDownLatch(1);
		public volatile @Nullable Throwable closeEx;
		// 边界用例观察点：完整协议帧送达（走 dispatchUnknownProtocol，moduleId/protocolId 未注册）。
		public final CountDownLatch received = new CountDownLatch(1);
		public volatile int receivedBodySize = -1; // 最近一次完整收到的协议body大小（帧内声明size）

		public Server(String name, int compressType, int maxInputProtocolSize) {
			super(name);
			this.compressType = compressType;
			getSocketOptions().setInputBufferMaxProtocolSize(maxInputProtocolSize);
		}

		@Override
		public void OnHandshakeDone(AsyncSocket so) throws Exception {
			super.OnHandshakeDone(so);
			if (so instanceof TcpSocket tcp) {
				tcp.setInputSecurityCodec(Constant.eEncryptTypeDisable, null, compressType);
				tcp.submitAction(codecReady::countDown);
			}
		}

		@Override
		public void dispatchUnknownProtocol(AsyncSocket so, int moduleId, int protocolId,
		                                    ByteBuffer data) {
			// 默认实现抛UnsupportedOperationException会关连接；这里记录大小证明帧被完整接收。
			receivedBodySize = data.size(); // decode窗口内：ReadIndex跳过帧头、WriteIndex=帧尾，恰为body大小
			received.countDown();
		}

		@Override
		public void OnSocketClose(AsyncSocket so, @Nullable Throwable e) throws Exception {
			super.OnSocketClose(so, e);
			closeEx = e;
			closed.countDown();
		}
	}

	// 2026-09-20审核：5个用例原先无任何stop——监听channel与socketMap登记跨用例泄漏至JVM退出。
	// startServer登记，@AfterEach统一收口。
	private final java.util.ArrayList<Server> started = new java.util.ArrayList<>();

	@org.junit.jupiter.api.AfterEach
	public void stopServers() throws Exception {
		for (var s : started) {
			try {
				s.stop();
			} catch (Throwable ignored) {
			}
		}
		started.clear();
	}

	private int startServer(Server server) throws Exception {
		started.add(server);
		var listen = (TcpSocket)server.newServerSocket("127.0.0.1", 0, null);
		var local = listen.getLocalInet();
		Assertions.assertNotNull(local, "listen socket local address");
		return local.getPort();
	}

	private static byte[] compressMppc(byte [] payload) {
		var sink = new BufferCodec();
		var cp = new Compress(sink);
		cp.update(payload, 0, payload.length);
		cp.flush();
		return Arrays.copyOfRange(sink.Bytes, sink.ReadIndex, sink.WriteIndex);
	}

	private static byte[] compressZstd(byte [] payload) {
		var sink = new BufferCodec();
		var cp = new CompressZstd(sink);
		cp.update(payload, 0, payload.length);
		cp.flush();
		return Arrays.copyOfRange(sink.Bytes, sink.ReadIndex, sink.WriteIndex);
	}

	// 构造完整协议帧：12字节帧头(moduleId/protocolId/size，小端定长4字节——须用WriteInt4，
	// WriteInt是变长编码) + body。moduleId/protocolId 未注册，完整收到时走
	// dispatchUnknownProtocol（Server 里记录body大小作为接收成功的观察点）。
	private static byte[] makeFrame(int bodySize) {
		var body = new byte[bodySize];
		Arrays.fill(body, (byte)0x42);
		var payload = ByteBuffer.Allocate(Protocol.HEADER_SIZE + bodySize);
		payload.WriteInt4(0x1234); // moduleId
		payload.WriteInt4(0x5678); // protocolId
		payload.WriteInt4(bodySize); // size：body大小
		payload.Append(body, 0, bodySize);
		return Arrays.copyOfRange(payload.Bytes, payload.ReadIndex, payload.WriteIndex);
	}

	private static void sendAfterCodec(Server server, int port, byte [] wireBytes) throws Exception {
		try (Socket client = new Socket("127.0.0.1", port)) {
			Assertions.assertTrue(server.codecReady.await(10, TimeUnit.SECONDS), "input codec not ready");
			OutputStream os = client.getOutputStream();
			os.write(wireBytes);
			os.flush();
		}
	}

	private static void assertClosedAtLimit(Server server) throws InterruptedException {
		Assertions.assertTrue(server.closed.await(5, TimeUnit.SECONDS), "等不到连接关闭：解压增长上限未生效？");
		var ex = server.closeEx;
		Assertions.assertTrue(ex instanceof IllegalStateException
						&& ex.getMessage() != null && ex.getMessage().contains("InputBufferMaxProtocolSize"),
				() -> "期待 InputBufferMaxProtocolSize 异常，实际: " + ex);
	}

	// 首帧声明4MB，超过单帧限制；重复body压缩后仍有很高放大率。
	@Test
	public final void testMppcBombClosedAtLimit() throws Exception {
		var server = new Server("TestTcpSocketInputLimit.Mppc", Constant.eCompressTypeMppc, 64 * 1024);
		int port = startServer(server);
		sendAfterCodec(server, port, compressMppc(makeFrame(4 * 1024 * 1024)));
		assertClosedAtLimit(server);
	}

	// zstd 同型：限制的是首帧大小，不是一个解压批次的总字节数。
	@Test
	public final void testZstdBombClosedAtLimit() throws Exception {
		var server = new Server("TestTcpSocketInputLimit.Zstd", Constant.eCompressTypeZstd, 64 * 1024);
		int port = startServer(server);
		sendAfterCodec(server, port, compressZstd(makeFrame(4 * 1024 * 1024)));
		assertClosedAtLimit(server);
	}

	// 边界回归（FND6-12）：body恰为max的完整协议（压缩开启）解压总量=HEADER_SIZE+max恰达限值，
	// InputLimitCodec 与 processReceive 残留检查均用 > 比较，必须允许（接收成功）而非误杀。
	@Test
	public final void testBodyExactlyMaxCompressedReceived() throws Exception {
		int max = 64 * 1024;
		var server = new Server("TestTcpSocketInputLimit.MaxCompressed", Constant.eCompressTypeMppc, max);
		int port = startServer(server);
		sendAfterCodec(server, port, compressMppc(makeFrame(max)));
		Assertions.assertTrue(server.received.await(5, TimeUnit.SECONDS), "body==max的压缩协议应被完整接收");
		Assertions.assertEquals(max, server.receivedBodySize, "收到的body大小应恰为max");
	}

	@Test
	public void testManySmallCompressedFramesBeyondOneFrameLimit() throws Exception {
		for (int compressType : new int[]{Constant.eCompressTypeMppc, Constant.eCompressTypeZstd}) {
			var allReceived = new CountDownLatch(200);
			var server = new Server("TestTcpSocketInputLimit.Batch." + compressType, compressType, 64 * 1024) {
				@Override
				public void dispatchUnknownProtocol(AsyncSocket so, int moduleId, int protocolId,
				                                    ByteBuffer data) {
					Assertions.assertEquals(1024, data.size());
					allReceived.countDown();
				}
			};
			var frame = makeFrame(1024);
			var batch = ByteBuffer.Allocate();
			for (int i = 0; i < 200; ++i)
				batch.Append(frame);
			var payload = batch.Copy();
			var wire = compressType == Constant.eCompressTypeMppc ? compressMppc(payload) : compressZstd(payload);
			sendAfterCodec(server, startServer(server), wire);
			Assertions.assertTrue(allReceived.await(5, TimeUnit.SECONDS),
					"批量合法小帧应逐帧派发，不因总解压大小超过单帧限制而断连");
		}
	}

	// 边界回归：直通路径（compressType=disable，codec链不扩展仅透传进 inputBuffer）body恰为max。
	// max取64KB==默认readBufferSize，帧(HEADER_SIZE+max)必然跨多次read，恰经 processReceive 的
	// 残留检查路径：首轮decode等剩余数据后 remain==max，须 <= HEADER_SIZE+max 放行（用 > 允许恰达限值）。
	@Test
	public final void testBodyExactlyMaxPassthroughReceived() throws Exception {
		int max = 64 * 1024; // ==默认readBufferSize(64KB)，帧跨多次read，残留检查路径必经
		var server = new Server("TestTcpSocketInputLimit.MaxPassthrough", Constant.eCompressTypeDisable, max);
		int port = startServer(server);
		sendAfterCodec(server, port, makeFrame(max)); // 不压缩直发
		Assertions.assertTrue(server.received.await(5, TimeUnit.SECONDS), "body==max的直通协议应被完整接收");
		Assertions.assertEquals(max, server.receivedBodySize, "收到的body大小应恰为max");
	}

	@Test
	public void splitHeaderAtMaximumConfiguredLimit() throws Exception {
		var headerSeen = new CountDownLatch(1);
		var server = new Server("SplitHeader", Constant.eCompressTypeDisable, Integer.MAX_VALUE) {
			@Override
			public boolean OnSocketProcessInputBuffer(AsyncSocket socket, ByteBuffer input) throws Exception {
				var readAgain = super.OnSocketProcessInputBuffer(socket, input);
				if (input.size() == 1)
					headerSeen.countDown();
				return readAgain;
			}
		};
		try (var client = new Socket("127.0.0.1", startServer(server))) {
			Assertions.assertTrue(server.codecReady.await(10, TimeUnit.SECONDS));
			var frame = makeFrame(32);
			var out = client.getOutputStream();
			out.write(frame, 0, 1);
			Assertions.assertTrue(headerSeen.await(5, TimeUnit.SECONDS));
			out.write(frame, 1, frame.length - 1);
			Assertions.assertTrue(server.received.await(5, TimeUnit.SECONDS), () -> "closed: " + server.closeEx);
			Assertions.assertEquals(32, server.receivedBodySize);
		}
	}

	// 边界回归：body=max+1（压缩开启）解压总量=HEADER_SIZE+max+1超限，InputLimitCodec 流式拒绝，
	// 按既有断言方式验证被拒。注：直通路径完整帧一次到达时帧级检查不拦截（数据够则优先处理），
	// 需分片到达才触发帧级"too large"，属另一检查点，故被拒用例以压缩路径的量纲检查为准。
	@Test
	public final void testBodyOverMaxRejected() throws Exception {
		int max = 64 * 1024;
		var server = new Server("TestTcpSocketInputLimit.OverMax", Constant.eCompressTypeMppc, max);
		int port = startServer(server);
		sendAfterCodec(server, port, compressMppc(makeFrame(max + 1)));
		assertClosedAtLimit(server);
	}

	@Test
	public final void testUnderLimitKeepsConnection() throws Exception {
		var sizes = new java.util.concurrent.LinkedBlockingQueue<Integer>();
		var server = new Server("TestTcpSocketInputLimit.Under", Constant.eCompressTypeMppc, 128 * 1024) {
			@Override
			public void dispatchUnknownProtocol(AsyncSocket so, int moduleId, int protocolId, ByteBuffer data) {
				sizes.add(data.size());
			}
		};
		int port = startServer(server);
		try (Socket client = new Socket("127.0.0.1", port)) {
			Assertions.assertTrue(server.codecReady.await(10, TimeUnit.SECONDS), "input codec not ready");
			var sink = new BufferCodec();
			var codec = new Compress(sink);
			var frame = makeFrame(64 * 1024);
			int split = Protocol.HEADER_SIZE + 60 * 1024;
			codec.update(frame, 0, split);
			codec.flush();
			var out = client.getOutputStream();
			int sent = sink.WriteIndex;
			out.write(sink.Bytes, 0, sent);
			codec.update(frame, split, frame.length - split);
			codec.flush();
			out.write(sink.Bytes, sent, sink.WriteIndex - sent);
			Assertions.assertEquals(64 * 1024, sizes.poll(5, TimeUnit.SECONDS));
			sent = sink.WriteIndex;
			var next = makeFrame(32);
			codec.update(next, 0, next.length);
			codec.flush();
			out.write(sink.Bytes, sent, sink.WriteIndex - sent);
			Assertions.assertEquals(32, sizes.poll(5, TimeUnit.SECONDS));
			Assertions.assertEquals(1, server.closed.getCount());
		}
	}
}
