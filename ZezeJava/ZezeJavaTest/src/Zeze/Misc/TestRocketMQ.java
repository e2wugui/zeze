package Zeze.Misc;

import static java.util.Objects.requireNonNull;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Config;
import Zeze.Services.RocketMQ.Consumer;
import demo.App;
import harness.TestDatabaseConfig;
import org.apache.rocketmq.client.ClientConfig;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.producer.LocalTransactionState;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.TransactionListener;
import org.apache.rocketmq.client.producer.TransactionMQProducer;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.remoting.common.RemotingHelper;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.apache.rocketmq.client.producer.SendStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.Test;

@harness.Extra
@EnabledIfEnvironmentVariable(named = "ZEZE_TEST_ROCKETMQ", matches = "true")
public class TestRocketMQ {
	@BeforeEach
	public void before() throws Exception {
		// 启用联调时用 zezeTestDatabase/zezeTestDatabaseUrl 配置持久库，再创建 Application。
		// 默认 Memory 配置不满足 Producer.start() 的 tSent 持久化要求。
		var config = TestDatabaseConfig.apply(Config.load());
		App.Instance.Start(config);
	}

	@AfterEach
	public void after() throws Exception {
		App.Instance.Stop();
	}

	@Test
	public void testProducer() throws Exception {
		var producer = requireNonNull(App.Instance.RocketMQProducer);
		var id = java.util.UUID.randomUUID().toString();
		var expected = ConcurrentHashMap.<String>newKeySet();
		expected.add(id + "-plain");
		expected.add(id + "-commit");
		var received = new java.util.concurrent.CountDownLatch(expected.size());
		var consumer = new Consumer(requireNonNull(App.Instance.Zeze), "testRocketMQ_" + id, new ClientConfig());
		consumer.setMessageListener((MessageListenerConcurrently)(msgs, context) -> {
			for (MessageExt msg : msgs) {
				if (expected.remove(new String(msg.getBody(), StandardCharsets.UTF_8)))
					received.countDown();
			}
			return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
		});
		try {
			consumer.subscribe("topic2", "*");
			consumer.start();
			producer.start();
			assertEquals(SendStatus.SEND_OK, producer.sendMessage(message(id + "-plain")).getSendStatus());
			var committed = new java.util.concurrent.atomic.AtomicBoolean();
			var result = producer.sendMessageWithTransaction(message(id + "-commit"), () -> {
				Zeze.Transaction.Transaction.whileCommit(() -> committed.set(true));
				return 0;
			});
			assertNotNull(result);
			assertEquals(SendStatus.SEND_OK, result.getSendStatus());
			assertEquals(LocalTransactionState.COMMIT_MESSAGE, result.getLocalTransactionState());
			org.junit.jupiter.api.Assertions.assertTrue(committed.get(), "local transaction did not commit");
			var rolledBack = new java.util.concurrent.atomic.AtomicBoolean();
			var rollback = producer.sendMessageWithTransaction(message(id + "-rollback"), () -> {
				rolledBack.set(true);
				return -1;
			});
			assertNotNull(rollback);
			org.junit.jupiter.api.Assertions.assertTrue(rolledBack.get(), "rollback action was not called");
			assertEquals(LocalTransactionState.ROLLBACK_MESSAGE, rollback.getLocalTransactionState());
			org.junit.jupiter.api.Assertions.assertTrue(received.await(30, TimeUnit.SECONDS), () -> "missing " + expected);
		} finally {
			consumer.stop();
		}
	}

	private static Message message(String body) {
		var msg = new Message();
		msg.setBody(body.getBytes(StandardCharsets.UTF_8));
		msg.setTransactionId(body);
		msg.setTopic("topic2");
		return msg;
	}

	static class TransactionListenerImpl implements TransactionListener {
		private final AtomicInteger transactionIndex = new AtomicInteger();
		private final ConcurrentHashMap<String, Integer> localTrans = new ConcurrentHashMap<>();

		@Override
		public LocalTransactionState executeLocalTransaction(Message msg, Object arg) {
			System.out.println("executeLocalTransaction: " + msg);
			localTrans.put(msg.getTransactionId(), transactionIndex.getAndIncrement() % 3); // 0,1,2,0,1,2,...
			return LocalTransactionState.UNKNOW;
		}

		@Override
		public LocalTransactionState checkLocalTransaction(MessageExt msg) {
			System.out.println("checkLocalTransaction: " + msg);
			Integer status = localTrans.get(msg.getTransactionId());
			if (status != null) {
				switch (status) {
				case 0:
					return LocalTransactionState.UNKNOW;
				case 1:
					return LocalTransactionState.COMMIT_MESSAGE;
				case 2:
					return LocalTransactionState.ROLLBACK_MESSAGE;
				}
			}
			return LocalTransactionState.COMMIT_MESSAGE;
		}
	}

	public static void main(String[] args) throws Exception {
		var producer = new TransactionMQProducer("please_rename_unique_group_name");
		producer.setExecutorService(new ThreadPoolExecutor(2, 5, 100, TimeUnit.SECONDS, new ArrayBlockingQueue<>(2000),
				r -> new Thread(r, "client-transaction-msg-check-thread")));
		producer.setTransactionListener(new TransactionListenerImpl());
		producer.setNamesrvAddr("127.0.0.1:9876");
		producer.start();

		var tags = new String[]{"TagA", "TagB", "TagC", "TagD", "TagE"};
		for (int i = 0; i < 10; i++) {
			SendResult sendResult = producer.sendMessageInTransaction(new Message(
					"TopicTest", tags[i % tags.length], "KEY" + i,
					("Hello RocketMQ " + i).getBytes(RemotingHelper.DEFAULT_CHARSET)), null);
			System.out.println("send half msg: " + sendResult);
			Thread.sleep(10);
		}

		Thread.sleep(Integer.MAX_VALUE);
		producer.shutdown();
	}
}
