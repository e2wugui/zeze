package Zeze.Services;

import java.net.BindException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;

import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;


/**
 * 构造失败必须逆序清理全部已创建资源：UDP端口被占（TCP同号端口空闲）时，
 * 构造走到Id128UdpServer.bind抛BindException——调用方拿不到实例无法stop，
 * 遗留的TCP监听与RocksDB目录锁让同进程重试永久受阻（启动状态与实际服务
 * 状态分叉）。修复：资源先在局部变量构造，成功后发布字段；失败逆序清理，
 * 清理异常作suppressed保留。
 */
@Fast
public class TestServiceManagerCtorFailureRollback {

	/** 冲突口禁用OS派发（DatagramSocket(0)恰好落在49152-65535临时端口带，出站连接的源端口
	 * 也从该带派发——冲突口的TCP侧被狙时构造先死在TCP bind上，异常类型错位成
	 * TcpSocket包装的IllegalStateException而非被测的UDP BindException；2026-10-09b r38/
	 * 2026-10-11 r10两现立案）。带外选口+双栈探测：手工带（31930-31960，避开Onz GC的
	 * 31850-31911与31000）无临时端口狙击面，UDP/TCP双栈都可绑才选中（排除与其他测试
	 * 固定TCP口撞车复现同款异常类型错位）。 */
	private static int probeConflictPort(InetAddress loop) throws Exception {
		for (var port = 31930; port <= 31960; port++) {
			try (var udp = new DatagramSocket(new InetSocketAddress(loop, port));
					var tcp = new ServerSocket(port, 1, loop)) {
				return port;
			} catch (BindException e) {
				// 本口被占（UDP或TCP任一栈），试下一个
			}
		}
		throw new IllegalStateException("probe band 31930-31960 exhausted");
	}

	@Test
	public void udpConflictConstructorFailureReleasesTcpAndDb(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
		Task.tryInitThreadPool();
		var loop = InetAddress.getLoopbackAddress();
		try (var udp = new DatagramSocket(new InetSocketAddress(loop, probeConflictPort(loop)))) {
			var port = udp.getLocalPort();
			assertUdpConflict(loop, port, dir);
			try (var check = new ServerSocket()) {
				check.bind(new InetSocketAddress(loop, port));
			}
			// 同目录第二次仍应失败在 UDP 绑定；若库锁未释放，将提前失败。
			try (var other = new DatagramSocket(new InetSocketAddress(loop, probeConflictPort(loop)))) {
				assertUdpConflict(loop, other.getLocalPort(), dir);
			}
		}
	}

	private static void assertUdpConflict(InetAddress loop, int port, java.nio.file.Path dir) throws Exception {
		var config = SmTestConfig.withDbHome(dir);
		Assertions.assertThrows(BindException.class, () -> {
			try (var unexpected = new ServiceManagerServer(loop, port, config)) {
				Assertions.fail("UDP 端口已占用，构造意外成功");
			}
		});
	}
}
