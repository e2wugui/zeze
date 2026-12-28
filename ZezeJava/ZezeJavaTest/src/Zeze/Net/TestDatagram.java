package Zeze.Net;

import static java.util.Objects.requireNonNull;

import harness.Fast;
import java.net.InetSocketAddress;
import java.util.HashSet;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Net.AsyncSocket;
import Zeze.Net.DatagramSession;
import Zeze.Net.Protocol;
import Zeze.Net.Service;
import Zeze.Util.StableHash;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.ReplayAttackGrowRange;
import Zeze.Util.ReplayAttackGrowRange2;
import Zeze.Util.ReplayAttack;
import Zeze.Util.ReplayAttackPolicy;
import Zeze.Util.Task;
import demo.Module1.BValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestDatagram {
	@Test
	public void testSendDispatch() throws Exception {
		Task.tryInitThreadPool();

		var service = new TestDatagramService();
		service.AddFactoryHandle(ProtoValue.TypeId_, new Service.ProtocolFactoryHandle<>(
				ProtoValue::new, this::processServerPValue, TransactionLevel.None, DispatchMode.Normal
		));

		byte[] securityKey = new byte[]{1, 2, 3, 4};
		// server
		var server = service.bindUdp(new InetSocketAddress(0));
		var client = service.bindUdp(new InetSocketAddress(0));
		var sessionServer = server.createSessionServer(
				new InetSocketAddress("127.0.0.1", requireNonNull(client.getLocal()).getPort()),
				securityKey, ReplayAttackPolicy.AllowDisorder);
		// client
		var session = client.createSession(
				new InetSocketAddress("127.0.0.1", requireNonNull(server.getLocal()).getPort()),
				sessionServer.getTokenId(), securityKey, ReplayAttackPolicy.AllowDisorder);
		Assertions.assertNotNull(session);
		var p = new ProtoValue();
		p.Argument.setString3("hello");
		try {
			Assertions.assertTrue(requireNonNull(session).Send(p));
			for (int hop = 1; hop <= 3; ++hop)
				Assertions.assertEquals("hello", replies.poll(10, TimeUnit.SECONDS), "UDP hop=" + hop);
		} finally {
			// 原先Stop不在finally（2026-09-20审核）：断言失败路径泄漏
			service.stop();
		}
	}

	private final AtomicLong helloNumber = new AtomicLong();

	private final LinkedBlockingQueue<String> replies = new LinkedBlockingQueue<>();

	private long processServerPValue(ProtoValue p) {
		if (helloNumber.incrementAndGet() < 3 && !requireNonNull(p.getSender()).Send(p))
			replies.add("UDP send failed");
		else
			replies.add(p.Argument.getString3());
		return 0;
	}

	// N-3缺陷: isClosed()语义颠倒——存活返回true、close()之后返回false,
	// 对照TcpSocket/Websocket全家族(closed != 0),所有按!isClosed()判断的调用方语义反转。
	@Test
	public void testIsClosed() throws Exception {
		Task.tryInitThreadPool();
		var service = new TestDatagramService();
		var server = service.bindUdp(new InetSocketAddress(0));
		var session = server.createSessionServer(
				new InetSocketAddress("127.0.0.1", requireNonNull(server.getLocal()).getPort()),
				null, ReplayAttackPolicy.AllowDisorder);
		Assertions.assertFalse(session.isClosed(), "alive session reported closed");
		session.close(null);
		Assertions.assertTrue(session.isClosed(), "closed session reported alive");
		service.stop();
	}

	// P2缺口: DatagramSession.close()从不回调Service.OnSocketClose（对照TcpSocket/WebsocketClient家族），
	// 用户挂在OnSocketClose上的清理对UDP会话永不执行；且必须exactly-once，重入close不能双发回调。
	@Test
	public void testSessionCloseCallback() throws Exception {
		Task.tryInitThreadPool();
		var service = new TestDatagramOnCloseService();
		var server = service.bindUdp(new InetSocketAddress(0));
		var session = server.createSessionServer(
				new InetSocketAddress("127.0.0.1", 1), null, ReplayAttackPolicy.AllowDisorder);
		Assertions.assertEquals(0, service.closedSessions.size());
		session.close(null);
		Assertions.assertEquals(1, service.closedSessions.size(), "OnSocketClose not fired on session close");
		Assertions.assertSame(session, service.closedSessions.get(0));
		session.close(null); // 重入：回调不能双发
		Assertions.assertEquals(1, service.closedSessions.size(), "OnSocketClose fired twice");
		Assertions.assertTrue(session.isClosed());
		service.stop();
	}

	// P2缺口: DatagramSocket.close()只关channel不清tokens表，会话对象永久残留、
	// socket整体关闭的OnSocketClose级联缺失、isClosed恒false。
	@Test
	public void testSocketCloseCascade() throws Exception {
		Task.tryInitThreadPool();
		var service = new TestDatagramOnCloseService();
		var server = service.bindUdp(new InetSocketAddress(0));
		var s1 = server.createSessionServer(
				new InetSocketAddress("127.0.0.1", 1), null, ReplayAttackPolicy.AllowDisorder);
		var s2 = server.createSessionServer(
				new InetSocketAddress("127.0.0.1", 1), null, ReplayAttackPolicy.AllowDisorder);
		server.close();
		Assertions.assertEquals(2, service.closedSessions.size(), "sessions not cascaded on socket close");
		Assertions.assertTrue(s1.isClosed() && s2.isClosed(), "sessions still alive after socket close");
		Assertions.assertFalse(server.containsSession(s1) || server.containsSession(s2), "tokens not cleared");
		server.close(); // 重入幂等
		Assertions.assertEquals(2, service.closedSessions.size());
		service.stop();
	}

	@Test
	public void testReplay() {
		assertReplayWindow(new ReplayAttackGrowRange(2)); // 2 字节 = 16 位
	}

	@Test
	public void testReplay2() {
		assertReplayWindow(new ReplayAttackGrowRange2(16));
	}

	private static void assertReplayWindow(ReplayAttack window) {
		var seen = new HashSet<Long>();
		long max = -1;
		for (long id : new long[]{1, 3, 2, 2, 4, 5, 6, 7, 8, 15, 16, 19, 14, 3, 20, 35, 18, 20,
				100, 84, 85, 85, 99, 100, 101, 85}) {
			boolean rejected = id <= max - 16 || !seen.add(id);
			Assertions.assertEquals(rejected, window.replay(id), "id=" + id + ", prior max=" + max);
			max = Math.max(max, id);
		}
	}
}

class TestDatagramService extends Service {
	public TestDatagramService() {
		super("test.datagram.service");
	}
}

class TestDatagramOnCloseService extends Service {
	public final java.util.List<DatagramSession> closedSessions = new java.util.concurrent.CopyOnWriteArrayList<>();

	public TestDatagramOnCloseService() {
		super("test.datagram.onclose.service");
	}

	@Override
	public void OnSocketClose(AsyncSocket so, @Nullable Throwable e) throws Exception {
		if (so instanceof DatagramSession ds)
			closedSessions.add(ds);
		super.OnSocketClose(so, e);
	}
}

class ProtoValue extends Protocol<BValue> {
	public static final int ProtocolId_ = StableHash.hash32(ProtoValue.class.getName()); // 1138220698
	public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL; // 1138220698

	@Override
	public int getModuleId() {
		return 0;
	}

	@Override
	public int getProtocolId() {
		return ProtocolId_;
	}

	public ProtoValue() {
		Argument = new BValue();
	}
}
