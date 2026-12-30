package Zeze.Services;

// 32400–32539，避开 DualStackPortAllocator 的 32200–32399 和系统临时端口。
enum RaftTestPorts {
	OWNERSHIP(32400), UNSUBSCRIBE(32420), PENDING_LOG(32440), EDIT_ROLLBACK(32460),
	GLOBAL_LEASE_FENCE(32480), GLOBAL_ACQUIRE(32500), GLOBAL_RELEASE(32520);

	private final int first;

	RaftTestPorts(int first) {
		this.first = first;
	}

	int[] freePorts() throws java.io.IOException {
		var result = new int[3];
		int count = 0;
		for (int port = first; port < first + 20; port++) {
			try (var socket = new java.net.ServerSocket()) {
				socket.setReuseAddress(true);
				socket.bind(new java.net.InetSocketAddress("127.0.0.1", port));
				result[count++] = port;
				if (count == result.length)
					return result;
			} catch (java.net.BindException ignored) {
				// 外部占用或上轮节点尚在关闭，跳过该端口。
			}
		}
		throw new java.net.BindException("Raft " + this + " 可用端口不足: " + first + "-" + (first + 19));
	}
}
