package harness;

import static java.util.Objects.requireNonNull;

import Zeze.Net.Acceptor;
import Zeze.Net.TcpSocket;

/** 由实际监听套接字申请临时端口，避免先探测空闲端口再绑定的竞争。 */
public final class LoopbackAcceptor extends Acceptor {
	public LoopbackAcceptor() {
		super(0, "127.0.0.1");
	}

	public int boundPort() {
		var listener = (TcpSocket)requireNonNull(getSocket(), "listener not started");
		return requireNonNull(listener.getLocalInet(), "listener closed").getPort();
	}
}
