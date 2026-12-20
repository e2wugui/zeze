package Zeze.Net;

import java.net.Socket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Util.Task;
import harness.Fast;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestTcpSendCloseRace {
	@Test
	@Timeout(20)
	void sendRejectedAfterConcurrentCloseWithoutErrorLog() throws Exception {
		Task.tryInitThreadPool();
		var selectors = new Selectors("test.tcp.send-close", 1);
		var accepted = new CompletableFuture<TcpSocket>();
		var checkingOverflow = new CountDownLatch(1);
		var resumeSend = new CountDownLatch(1);
		var sendError = new AtomicReference<LogEvent>();
		var service = new Service("test.tcp.send-close") {
			@Override
			public void OnHandshakeDone(AsyncSocket so) throws Exception {
				super.OnHandshakeDone(so);
				accepted.complete((TcpSocket)so);
			}

			@Override
			public boolean checkOverflow(AsyncSocket so, long size, byte[] bytes, int offset, int length)
					throws InterruptedException {
				checkingOverflow.countDown();
				assertTrue(resumeSend.await(5, TimeUnit.SECONDS));
				return true;
			}
		};
		service.setSelectors(selectors);
		var logger = (Logger)LogManager.getLogger(TcpSocket.class);
		var appender = new AbstractAppender("TcpSendCloseRace", null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				var args = event.getMessage().getParameters();
				if (event.getLevel() == Level.ERROR && args != null && args.length > 0
						&& args[0] instanceof TcpSocket && args[0] == accepted.getNow(null))
					sendError.set(event.toImmutable());
			}
		};
		appender.start();
		logger.addAppender(appender);
		try {
			var listener = (TcpSocket)service.newServerSocket("127.0.0.1", 0, null);
			var address = listener.getLocalInet();
			assertNotNull(address);
			try (var peer = new Socket("127.0.0.1", address.getPort())) {
				var socket = accepted.get(5, TimeUnit.SECONDS);
				var result = CompletableFuture.supplyAsync(() -> socket.Send(new byte[] {1}));
				try {
					assertTrue(checkingOverflow.await(5, TimeUnit.SECONDS));
					socket.close();
				} finally {
					resumeSend.countDown();
				}
				assertFalse(result.get(5, TimeUnit.SECONDS));
				assertEquals(0, socket.getOutputBufferSize());
				assertNull(sendError.get());
			}
		} finally {
			logger.removeAppender(appender);
			appender.stop();
			try {
				service.stop();
			} finally {
				selectors.close();
			}
		}
	}
}
