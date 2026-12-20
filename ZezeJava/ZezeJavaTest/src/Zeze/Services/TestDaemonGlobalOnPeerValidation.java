package Zeze.Services;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Serialize.ByteBuffer;
import harness.Fast;
import harness.Regression;
import harness.proc.Procs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.ResourceLock;
import static org.junit.jupiter.api.Assertions.*;

@Fast
// Monitor 和接收端仅本类创建。与其他销毁测试互斥，防止替换同一个子进程引用。
@ResourceLock("Zeze.Services.Daemon.subprocess")
public class TestDaemonGlobalOnPeerValidation {
	private static final int SERVER_ID = 5959;
	private static final long INSTANCE_ID = 1234;

	private static DatagramSocket socket() throws Exception {
		var socket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
		socket.setSoTimeout(500);
		return socket;
	}

	private static final class DaemonLoop implements AutoCloseable {
		private int received;
		private final AtomicInteger sends = new AtomicInteger();
		private final DatagramSocket receiver = new DatagramSocket(0, InetAddress.getLoopbackAddress()) {
			@Override
			public void receive(DatagramPacket packet) throws java.io.IOException {
				super.receive(packet);
				received++;
			}

			@Override
			public void send(DatagramPacket packet) throws java.io.IOException {
				sends.incrementAndGet();
				super.send(packet);
			}
		};
		private final java.lang.reflect.Method mainRun = Daemon.class.getDeclaredMethod("mainRun");
		private final java.lang.reflect.Method joinMonitors = Daemon.class.getDeclaredMethod("joinMonitors");
		private final java.lang.reflect.Field udpSocket = Daemon.class.getDeclaredField("udpSocket");
		private final java.lang.reflect.Field instanceId = Daemon.class.getDeclaredField("childInstanceId");
		private final java.lang.reflect.Field subprocess = Daemon.class.getDeclaredField("subprocess");

		DaemonLoop() throws Exception {
			receiver.setSoTimeout(500);
			mainRun.setAccessible(true);
			joinMonitors.setAccessible(true);
			udpSocket.setAccessible(true);
			instanceId.setAccessible(true);
			subprocess.setAccessible(true);
			udpSocket.set(null, receiver);
			instanceId.setLong(null, INSTANCE_ID);
		}

		void send(DatagramSocket from, Daemon.Command command) throws Exception {
			// 模拟子进程，控制哪些包发送及何时重发。
			var bb = ByteBuffer.Allocate(64);
			bb.WriteInt(command.command());
			command.encode(bb);
			from.send(new DatagramPacket(bb.Bytes, 0, bb.WriteIndex, receiver.getLocalSocketAddress()));
		}

		void dispatch(DatagramSocket from, Daemon.Command command) throws Exception {
			int before = received;
			send(from, command);
			mainRun.invoke(null);
			assertEquals(before + 1, received, "必须实际收到本次命令");
		}

		long configuredActiveTime() throws Exception {
			var monitors = Daemon.class.getDeclaredField("monitors");
			monitors.setAccessible(true);
			var monitor = ((Zeze.Util.LongConcurrentHashMap<?>)monitors.get(null)).get(SERVER_ID);
			assertNotNull(monitor);
			var slots = monitor.getClass().getDeclaredField("slots");
			slots.setAccessible(true);
			var slot = ((java.util.concurrent.atomic.AtomicReferenceArray<?>)slots.get(monitor)).get(0);
			assertNotNull(slot);
			var config = slot.getClass().getDeclaredMethod("config");
			config.setAccessible(true);
			assertNotNull(config.invoke(slot), "不能以忽略GlobalOn来保留时间戳");
			var time = slot.getClass().getDeclaredMethod("activeTime");
			time.setAccessible(true);
			return (long)time.invoke(slot);
		}

		void expectReply(DatagramSocket from, Daemon.Command command, int code) throws Exception {
			int before = sends.get();
			dispatch(from, command);
			assertEquals(before + 1, sends.get(), "命令应同步发送一次应答");
			var ack = assertInstanceOf(Daemon.CommonResult.class, Daemon.receiveCommand(from));
			assertEquals(command.reliableSerialNo, ack.reliableSerialNo);
			assertEquals(INSTANCE_ID, ack.instanceId);
			assertEquals(code, ack.code);
		}

		void expectIgnored(DatagramSocket from, Daemon.Command command) throws Exception {
			// mainRun 同步处理一个数据包后返回。直接检查发送端，误回其它地址也能发现。
			int before = sends.get();
			dispatch(from, command);
			assertEquals(before, sends.get(), "被忽略的命令不得发送应答");
		}

		@Override
		public void close() throws Exception {
			joinMonitors.invoke(null);
			subprocess.set(null, null);
			instanceId.setLong(null, 0);
			udpSocket.set(null, null);
			receiver.close();
		}
	}

