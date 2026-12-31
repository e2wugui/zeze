package Zeze.Netty;

import java.io.Closeable;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import Zeze.Util.Task;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollIoHandler;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.uring.IoUring;
import io.netty.channel.uring.IoUringIoHandler;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.concurrent.Future;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import static Zeze.Util.Args.requireInt;
import static Zeze.Util.Args.requireValue;

/**
 * Netty EventLoopGroup 持有者（按 io_uring → epoll → nio 顺序选择传输层）。
 */
public class Netty implements Closeable {
	static final Logger logger = LogManager.getLogger(Netty.class);

	private final EventLoopGroup eventLoopGroup;

	public Netty() {
		this(0); // Netty默认的线程数,可用"-Dio.netty.eventLoopThreads="指定,默认是2倍核心数
	}

	public Netty(int nThreads) {
		var threadFactory = new DefaultThreadFactory("ZezeNetty");
		// 按 io_uring → epoll → nio 优先级显式选择 IoHandler。
		eventLoopGroup = new MultiThreadIoEventLoopGroup(nThreads, threadFactory,
				IoUring.isAvailable() ? IoUringIoHandler.newFactory()
						: Epoll.isAvailable() ? EpollIoHandler.newFactory()
						: NioIoHandler.newFactory());
	}

	public EventLoopGroup getEventLoopGroup() {
		return eventLoopGroup;
	}

	public Future<?> closeAsync() {
		return eventLoopGroup.shutdownGracefully();
	}

	boolean isInEventLoop() {
		for (var loop : eventLoopGroup) {
			if (loop.inEventLoop())
				return true;
		}
		return false;
	}

	void shutdownGracefullyAsync() {
		eventLoopGroup.shutdownGracefully(0, 5, TimeUnit.SECONDS);
	}

	/** 使用 0s quiet period、5s timeout 的快速优雅关闭；在 EventLoop 线程内仅异步触发而不自等。 */
	public void closeGracefully() {
		var closed = eventLoopGroup.shutdownGracefully(0, 5, TimeUnit.SECONDS);
		if (isInEventLoop())
			return;
		closed.syncUninterruptibly();
	}

	/** 使用 Netty 默认优雅关闭参数（2s quiet period、15s timeout）；在 EventLoop 线程内仅异步触发而不自等。 */
	@Override
	public void close() {
		var closed = closeAsync();
		if (isInEventLoop())
			return;
		try {
			closed.sync();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw Task.forceThrow(e);
		}
	}

	// 简单的文件下载服务
	public static void main(String [] args) throws Exception {
		String host = null;
		int port = 0;
		int threads = 1;
		String urlpath = "/";
		String filepath = ".";
		boolean canListPath = false;

		for (int i = 0; i < args.length; i++) {
			switch (args[i]) {
			case "-host":
				host = requireValue(args, ++i, "-host");
				break;
			case "-port":
				port = requireInt(args, ++i, "-port");
				break;
			case "-threads":
				threads = requireInt(args, ++i, "-threads");
				break;
			case "-urlpath":
				urlpath = requireValue(args, ++i, "-urlpath");
				break;
			case "-filepath":
				filepath = requireValue(args, ++i, "-filepath");
				break;
			case "-canListPath":
				canListPath = true;
				break;
			}
		}

		Task.tryInitThreadPool();
		try (var netty = new Netty(threads); var server = new HttpServer()) {
			server.addFileHandler(urlpath, filepath, canListPath);
			var channel = server.start(netty, host, port).sync().channel();
			port = ((InetSocketAddress)channel.localAddress()).getPort();
			logger.info("listening http port: {}", port);
			channel.closeFuture().sync();
		}
	}
}
