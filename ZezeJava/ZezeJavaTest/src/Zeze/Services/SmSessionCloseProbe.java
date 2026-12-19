package Zeze.Services;

import static java.util.Objects.requireNonNull;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import Zeze.Builtin.ServiceManagerWithRaft.BSession;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Transaction.Procedure;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;

/** 首次清理和退避重试的返回码只在 closeSession 日志中可见。每次失败都要保留原来的会话行。 */
final class SmSessionCloseProbe implements AutoCloseable {
	private final Rocks leader;
	private final String session;
	private final long id;
	private final LinkedBlockingQueue<String> failures = new LinkedBlockingQueue<>();
	private final Logger logger = (Logger)LogManager.getLogger(ServiceManagerWithRaft.class);
	private final AbstractAppender capture;

	SmSessionCloseProbe(Rocks leader, String session) throws Exception {
		this.leader = leader;
		this.session = session;
		id = requireNonNull(sessionId());
		Assertions.assertNotNull(requireNonNull(leader.getRaft()).getServer().GetSocket(id));
		capture = new AbstractAppender("session-retry-" + session, null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				var message = event.getMessage().getFormattedMessage();
				if (message.startsWith("OnSocketClose session close rc=") && message.endsWith("session=" + session))
					failures.add(message);
			}
		};
		capture.start();
		logger.addAppender(capture);
	}

	private @Nullable Long sessionId() throws Exception {
		var found = new Long[1];
		requireNonNull(leader.<String, BSession>getTableTemplate("tSession")).openTable().walk((name, value) -> {
			if (session.equals(name))
				found[0] = value.getSessionId();
			return true;
		});
		return found[0];
	}

	void assertRetry(int retry) throws Exception {
		var message = failures.poll(30, TimeUnit.SECONDS);
		Assertions.assertNotNull(message, "未收到断连清理失败，轮次=" + retry);
		Assertions.assertTrue(message.contains("rc=" + Procedure.RaftRetry + ", retry " + retry + "/8,"), message);
		Assertions.assertEquals(Long.valueOf(id), sessionId(), "失败后原会话仍应存在");
		Assertions.assertNull(requireNonNull(leader.getRaft()).getServer().GetSocket(id));
	}

	@Override
	public void close() {
		logger.removeAppender(capture);
		capture.stop();
	}
}