	@Test
	@Timeout(12)
	public void onlyCurrentRegisteredPeerCanActivateMonitoring() throws Exception {
		try (var daemon = new DaemonLoop(); var peer = socket(); var other = socket()) {
			var now = System.currentTimeMillis();
			var on = new Daemon.GlobalOn(INSTANCE_ID, SERVER_ID, 0, now, 60_000, 120_000);
			daemon.expectIgnored(peer, on);

			var register = new Daemon.Register(INSTANCE_ID, SERVER_ID, 1);
			daemon.expectReply(peer, new Daemon.Register(INSTANCE_ID, SERVER_ID, 0), 2);
			daemon.expectReply(peer, new Daemon.Register(INSTANCE_ID, SERVER_ID, 1025), 2);
			daemon.expectReply(peer, register, 0);
			daemon.expectReply(peer, register, 0);
			daemon.expectReply(other, register, 1);
			daemon.expectReply(other, new Daemon.Register(INSTANCE_ID, SERVER_ID + 1, 1), 0);

			daemon.expectIgnored(other, on);
			daemon.expectIgnored(peer, new Daemon.GlobalOn(INSTANCE_ID - 1, SERVER_ID, 0, now, 60_000, 120_000));

			daemon.expectReply(peer, new Daemon.GlobalOn(INSTANCE_ID, SERVER_ID, 1, now, 60_000, 120_000), 2);
			daemon.expectReply(peer, on, 0);
			var unregister = new Daemon.Unregister(INSTANCE_ID, SERVER_ID);
			daemon.expectReply(peer, unregister, 0);
			daemon.expectReply(peer, unregister, 0);
			daemon.dispatch(peer, new Daemon.ActiveTime(INSTANCE_ID, SERVER_ID, 0, now + 1));
			daemon.expectReply(peer, register, 0);
			daemon.expectIgnored(peer, on);
		}
	}

	@Test
	@Timeout(10)
	public void lateGlobalOnPreservesAlreadyReportedActivity() throws Exception {
		try (var daemon = new DaemonLoop(); var peer = socket()) {
			var now = System.currentTimeMillis();
			daemon.expectReply(peer, new Daemon.Register(INSTANCE_ID, SERVER_ID, 1), 0);
			daemon.dispatch(peer, new Daemon.ActiveTime(INSTANCE_ID, SERVER_ID, 0, now));
			daemon.expectReply(peer, new Daemon.GlobalOn(INSTANCE_ID, SERVER_ID, 0, now - 10_000, 4_000, 6_000), 0);
			assertEquals(now, daemon.configuredActiveTime());
		}
	}

	@Regression
	@Test
	@Timeout(15)
	public void watchdogReleasesAndKillsWhenReportsStopAdvancing() throws Exception {
		try (var daemon = new DaemonLoop(); var peer = socket(); var other = socket()) {
			var now = System.currentTimeMillis();
			daemon.expectReply(peer, new Daemon.Register(INSTANCE_ID, SERVER_ID, 1), 0);
			daemon.expectReply(peer, new Daemon.GlobalOn(INSTANCE_ID, SERVER_ID, 0, now, 2500, 5000), 0);
			// 模拟丢失一轮后收到更新，随后的重复、旧顺序及旧实例报文都不能改变超时依据。
			daemon.dispatch(peer, new Daemon.ActiveTime(INSTANCE_ID, SERVER_ID, 0, now + 1));
			daemon.dispatch(peer, new Daemon.ActiveTime(INSTANCE_ID, SERVER_ID, 0, now + 1));
			daemon.dispatch(peer, new Daemon.ActiveTime(INSTANCE_ID, SERVER_ID, 0, 1));
			daemon.dispatch(peer, new Daemon.ActiveTime(INSTANCE_ID - 1, SERVER_ID, 0, Long.MAX_VALUE));
			daemon.dispatch(other, new Daemon.ActiveTime(INSTANCE_ID, SERVER_ID, 0, Long.MAX_VALUE));
			assertEquals(now + 1, daemon.configuredActiveTime(), "乱序及非当前报告不得改变活动时间");

			var child = new ProcessBuilder(Procs.command("Nap", "30000")).start();
			try {
				daemon.subprocess.set(null, child);
				peer.setSoTimeout(6000);
				var release = assertInstanceOf(Daemon.Release.class, Daemon.receiveCommand(peer));
				assertEquals(0, release.globalIndex);
				assertEquals(INSTANCE_ID, release.instanceId);
				assertTrue(child.isAlive(), "收到 Release 时子进程应仍存活");
				assertTrue(child.waitFor(8, TimeUnit.SECONDS), "没有新活跃时间时外部 Monitor 要终止子进程");
				assertNotEquals(0, child.exitValue());
			} finally {
				child.destroyForcibly();
				assertTrue(child.waitFor(5, TimeUnit.SECONDS), "子进程未退出");
			}
		}
	}
}
