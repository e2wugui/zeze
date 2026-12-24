package Zeze.Arch;

import harness.Fast;
import harness.FastServerIds;
import java.net.SocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.AppBase;
import Zeze.Application;
import Zeze.Arch.Beans.BSend;
import Zeze.Builtin.Online.BLink;
import Zeze.Builtin.Online.Login;
import Zeze.Builtin.Online.SReliableNotify;
import Zeze.Builtin.Provider.Send;
import Zeze.Builtin.ProviderDirect.BLoginKey;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Protocol;
import Zeze.Net.Service;
import Zeze.Raft.ProxyArgument;
import Zeze.Raft.ProxyRequest;
import Zeze.Raft.RaftRpc;
import Zeze.Serialize.ByteBuffer;
import Zeze.Services.GlobalCacheManagerConst;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.OutObject;
import Zeze.Util.Task;
import Zeze.Util.TimeThrottle;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 嵌套协议原地编码回归测试：覆盖 BSend/ProxyArgument 逐字节等价、toString 无二次编码、
 * Online 单/多 Link 自动分流（0 跳过、1 嵌套、>=2 预编码复用）、事务快照时机与编码异常不误触断链。
 */
@Fast
public class TestNestedProtocolEncode {

	private static final class CountingNotify extends SReliableNotify {
		final AtomicInteger encodeCount = new AtomicInteger();

		CountingNotify(String mark, int extraBytes) {
			Argument.setReliableNotifyIndex(42);
			if (extraBytes > 0)
				Argument.getNotifies().add(new Binary(new byte[extraBytes]));
			if (!mark.isEmpty())
				Argument.getNotifies().add(new Binary(mark));
		}

		@Override
		public void encode(ByteBuffer bb) {
			encodeCount.incrementAndGet();
			super.encode(bb);
		}
	}

