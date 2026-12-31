package Zeze.Component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import Zeze.AppBase;
import Zeze.Application;
import Zeze.Builtin.RedoQueue.RunTask;
import Zeze.Config;
import Zeze.Net.AcceptorConf;
import Zeze.Net.Binary;
import Zeze.Net.Service;
import Zeze.Net.ServiceConf;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Test;

/**
 * 经真实回环连接验证基类事务派发、按序应用和提交后的水位应答。
 */
@Fast
public class TestRedoQueueServerDispatch {

	// 26020：26000段（Windows动态端口范围外的WinNAT保留盲区，见TestMQ注释）内未占用端口
	private static final int Port = 26020;
	private static final String QueueName = "cp1f2.dispatch";
	private static final int TaskCount = 50;
	private static final int ReplyTimeoutSeconds = 10;
	private static final int ReplyTimeoutMillis = ReplyTimeoutSeconds * 1000;

	/** 任务参数：单long序号，解码后校验顺序与完整性。 */
	public static final class Seq extends Bean {
		private long seq;

		public long getSeq() {
			return seq;
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteLong(seq);
		}

		@Override
		public void decode(IByteBuffer bb) {
			seq = bb.ReadLong();
		}
	}

	@Test
	public void testRunTaskDispatchViaBase() throws Exception {
		Task.tryInitThreadPool();
		var applied = new CopyOnWriteArrayList<Long>();
		var secondTaskEntered = new CountDownLatch(1);
		var allowSecondTaskToCommit = new CountDownLatch(1);

		// 服务端：编程式Application（SM=disable、Memory库），acceptor监听"RedoQueueServer"服务；
		// 模块必须在start之前注册（start后注册的表没有TableCache）
		var serverConf = new Config();
		serverConf.setServiceManager("disable");
		serverConf.setServerId(FastServerIds.TEST_REDO_QUEUE_SERVER_DISPATCH);
		serverConf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl(FastServerIds.URL_TEST_REDO_QUEUE_SERVER_DISPATCH);
		serverConf.getDatabaseConfMap().putIfAbsent("", dbConf);
		var serviceConf = new ServiceConf();
		serviceConf.addAcceptor(new AcceptorConf(Port, null));
		serverConf.getServiceConfMap().put("RedoQueueServer", serviceConf);

		var appBase = new AppBase() {
			private final Application zeze = new Application("TestRedoQueueServerDispatch", serverConf);

			@Override
			public Application getZeze() {
				return zeze;
			}
		};
		var app = appBase.getZeze();
		var server = new RedoQueueServer(app);

		server.register(QueueName, 1, param -> {
			var seq = new Seq();
			seq.decode(ByteBuffer.Wrap(param.bytesUnsafe()));
			if (seq.getSeq() == 2) {
				secondTaskEntered.countDown();
				try {
					assertTrue(allowSecondTaskToCommit.await(2 * ReplyTimeoutSeconds, TimeUnit.SECONDS),
							"未收到放行任务 2 提交的信号");
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new AssertionError(e);
				}
			}
			Transaction.whileCommit(() -> applied.add(seq.getSeq()));
			return true;
		});

		var handshakeDone = new CountDownLatch(1);
		var client = new Zeze.Services.HandshakeClient("cp1f2Client", (Zeze.Config)null) {
			@Override
			public void OnHandshakeDone(Zeze.Net.AsyncSocket so) throws Exception {
				super.OnHandshakeDone(so);
				handshakeDone.countDown();
			}
		};
		client.AddFactoryHandle(RunTask.TypeId_,
				new Service.ProtocolFactoryHandle<>(RunTask::new,
						r -> 0L, TransactionLevel.None, DispatchMode.Direct));
		try {
			app.start();
			server.start();
			client.newClientSocket("127.0.0.1", Port, null, null);
			assertTrue(handshakeDone.await(ReplyTimeoutSeconds, TimeUnit.SECONDS), "客户端握手超时");
			var socket = client.GetSocket();

			var first = request(1);
			first.SendForWait(socket, ReplyTimeoutMillis).get(ReplyTimeoutSeconds, TimeUnit.SECONDS);
			assertReply(first, Procedure.Success, 1);

			var second = request(2);
			var secondReply = second.SendForWait(socket, 3 * ReplyTimeoutMillis);
			assertTrue(secondTaskEntered.await(ReplyTimeoutSeconds, TimeUnit.SECONDS), "任务 2 未进入处理回调");
			var earlyThird = request(3);
			earlyThird.SendForWait(socket, ReplyTimeoutMillis).get(ReplyTimeoutSeconds, TimeUnit.SECONDS);
			assertReply(earlyThird, Procedure.ErrorRequestId, 1);
			assertFalse(secondReply.isDone(), "任务 2 提交前不得应答成功");
			assertEquals(List.of(1L), applied);

			allowSecondTaskToCommit.countDown();
			secondReply.get(ReplyTimeoutSeconds, TimeUnit.SECONDS);
			assertReply(second, Procedure.Success, 2);
			for (long id = 3; id <= TaskCount; id++) {
				var task = request(id);
				task.SendForWait(socket, ReplyTimeoutMillis).get(ReplyTimeoutSeconds, TimeUnit.SECONDS);
				assertReply(task, Procedure.Success, id);
			}

			assertEquals(TaskCount, applied.size(), "全部任务必须在服务端应用");
			for (int i = 0; i < TaskCount; i++)
				assertTrue(applied.get(i) == i + 1L, "任务必须按序应用: applied[" + i + "]=" + applied.get(i));
		} finally {
			allowSecondTaskToCommit.countDown();
			client.stop();
			server.stop();
			app.stop();
			server.UnRegister();
		}
	}

	private static RunTask request(long id) {
		var seq = new Seq();
		seq.seq = id;
		var bb = ByteBuffer.Allocate(16);
		seq.encode(bb);
		var task = new RunTask();
		task.Argument.setQueueName(QueueName);
		task.Argument.setTaskType(1);
		task.Argument.setTaskId(id);
		task.Argument.setPrevTaskId(id - 1);
		task.Argument.setTaskParam(new Binary(bb.Bytes, 0, bb.WriteIndex));
		return task;
	}

	private static void assertReply(RunTask task, long code, long serverWatermark) {
		var label = "任务 " + task.Argument.getTaskId();
		assertEquals(code, task.getResultCode(), label + " 返回码");
		assertEquals(serverWatermark, task.Result.getTaskId(), label + " 返回水位");
	}
}
