package Zeze.Util;

import java.nio.file.Path;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Net.TcpSocket;
import Zeze.Serialize.ByteBuffer;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestAutoKeyServer {
	@Test
	@Timeout(60)
	public void servesExistingCountersOverPlainTcp(@TempDir Path dir) throws Exception {
		Task.tryInitThreadPool();
		assertEquals(4012418293L, new AllocateId().getTypeId());
		var path = dir.resolve("ids").toString();
		try (var db = new RocksDatabase(path)) {
			// 旧服务以带长度的 UTF-8 名称为键，存储下一个未预留的 ID。
			var key = ByteBuffer.Allocate();
			key.WriteString("订单");
			var value = ByteBuffer.Allocate();
			value.WriteLong(501);
			db.getOrAddTable("autokey").put(key.Copy(), value.Copy());
			assertEquals(501, allocateOverTcp(db));
		}
		try (var db = new RocksDatabase(path)) {
			assertTrue(allocateOverTcp(db) >= 507, "重启后不能重复发放已交付的号段");
		}
	}

	private static long allocateOverTcp(RocksDatabase db) throws Exception {
		var server = new Service("AutoKeyServerTest.Server");
		var client = new Service("AutoKeyServerTest.Client");
		try {
			new AutoKeyServer(db).register(server);
			AllocateId.registerClient(client);
			server.start();
			var listener = (TcpSocket)server.newServerSocket("127.0.0.1", 0, null);
			var connector = new Connector("127.0.0.1", requireNonNull(listener.getLocalInet()).getPort(), false);
			client.getConfig().addConnector(connector);
			client.start();
			var socket = connector.WaitReady();
			var start = allocate(socket);
			assertEquals(start + 3, allocate(socket));
			return start;
		} finally {
			client.stop();
			server.stop();
		}
	}

	private static long allocate(AsyncSocket socket) {
		var rpc = new AllocateId();
		rpc.Argument.setName("订单");
		rpc.Argument.setCount(3);
		assertTrue(rpc.SendForWait(socket, 5_000).await(5_000));
		assertFalse(rpc.isTimeout());
		assertEquals(0, rpc.getResultCode());
		assertEquals(3, rpc.Result.getCount());
		return rpc.Result.getStartId();
	}
}