	private static final class ThrowingNotify extends SReliableNotify {
		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteInt(12345);
			throw new IllegalStateException("inner-protocol-encode-boom");
		}
	}

	private static final class CapturingSocket extends AsyncSocket {
		private final Connector connector;
		final List<byte[]> sentFrames = new CopyOnWriteArrayList<>();

		CapturingSocket(Service service, Connector connector) {
			super(service);
			this.connector = connector;
			setHandshakeDone(true);
		}

		@Override
		public Type getType() {
			return Type.eClient;
		}

		@Override
		public Connector getConnector() {
			return connector;
		}

		@Override
		protected void doClose(@Nullable Throwable ex, boolean gracefully) {
		}

		@Override
		public boolean Send(byte[] bytes, int offset, int length) {
			var copy = new byte[length];
			System.arraycopy(bytes, offset, copy, 0, length);
			sentFrames.add(copy);
			return true;
		}

		@Override
		public @Nullable TimeThrottle getTimeThrottle() {
			return null;
		}

		@Override
		public @Nullable SocketAddress getRemoteAddress() {
			return null;
		}
	}

	private static CapturingSocket attachStubLink(ProviderService providerService, String host, int port) throws Exception {
		var conn = new Connector(host, port, false);
		conn.SetService(providerService);
		var sock = new CapturingSocket(providerService, conn);
		var socketField = Connector.class.getDeclaredField("socket");
		socketField.setAccessible(true);
		socketField.set(conn, sock);
		conn.OnSocketConnected(sock);
		conn.OnSocketHandshakeDone(sock);
		providerService.getLinks().put(conn.getName(), conn);
		return sock;
	}

	private static Send decodeSendFrame(byte[] frame) {
		var outFh = new OutObject<Service.ProtocolFactoryHandle<?>>();
		var p = Protocol.decode(
				typeId -> typeId == Send.TypeId_
						? new Service.ProtocolFactoryHandle<>(Send::new, null, TransactionLevel.None, DispatchMode.Direct)
						: null,
				ByteBuffer.Wrap(frame),
				outFh);
		assertNotNull(p);
		return assertInstanceOf(Send.class, p);
	}

	private static SReliableNotify decodeNotifyFrame(Binary whole) {
		var outFh = new OutObject<Service.ProtocolFactoryHandle<?>>();
		var p = Protocol.decode(
				typeId -> typeId == SReliableNotify.TypeId_
						? new Service.ProtocolFactoryHandle<>(SReliableNotify::new, null, TransactionLevel.None, DispatchMode.Direct)
						: null,
				ByteBuffer.Wrap(whole),
				outFh);
		assertNotNull(p);
		return assertInstanceOf(SReliableNotify.class, p);
	}

	@Test
	public void testBSendNestedEncodeParityAndLogging() {
		// 覆盖 1 字节 (<128B)、2 字节 (~300B)、3 字节 (>16KB) 三档内层协议长度前缀
		for (int extraBytes : new int[]{0, 300, 17000}) {
			var proto = new CountingNotify("payload-" + extraBytes, extraBytes);
			var directSend = new Send(new BSend(proto));
			directSend.Argument.getLinkSids().add(1001L);
			directSend.Argument.getLinkSids().add(1002L);
			directSend.setSessionId(77L);

			// toString（协议日志路径）不得触发内层编码
			String logStr = directSend.Argument.toString();
			assertTrue(logStr.contains("CountingNotify"), logStr);
			assertEquals(0, proto.encodeCount.get(), "BSend.toString 不得触发内层编码");

			byte[] directBytes = directSend.encode().Copy();
			assertEquals(1, proto.encodeCount.get(), "嵌套编码应只编码内层协议一次");

			var preEncoded = new Binary(proto.encode());
			assertEquals(preEncoded.size(), directSend.Argument.getEncodedProtocolSize());

			var binarySend = new Send(new BSend(proto.getTypeId(), preEncoded));
			binarySend.Argument.getLinkSids().add(1001L);
			binarySend.Argument.getLinkSids().add(1002L);
			binarySend.setSessionId(77L);
			byte[] binaryBytes = binarySend.encode().Copy();

			assertArrayEquals(binaryBytes, directBytes, "嵌套编码与 Binary 预编码输出必须逐字节一致, extra=" + extraBytes);

			// decode 往返一致并清理直接协议引用
			var decodedSend = decodeSendFrame(directBytes);
			assertEquals(preEncoded, decodedSend.Argument.getProtocolWholeData());
			assertEquals(2, decodedSend.Argument.getLinkSids().size());
		}

		// getProtocolWholeData 惰性物化后，再次 encode 不得重复编码内层协议
		var lazyProto = new CountingNotify("lazy", 50);
		var lazyBSend = new BSend(lazyProto);
		Binary materialized = lazyBSend.getProtocolWholeData();
		assertEquals(1, lazyProto.encodeCount.get());
		assertEquals(materialized.size(), lazyBSend.getEncodedProtocolSize());
		ByteBuffer.encode(lazyBSend);
		assertEquals(1, lazyProto.encodeCount.get(), "物化后 encode 应复用已生成的 Binary");
	}

	@Test
	public void testBSendNestedEncodeFailureRollbackAndFlag() {
		// 先用空 Binary 编码出只含 tag1(linkSids)+tag2(protocolType) 的前缀（不含末尾 0x00 和 tag3）
		var proto = new ThrowingNotify();
		var refHeader = ByteBuffer.Allocate(32);
		refHeader.WriteByte((byte)0x7f);
		var refBSend = new BSend(proto.getTypeId(), Binary.Empty);
		refBSend.getLinkSids().add(99L);
		refBSend.encode(refHeader);
		// 去掉末尾 bean 结束符 0x00，得到写 tag3 之前应有的精确前缀
		refHeader.WriteIndex -= 1;
		byte[] expectedBeforeTag3 = refHeader.Copy();

		var bsend = new BSend(proto);
		bsend.getLinkSids().add(99L);
		var bb = ByteBuffer.Allocate(16);
		bb.WriteByte((byte)0x7f);
		var ex = assertThrows(IllegalStateException.class, () -> bsend.encode(bb));
		assertEquals("inner-protocol-encode-boom", ex.getMessage());
		assertEquals(0, bsend.getEncodedProtocolSize());
		assertArrayEquals(expectedBeforeTag3, bb.Copy(), "编码异常回滚后不得在缓冲尾部残留孤立 tag 3 字节");
	}

	@Test
	public void testProxyArgumentNestedEncodeParity() throws Exception {
		// 1) RaftRpc（含非零 ReadIndex 扩容压缩，与 encodeRequest() 路径逐字节等价）
		var raftRpc = new Zeze.Builtin.ServiceManagerWithRaft.Login();
		raftRpc.Argument.setSessionName("proxy-session-" + "x".repeat(200));
		raftRpc.getUnique().setClientId("client-raft");
		raftRpc.getUnique().setRequestId(88);
		raftRpc.setCreateTime(987654L);
		raftRpc.setResultCode(GlobalCacheManagerConst.AcquireFreshSource);

		var refReq = new ProxyRequest(new ProxyArgument("raft-node-1", new Binary(raftRpc.encodeRequest())));
		refReq.setSessionId(55L);
		var directReq = new ProxyRequest(new ProxyArgument("raft-node-1", raftRpc));
		directReq.setSessionId(55L);

		assertArrayEquals(refReq.encode().Copy(), directReq.encode().Copy(), "RaftRpc ProxyRequest 嵌套编码必须逐字节一致");

		// 带非零 ReadIndex 编码 ProxyArgument，验证 RaftRpc.encodeRequestWithHead 在 Compact 下安全
		var bb = ByteBuffer.Allocate(16);
		bb.WriteInt4(0x11223344);
		bb.ReadIndex = 4;
		directReq.Argument.encode(bb);
		var refArgBb = ByteBuffer.encode(refReq.Argument);
		assertArrayEquals(refArgBb.Copy(), bb.Copy());

		// 2) 普通非 RaftRpc 的 Rpc
		var normalRpc = new Login();
		normalRpc.Argument.setClientId("normal-client-" + "y".repeat(150));
		normalRpc.setSessionId(66L);
		var refNormal = new ProxyRequest(new ProxyArgument("raft-node-2", new Binary(normalRpc.encode())));
		refNormal.setSessionId(12L);
		var directNormal = new ProxyRequest(new ProxyArgument("raft-node-2", normalRpc));
		directNormal.setSessionId(12L);
		assertArrayEquals(refNormal.encode().Copy(), directNormal.encode().Copy(), "普通 Rpc ProxyRequest 嵌套编码必须逐字节一致");

		// 3) 非空校验、异常完整回滚（含 raftId）与 ProxyRequest.Send 上下文即时回收
		assertThrows(IllegalArgumentException.class, () -> new ProxyArgument("node-null", (Zeze.Net.Rpc<?, ?>)null));
		var throwingRpc = new Login() {
			@Override
			public void encode(ByteBuffer bb) {
				bb.WriteInt(999);
				throw new IllegalStateException("inner-rpc-encode-boom");
			}
		};
		var badArg = new ProxyArgument("raft-rollback-node", throwingRpc);
		var rollbackBb = ByteBuffer.Allocate(16);
		rollbackBb.WriteByte((byte)0x55);
		byte[] expectedPrefix = rollbackBb.Copy();
		var argEx = assertThrows(IllegalStateException.class, () -> badArg.encode(rollbackBb));
		assertEquals("inner-rpc-encode-boom", argEx.getMessage());
		assertArrayEquals(expectedPrefix, rollbackBb.Copy(), "ProxyArgument 编码异常应连同 raftId 一起回滚");

		var proxyService = new Service("TestNestedProxyCleanup", (Config)null);
		var proxySock = new CapturingSocket(proxyService, new Connector("127.0.0.1", 0, false));
		var proxyReq = new ProxyRequest(new ProxyArgument("raft-rollback-node", throwingRpc));
		try {
			var reqEx = assertThrows(IllegalStateException.class, () -> proxyReq.Send(proxySock));
			assertEquals("inner-rpc-encode-boom", reqEx.getMessage());
			assertTrue(proxyService.getRpcContextsToSender(proxySock).isEmpty(),
					"ProxyRequest 编码抛异常必须由 Rpc.sendRequest 立即回收 rpcContext");
			assertEquals(0, proxySock.sentFrames.size());
		} finally {
			proxyService.stop();
		}
	}

	@Test
	public void testArchOnlineSingleMultiLinkSplitTxnSnapshotAndEncodeGuard() throws Exception {
		Task.tryInitThreadPool();
		Transaction.destroy();

		int serverId = FastServerIds.TEST_NESTED_PROTOCOL_ENCODE;
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(serverId);
		conf.setTakeoverMode("off");
		conf.setDefaultTableConf(new Config.TableConf());
		var db = new Config.DatabaseConf();
		db.setDatabaseUrl("arch_nested_encode_" + serverId);
		conf.getDatabaseConfMap().put("", db);

		var zeze = new Application("NestedEncodeTest" + serverId, conf);
		var app = new AppBase() {
			@Override
			public Application getZeze() {
				return zeze;
			}
		};
		new ProviderApp(zeze);
		var online = new Online(app);
		var providerService = online.providerApp.providerService;
		zeze.initialize(app);
		zeze.start();
		try {
			// 注册两个模拟活跃 Link：linkA (127.0.0.1_10001) 与 linkB (127.0.0.1_10002)
			var sockA = attachStubLink(providerService, "127.0.0.1", 10001);
			var connA = sockA.getConnector();
			var sockB = attachStubLink(providerService, "127.0.0.1", 10002);
			var connB = sockB.getConnector();

			// 种植三个在线登录：u1/u2 在 linkA，u3 在 linkB
			assertEquals(Procedure.Success, zeze.newProcedure(() -> {
				seedLogin(online, "u1", "c1", connA.getName(), 101L, serverId);
				seedLogin(online, "u2", "c1", connA.getName(), 102L, serverId);
				seedLogin(online, "u3", "c1", connB.getName(), 201L, serverId);
				return Procedure.Success;
			}, "seed-logins").call());

			// Case 0: 不在线目标直接跳过编码；Binary.Empty 传入也不得因急切 getTypeId 越界
			var offlineProto = new CountingNotify("offline", 100);
			assertEquals(0, OnlineSpec.ofLogin(online, "nobody", "c1").quietWhenAbsent(true).sendNow(offlineProto));
			assertEquals(0, offlineProto.encodeCount.get(), "离线目标不应执行内层编码");
			assertFalse(online.sendDirect("nobody", "c1", 123L, Binary.Empty, true));
			assertEquals(0, online.sendDirect(java.util.Set.of(new BLoginKey("nobody", "c1")), 123L, Binary.Empty, true));
			assertEquals(0, online.sendAccountDirect("nobody", 123L, Binary.Empty, true));
			assertEquals(0, online.sendAccountsDirect(List.of("nobody"), 123L, Binary.Empty, true));

			// Case 1: 单用户单 Link -> 嵌套直写，只编码 1 次且字节流完全合法；发完后 rpcContexts 中 Send 不再钉住业务协议
			var singleProto = new CountingNotify("single", 200);
			assertEquals(1, OnlineSpec.ofLogin(online, "u1", "c1").sendNow(singleProto));
			assertEquals(1, singleProto.encodeCount.get());
			assertEquals(1, sockA.sentFrames.size());
			var sentSingle = decodeSendFrame(sockA.sentFrames.get(0));
			assertEquals(1, sentSingle.Argument.getLinkSids().size());
			assertEquals(101L, sentSingle.Argument.getLinkSids().get(0));
			assertEquals(42L, decodeNotifyFrame(sentSingle.Argument.getProtocolWholeData()).Argument.getReliableNotifyIndex());
			var inFlight = providerService.getRpcContextsToSender(sockA);
			assertEquals(1, inFlight.size());
			inFlight.foreach((sid, rpc) -> {
				var argStr = ((Send)rpc).Argument.toString();
				assertTrue(argStr.contains("<sent:"), "Send 发出后应释放 _protocol 引用: " + argStr);
			});
			sockA.sentFrames.clear();

			// Case 2: 多用户同一 Link -> 走单活跃 Link 原地嵌套编码，只编码 1 次、发 1 个合包 Send
			var sameLinkProto = new CountingNotify("same-link", 200);
			int sameLinkSent = OnlineSpec.ofLogins(online, List.of(
					new BLoginKey("u1", "c1"), new BLoginKey("u2", "c1"))).sendNow(sameLinkProto);
			assertEquals(1, sameLinkSent);
			assertEquals(1, sameLinkProto.encodeCount.get(), "同 Link 多用户应只嵌套编码 1 次");
			assertEquals(1, sockA.sentFrames.size());
			assertEquals(0, sockB.sentFrames.size());
			var sentSameLink = decodeSendFrame(sockA.sentFrames.get(0));
			assertEquals(2, sentSameLink.Argument.getLinkSids().size());
			sockA.sentFrames.clear();

			// Case 3: 多用户跨两个 Link -> 预编码一次成 Binary 在两 Link 间复用（编码次数仍为 1！）
			var multiLinkProto = new CountingNotify("multi-link", 200);
			int multiLinkSent = OnlineSpec.ofLogins(online, List.of(
					new BLoginKey("u1", "c1"), new BLoginKey("u3", "c1"))).sendNow(multiLinkProto);
			assertEquals(2, multiLinkSent);
			assertEquals(1, multiLinkProto.encodeCount.get(), "跨多 Link 广播必须预编码一次复用，不得每个 Link 重编码");
			assertEquals(1, sockA.sentFrames.size());
			assertEquals(1, sockB.sentFrames.size());
			var frameA = decodeSendFrame(sockA.sentFrames.get(0));
			var frameB = decodeSendFrame(sockB.sentFrames.get(0));
			assertEquals(frameA.Argument.getProtocolWholeData(), frameB.Argument.getProtocolWholeData());
			sockA.sentFrames.clear();
			sockB.sentFrames.clear();

			// Case 4: 事务内 OnlineSpec.send(p) 保持提交前快照编码语义（后续修改 p 不影响已排队发送内容）
			var txnProto = new CountingNotify("before-mutate", 16);
			txnProto.Argument.setReliableNotifyIndex(100);
			assertEquals(Procedure.Success, zeze.newProcedure(() -> {
				OnlineSpec.ofLogin(online, "u1", "c1").send(txnProto);
				assertEquals(0, sockA.sentFrames.size(), "事务提交前不应发出");
				txnProto.Argument.setReliableNotifyIndex(999);
				return Procedure.Success;
			}, "txn-snapshot-send").call());
			assertEquals(1, sockA.sentFrames.size());
			var sentTxn = decodeSendFrame(sockA.sentFrames.get(0));
			assertEquals(100L, decodeNotifyFrame(sentTxn.Argument.getProtocolWholeData()).Argument.getReliableNotifyIndex(),
					"事务内 send 必须保留调用时刻的协议快照");
			sockA.sentFrames.clear();

			// Case 5: 嵌套编码抛异常时同步抛出、立即清理 Send 的 rpcContext，且不得误触发 onSendError
			// 先清空前面 send 产生的未应答 Send 上下文，便于精确验证本次异常不遗留新上下文
			providerService.getRpcContextsToSender(sockA).foreach((sid, rpc) -> providerService.removeRpcContext(sid, rpc));
			var throwing = new ThrowingNotify();
			var boom = assertThrows(IllegalStateException.class,
					() -> OnlineSpec.ofLogin(online, "u1", "c1").sendNow(throwing));
			assertEquals("inner-protocol-encode-boom", boom.getMessage());
			assertEquals(0, sockA.sentFrames.size());
			assertTrue(providerService.getRpcContextsToSender(sockA).isEmpty(),
					"内层编码异常必须立即清理外层 Send 的 rpcContext，不得等待超时误触 onSendError");
			assertEquals(AbstractOnline.eLogined,
					online._tonline.selectDirty("u1").getLogins().get("c1").getLink().getState());

			// Case 6: 直接 Send.Send(sock)（覆盖 sendFireAndForgetReal / 未登录直发路径）编码异常即时清理上下文
			var directBadSend = new Send(new BSend(new ThrowingNotify()));
			directBadSend.Argument.getLinkSids().add(101L);
			var directBoom = assertThrows(IllegalStateException.class, () -> directBadSend.Send(sockA));
			assertEquals("inner-protocol-encode-boom", directBoom.getMessage());
			assertEquals(0, sockA.sentFrames.size());
			assertTrue(providerService.getRpcContextsToSender(sockA).isEmpty(),
					"直接 Send.Send(sock) 编码异常也必须由 Rpc.sendRequest 立即清理上下文");
		} finally {
			zeze.stop();
		}
	}

	@Test
	public void testGameOnlineSingleMultiLinkSplitRpcTxnSnapshotAndEncodeGuard() throws Exception {
		Task.tryInitThreadPool();
		Transaction.destroy();

		int serverId = FastServerIds.TEST_NESTED_PROTOCOL_ENCODE + 1;
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(serverId);
		conf.setTakeoverMode("off");
		conf.setDefaultTableConf(new Config.TableConf());
		var db = new Config.DatabaseConf();
		db.setDatabaseUrl("game_nested_encode_" + serverId);
		conf.getDatabaseConfMap().put("", db);

		var zeze = new Application("GameNestedEncodeTest" + serverId, conf);
		var app = new AppBase() {
			@Override
			public Application getZeze() {
				return zeze;
			}
		};
		new ProviderApp(zeze);
		var online = new TestGameOnline(app);
		var providerService = online.providerApp.providerService;
		zeze.initialize(app);
		zeze.start();
		try {
			var sockA = attachStubLink(providerService, "127.0.0.1", 10101);
			var connA = sockA.getConnector();
			var sockB = attachStubLink(providerService, "127.0.0.1", 10102);
			var connB = sockB.getConnector();

			assertEquals(Procedure.Success, zeze.newProcedure(() -> {
				online.seedRole(1001L, connA.getName(), 301L, serverId);
				online.seedRole(1002L, connA.getName(), 302L, serverId);
				online.seedRole(1003L, connB.getName(), 401L, serverId);
				return Procedure.Success;
			}, "seed-game-roles").call());

			// Case 0: 离线跳过编码 + Binary.Empty 不越界
			var offlineProto = new CountingNotify("game-offline", 100);
			assertEquals(0, Zeze.Game.OnlineSpec.ofRole(online, 9999L).quietWhenAbsent(true).sendNow(offlineProto));
			assertEquals(0, offlineProto.encodeCount.get());
			assertFalse(online.sendDirect(9999L, 123L, Binary.Empty, true));
			assertEquals(0, online.sendDirect(List.of(9999L), 123L, Binary.Empty, true));

			// Case 1: 单角色单 Link -> 嵌套直写 1 次
			var singleProto = new CountingNotify("game-single", 200);
			assertEquals(1, Zeze.Game.OnlineSpec.ofRole(online, 1001L).sendNow(singleProto));
			assertEquals(1, singleProto.encodeCount.get());
			assertEquals(1, sockA.sentFrames.size());
			var sentSingle = decodeSendFrame(sockA.sentFrames.get(0));
			assertEquals(301L, sentSingle.Argument.getLinkSids().get(0));
			assertEquals(42L, decodeNotifyFrame(sentSingle.Argument.getProtocolWholeData()).Argument.getReliableNotifyIndex());
			sockA.sentFrames.clear();

			// Case 2: 同 Link 多角色 -> 嵌套直写 1 次，发 1 个合包 Send
			var sameLinkProto = new CountingNotify("game-same-link", 200);
			assertEquals(1, Zeze.Game.OnlineSpec.ofRoles(online, List.of(1001L, 1002L)).sendNow(sameLinkProto));
			assertEquals(1, sameLinkProto.encodeCount.get());
			assertEquals(1, sockA.sentFrames.size());
			assertEquals(0, sockB.sentFrames.size());
			assertEquals(2, decodeSendFrame(sockA.sentFrames.get(0)).Argument.getLinkSids().size());
			sockA.sentFrames.clear();

			// Case 3: 跨双 Link 多角色 -> 预编码一次成 Binary 复用（只编码 1 次）
			var multiLinkProto = new CountingNotify("game-multi-link", 200);
			assertEquals(2, Zeze.Game.OnlineSpec.ofRoles(online, List.of(1001L, 1003L)).sendNow(multiLinkProto));
			assertEquals(1, multiLinkProto.encodeCount.get());
			assertEquals(1, sockA.sentFrames.size());
			assertEquals(1, sockB.sentFrames.size());
			assertEquals(
					decodeSendFrame(sockA.sentFrames.get(0)).Argument.getProtocolWholeData(),
					decodeSendFrame(sockB.sentFrames.get(0)).Argument.getProtocolWholeData());
			sockA.sentFrames.clear();
			sockB.sentFrames.clear();

			// Case 4: sendOnlineRpc 嵌套直写
			var rpc = new Zeze.Builtin.Game.Online.Login();
			rpc.Argument.setRoleId(1001L);
			assertTrue(online.sendOnlineRpc(1001L, rpc, null, 2000, false));
			assertEquals(1, sockA.sentFrames.size());
			assertEquals(rpc.getTypeId(), decodeSendFrame(sockA.sentFrames.get(0)).Argument.getProtocolType());
			providerService.removeRpcContext(rpc.getSessionId(), rpc);
			sockA.sentFrames.clear();

			// Case 5: 事务内 OnlineSpec.send(p) 保持提交前快照编码
			var txnProto = new CountingNotify("game-txn", 16);
			txnProto.Argument.setReliableNotifyIndex(200);
			assertEquals(Procedure.Success, zeze.newProcedure(() -> {
				Zeze.Game.OnlineSpec.ofRole(online, 1001L).send(txnProto);
				assertEquals(0, sockA.sentFrames.size());
				txnProto.Argument.setReliableNotifyIndex(888);
				return Procedure.Success;
			}, "game-txn-snapshot").call());
			assertEquals(1, sockA.sentFrames.size());
			assertEquals(200L, decodeNotifyFrame(
					decodeSendFrame(sockA.sentFrames.get(0)).Argument.getProtocolWholeData()).Argument.getReliableNotifyIndex());
			sockA.sentFrames.clear();

			// Case 6: 嵌套编码异常即时清理外层 Send 上下文且不误触断链
			providerService.getRpcContextsToSender(sockA).foreach((sid, r) -> providerService.removeRpcContext(sid, r));
			var boom = assertThrows(IllegalStateException.class,
					() -> Zeze.Game.OnlineSpec.ofRole(online, 1001L).sendNow(new ThrowingNotify()));
			assertEquals("inner-protocol-encode-boom", boom.getMessage());
			assertEquals(0, sockA.sentFrames.size());
			assertTrue(providerService.getRpcContextsToSender(sockA).isEmpty());
			assertEquals(Zeze.Game.AbstractOnline.eLogined, online.getLinkState(1001L));

			// Case 7: sendOnlineRpc 内层 Rpc 编码异常时，外层 Send 与内层 rpc 上下文均必须立即清理且 future 异常完成
			var throwingRpc = new Zeze.Builtin.Game.Online.Login() {
				@Override
				public void encode(ByteBuffer bb) {
					bb.WriteInt(777);
					throw new IllegalStateException("inner-online-rpc-boom");
				}
			};
			throwingRpc.Argument.setRoleId(1001L);
			var rpcFuture = new Zeze.Util.TaskCompletionSource<Zeze.Transaction.EmptyBean>();
			throwingRpc.setFuture(rpcFuture);
			var rpcBoom = assertThrows(IllegalStateException.class,
					() -> online.sendOnlineRpc(1001L, throwingRpc, null, 2000, false));
			assertEquals("inner-online-rpc-boom", rpcBoom.getMessage());
			assertEquals(0, sockA.sentFrames.size());
			assertNull(providerService.getRpcContext(throwingRpc.getSessionId()),
					"sendOnlineRpc 内层编码异常必须清理内层 rpcContext");
			assertTrue(providerService.getRpcContextsToSender(sockA).isEmpty(),
					"sendOnlineRpc 内层编码异常必须清理外层 Send 的 rpcContext");
			assertTrue(rpcFuture.isCompletedExceptionally(),
					"sendOnlineRpc 内层编码异常应将 future 标记为异常完成");
		} finally {
			zeze.stop();
		}
	}

	private static final class TestGameOnline extends Zeze.Game.Online {
		TestGameOnline(AppBase app) {
			super(app);
		}

		void seedRole(long roleId, String linkName, long linkSid, int serverId) {
			var shared = _tOnlineShared.getOrAdd(roleId);
			shared.setLoginVersion(1);
			shared.setLink(new Zeze.Builtin.Game.Online.BLink(linkName, linkSid, Zeze.Game.AbstractOnline.eLogined));
			var local = _tlocal.getOrAdd(roleId);
			local.setLoginVersion(1);
		}

		int getLinkState(long roleId) {
			return java.util.Objects.requireNonNull(_tOnlineShared.selectDirty(roleId)).getLink().getState();
		}
	}

	private static void seedLogin(Online online, String account, String clientId,
								  String linkName, long linkSid, int serverId) {
		var row = online.getOrAddOnline(account);
		row.setAccount(account);
		row.setLastLoginVersion(1);
		var login = row.getLogins().getOrAdd(clientId);
		login.setLoginVersion(1);
		login.setServerId(serverId);
		login.setLink(new BLink(linkName, linkSid, AbstractOnline.eLogined));
		var local = online._tlocal.getOrAdd(account).getLogins().getOrAdd(clientId);
		local.setLoginVersion(1);
	}
}
