package Zezex;

import java.util.Objects;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import Zeze.Game.Online;
import ClientGame.Equip.SEquipement;
import ClientGame.Fight.AreYouFight;
import Zeze.Builtin.Game.Online.SReliableNotify;
import Zeze.Game.OnlineSpec;
import Zeze.Net.Binary;
import Zeze.Net.Protocol;
import Zeze.Net.Service;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Procedure;
import Zeze.Util.Task;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * OnlineSpec 的回归测试。
 * harness 用 ZezexTestEnv 脚手架：loginQueue + linkd + server + client 全进程内组网。
 *
 * 关于 §8-6（P0 回归，ofAllOnline 多 OnlineSet）：本 harness 只有默认单 OnlineSet，
 * 无法覆盖多 set 场景；这里断言单 set 下每个目标恰好收到一次。
 *
 * Arch 侧（Zeze.Arch.OnlineSpec）本 harness 拿不到 Online 实例（Game 服务器挂的是
 * Zeze.Game.Online，与 Zeze.Arch.Online 是两棵独立继承树），单元测试见 Zeze.Arch.TestArchOnlineSpec。
 */
@org.junit.jupiter.api.parallel.Isolated // ZezexTestEnv固定端口(5020-5022族)串行，套件内并行互撞bind
public class TestOnlineSpec {
	private static final Logger logger = LogManager.getLogger(TestOnlineSpec.class);

	final ZezexTestEnv env = new ZezexTestEnv();

	// 在当前测试客户端按收包顺序记录消息；用不同标签区分本次发送、迟到的旧消息和排空标记。
	private static final class Inbox {
		final LinkedBlockingQueue<Integer> received = new LinkedBlockingQueue<>();

		@SuppressWarnings("unchecked")
		Inbox(ClientGame.App client) {
			var service = Objects.requireNonNull(client.ClientService);
			for (var typeId : new long[]{SEquipement.TypeId_, SReliableNotify.TypeId_}) {
				var handle = (Service.ProtocolFactoryHandle<Protocol<?>>)service.findProtocolFactoryHandle(typeId);
				Assertions.assertNotNull(handle);
				handle.Mode = Zeze.Transaction.DispatchMode.Direct;
				handle.Handle = p -> {
					received.add(p instanceof SEquipement equipment ? equipment.Argument.getChangeTag() : -1);
					return Procedure.Success;
				};
			}
		}

		void expect(int tag) throws InterruptedException {
			Assertions.assertEquals(tag, received.poll(5, TimeUnit.SECONDS), "收到意外消息或等待超时");
		}

		void drain(Online online, long roleId) throws InterruptedException {
			Assertions.assertEquals(1, OnlineSpec.ofRole(online, roleId).sendNow(message(-2)));
			expect(-2);
		}
	}

	private static SEquipement message(int tag) {
		var message = new SEquipement();
		message.Argument.setChangeTag(tag);
		return message;
	}

	// quietWhenAbsent 的可观察差异仅在目标缺席时出现。两个不同协议区分冻结的两次调用。
	private static void assertQuietOptionFrozen(Zeze.Application app, Online online) throws Exception {
		long absent = Long.MAX_VALUE;
		Assertions.assertNull(online.getOnlineShared(absent));
		var target = (org.apache.logging.log4j.core.Logger)LogManager.getLogger(Online.class);
		var previous = target.getLevel();
		var messages = new java.util.concurrent.CopyOnWriteArrayList<String>();
		var capture = new org.apache.logging.log4j.core.appender.AbstractAppender("OnlineAbsent", null, null,
				true, org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY) {
			@Override
			public void append(org.apache.logging.log4j.core.LogEvent event) {
				var text = event.getMessage().getFormattedMessage();
				if (text.contains("roleId=" + absent))
					messages.add(text);
			}
		};
		capture.start();
		target.addAppender(capture);
		try {
			target.setLevel(org.apache.logging.log4j.Level.INFO);
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				var spec = OnlineSpec.ofRole(online, absent);
				spec.quietWhenAbsent(false).send(new SEquipement());
				spec.quietWhenAbsent(true).send(new SReliableNotify());
				Assertions.assertTrue(messages.isEmpty(), "事务未提交就执行了发送");
				return Procedure.Success;
			}, "testQuietWhenAbsent").call());
			Assertions.assertEquals(1, messages.size(), messages::toString);
			Assertions.assertTrue(messages.getFirst().contains(Long.toString(SEquipement.TypeId_)), messages::toString);
		} finally {
			target.removeAppender(capture);
			target.setLevel(previous);
			capture.stop();
		}
	}

	@Test
	public void testOnlineSpec() throws Exception {
		Task.tryInitThreadPool();
		try {
			env.prepareNewEnvironment(2, 1, 1);
			var client0 = env.clients.get(0);
			var client1 = env.clients.get(1);
			var server0 = env.servers.getFirst();

			ZezexTestEnv.auth(Objects.requireNonNull(client0.onLinkConnectedFuture).get(30, TimeUnit.SECONDS), client0, "account0");
			var role0 = ZezexTestEnv.getRole(client0);
			var roleId0 = null != role0 ? role0.getId() : ZezexTestEnv.createRole(client0, "role0");
			ZezexTestEnv.login(client0, roleId0);

			ZezexTestEnv.auth(Objects.requireNonNull(client1.onLinkConnectedFuture).get(30, TimeUnit.SECONDS), client1, "account1");
			var role1 = ZezexTestEnv.getRole(client1);
			var roleId1 = null != role1 ? role1.getId() : ZezexTestEnv.createRole(client1, "role1");
			ZezexTestEnv.login(client1, roleId1);

			var online = Objects.requireNonNull(Objects.requireNonNull(server0.Provider).getOnline());
			var first = new Inbox(client0);
			var second = new Inbox(client1);

			// ---- §8-1 空目标：不编码、不发送 ----
			logger.info("=== 1 empty target");
			var encodeBomb = new SEquipement() {
				@Override
				public void encode(ByteBuffer bb) {
					throw new AssertionError("empty target must not encode");
				}
			};
			OnlineSpec.ofRoles(Objects.requireNonNull(online), List.of()).send(encodeBomb);
			OnlineSpec.ofRoles(online, List.of()).send(encodeBomb.getTypeId(), new Binary(new byte[0]));
			OnlineSpec.ofAllOnline(online, List.of()).send(encodeBomb);
			first.drain(online, roleId0);
			second.drain(online, roleId1);

			// 单发、批发、无协议上下文回退。额外误投给第二个客户端会破坏其后续消息序列。
			OnlineSpec.ofRoles(online, List.of(roleId0)).send(message(1));
			first.expect(1);
			OnlineSpec.ofRoles(online, List.of(roleId0, roleId1)).send(message(2));
			first.expect(2);
			second.expect(2);
			OnlineSpec.ofRole(online, roleId0).withContext().send(message(3));
			first.expect(3);

			// 提交前仅能收到 sendNow 的标记；提交后才收到排队消息。回滚后不应投递。
			Assertions.assertEquals(Procedure.Success, server0.getZeze().newProcedure(() -> {
				OnlineSpec.ofRoles(online, List.of(roleId0)).send(message(4));
				first.drain(online, roleId0);
				return Procedure.Success;
			}, "testTxnSend").call());
			first.expect(4);
			Assertions.assertEquals(1L, server0.getZeze().newProcedure(() -> {
				OnlineSpec.ofRoles(online, List.of(roleId0)).send(message(5));
				return 1L;
			}, "testTxnSendRollback").call());
			first.drain(online, roleId0);

			Assertions.assertEquals(Procedure.Success, server0.getZeze().newProcedure(() -> {
				OnlineSpec.ofRoles(online, List.of(roleId0)).sendNow(message(6));
				first.expect(6);
				return Procedure.Success;
			}, "testSendNow").call());

			Assertions.assertEquals(1L, server0.getZeze().newProcedure(() -> {
				OnlineSpec.ofRoles(online, List.of(roleId0)).sendWhileRollback(message(7));
				return 1L;
			}, "testSendWhileRollback").call());
			first.expect(7);
			Assertions.assertEquals(Procedure.Success, server0.getZeze().newProcedure(() -> {
				OnlineSpec.ofRoles(online, List.of(roleId0)).sendWhileRollback(message(8));
				return Procedure.Success;
			}, "testSendWhileRollbackCommit").call());
			first.drain(online, roleId0);

			OnlineSpec.ofAllOnline(online, List.of(roleId0, roleId1)).send(message(9));
			first.expect(9);
			second.expect(9);
			first.drain(online, roleId0);
			second.drain(online, roleId1);

			// ---- §8-7 ofReliableNotify：send / sendWhileRollback 正常投递 ----
			logger.info("=== 7 reliableNotify");
			Assertions.assertEquals(Procedure.Success, server0.getZeze().newProcedure(() -> {
				online.addReliableNotifyMark(roleId0, "testListener");
				return Procedure.Success;
			}, "addReliableNotifyMark").call());
			OnlineSpec.ofReliableNotify(online, roleId0, "testListener").send(new SEquipement());
			first.expect(-1);
			Assertions.assertEquals(1L, server0.getZeze().newProcedure(() -> {
				OnlineSpec.ofReliableNotify(online, roleId0, "testListener").sendWhileRollback(new SEquipement());
				return 1L;
			}, "testReliableWhileRollback").call());
			first.expect(-1);
			second.drain(online, roleId1);

			// ---- §8-8 ofTransmit：未知 actionName 抛错；已知 action 正常路由 ----
			logger.info("=== 8 transmit");
			Assertions.assertThrows(UnsupportedOperationException.class,
					() -> OnlineSpec.ofTransmit(online, roleId0, "unknownActionXyz", roleId1).transmit());
			var transmitted = new LinkedBlockingQueue<List<Long>>();
			online.getTransmitActions().put("testAction", (sender, target, param) -> {
				transmitted.add(List.of(sender, target));
				return 0;
			});
			OnlineSpec.ofTransmit(online, roleId0, "testAction", roleId1).transmit();
			Assertions.assertEquals(List.of(roleId0, roleId1), transmitted.poll(5, TimeUnit.SECONDS));

			// ---- §8-9 事务内 sendRpcForWait → IllegalStateException ----
			logger.info("=== 9 sendRpcForWait in txn");
			Assertions.assertEquals(Procedure.Success, server0.getZeze().newProcedure(() -> {
				Assertions.assertThrows(IllegalStateException.class,
						() -> OnlineSpec.ofRole(online, roleId0).sendRpcForWait(new AreYouFight()));
				return Procedure.Success;
			}, "testSendRpcForWaitInTxn").call());

			// ---- §8-10 复用：同一 spec 连续 send 两个协议都送达；残留选项被静默忽略 ----
			logger.info("=== 10 reuse");
			var spec = OnlineSpec.ofRole(online, roleId0);
			spec.send(message(10));
			spec.quietWhenAbsent(true).timeout(1000);
			spec.send(message(11));
			first.expect(10);
			first.expect(11);

			Assertions.assertEquals(Procedure.Success, server0.getZeze().newProcedure(() -> {
				var s = OnlineSpec.ofRole(online, roleId0);
				s.quietWhenAbsent(false).send(message(12));
				s.quietWhenAbsent(true).send(message(13));
				return Procedure.Success;
			}, "testFreeze").call());
			first.expect(12);
			first.expect(13);
			assertQuietOptionFrozen(server0.getZeze(), online);
			first.drain(online, roleId0);
			second.drain(online, roleId1);
			Assertions.assertTrue(transmitted.isEmpty());

			ZezexTestEnv.logout(client0, roleId0);
			ZezexTestEnv.logout(client1, roleId1);
		} catch (Throwable e) { // rethrow
			logger.error("", e);
			throw e;
		} finally {
			env.stopAll();
		}
	}
}
