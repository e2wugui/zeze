package Zeze.Arch;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Builtin.Online.BLink;
import Zeze.Builtin.Online.BNotify;
import Zeze.Builtin.Online.Login;
import Zeze.Builtin.Online.Logout;
import Zeze.Builtin.Online.ReLogin;
import Zeze.Net.Protocol;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import Zeze.Util.EventDispatcher;
import Zeze.Util.TaskSpec;
import harness.Fast;
import harness.FastServerIds;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestOnlineLoginHandoff {

	private static final AtomicInteger NEXT_SERVER_ID =
			new AtomicInteger(FastServerIds.TEST_ONLINE_LOGIN_HANDOFF);
	private static final long LOGIN_REJECTED = 123_456;

	@ParameterizedTest(name = "{displayName} relogin={0}")
	@ValueSource(booleans = {false, true})
	public void loginWithoutOldSessionCompletesDirectly(boolean relogin) throws Exception {
		verifyDirectLogin(relogin);
	}

	@ParameterizedTest(name = "{displayName} relogin={0}")
	@ValueSource(booleans = {false, true})
	public void loginCommitsOldLogoutBeforeStartingNewLogin(boolean relogin) throws Exception {
		verifyOrdinaryHandoff(relogin);
	}

	@ParameterizedTest(name = "{displayName} relogin={0}")
	@ValueSource(booleans = {false, true})
	public void loginPreservesRivalSessionWhenCompletionTransactionRedoes(boolean relogin) throws Exception {
		verifyRivalLogin(relogin, false);
	}

	@ParameterizedTest(name = "{displayName} relogin={0}")
	@ValueSource(booleans = {false, true})
	public void loginContinuesWhenAnotherClientChangesAccountVersion(boolean relogin) throws Exception {
		verifyRivalLogin(relogin, true);
	}

	@ParameterizedTest(name = "{displayName} relogin={0}")
	@ValueSource(booleans = {false, true})
	public void failedLoginKeepsCommittedOldLogout(boolean relogin) throws Exception {
		verifyLoginFailure(relogin);
	}

	@ParameterizedTest(name = "{displayName} relogin={0}")
	@ValueSource(booleans = {false, true})
	public void loginPreparationRedoDoesNotPublishAbortedLogout(boolean relogin) throws Exception {
		verifyPreparationRedo(relogin);
	}

	@ParameterizedTest(name = "{displayName} relogin={0}")
	@ValueSource(booleans = {false, true})
	public void loginPreparationRedoDoesNotLogOutNewerGeneration(boolean relogin) throws Exception {
		verifyPreparationSuperseded(relogin);
	}

	@ParameterizedTest(name = "{displayName} relogin={0}")
	@ValueSource(booleans = {false, true})
	public void loginRejectsNestedTransactionBeforeChangingSession(boolean relogin) throws Exception {
		verifyNestedRejection(relogin, false);
	}

	@ParameterizedTest(name = "{displayName} relogin={0}")
	@ValueSource(booleans = {false, true})
	public void loginRejectsCommitCallbackBeforeChangingSession(boolean relogin) throws Exception {
		verifyNestedRejection(relogin, true);
	}

	@ParameterizedTest(name = "{displayName} relogin={0}")
	@ValueSource(booleans = {false, true})
	public void crossServerLoginDoesNotTriggerSpuriousLocalRemove(boolean relogin) throws Exception {
		verifyCrossServerHandoffNoSpuriousLocalRemove(relogin);
	}

	private static void verifyDirectLogin(boolean relogin) throws Exception {
		try (var env = new ArchOnlineTestEnv(NEXT_SERVER_ID.getAndIncrement())) {
			var logouts = new AtomicInteger();
			env.online.getLogoutEvents().add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> {
				logouts.incrementAndGet();
				return Procedure.Success;
			});
			var session = env.session(2, "");
			var rpc = request(env, session, relogin, ArchOnlineTestEnv.CLIENT_ID);
			assertEquals(Procedure.Success, invoke(env, rpc));
			assertEquals(0, logouts.get());
			assertEquals(1, env.online.getLoginTimes());
			assertEquals(1, session.replies.stream().filter(reply -> reply == rpc).count());
			assertActive(env, ArchOnlineTestEnv.CLIENT_ID, 1, 2);
		}
	}

	private static void verifyOrdinaryHandoff(boolean relogin) throws Exception {
		try (var env = new ArchOnlineTestEnv(NEXT_SERVER_ID.getAndIncrement())) {
			env.seedLogin(1, 0, 0);
			var committedLogouts = new AtomicInteger();
			env.online.getLogoutEvents().add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> {
				Transaction.whileCommit(committedLogouts::incrementAndGet);
				return Procedure.Success;
			});
			var committedLogins = new AtomicInteger();
			var wrongBranch = new AtomicInteger();
			var observedLogouts = new AtomicInteger();
			loginEvents(env, !relogin).add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> {
				Transaction.whileCommit(wrongBranch::incrementAndGet);
				return Procedure.Success;
			});
			loginEvents(env, relogin).add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> {
				int seen = committedLogouts.get();
				Transaction.whileCommit(() -> {
					observedLogouts.set(seen);
					committedLogins.incrementAndGet();
				});
				return Procedure.Success;
			});
			var session = env.session(2, "");
			var rpc = request(env, session, relogin, ArchOnlineTestEnv.CLIENT_ID);
			assertEquals(Procedure.Success, invoke(env, rpc));
			assertEquals(1, committedLogouts.get());
			assertEquals(1, committedLogins.get());
			assertEquals(0, wrongBranch.get());
			assertEquals(1, observedLogouts.get(), "Old logout must commit before the new login event");
			assertEquals(1, env.online.getLoginTimes());
			assertEquals(1, session.replies.stream().filter(reply -> reply == rpc).count());
			assertActive(env, ArchOnlineTestEnv.CLIENT_ID, 2, 2);
		}
	}

	private static void verifyRivalLogin(boolean relogin, boolean anotherClient) throws Exception {
		try (var env = new ArchOnlineTestEnv(NEXT_SERVER_ID.getAndIncrement())) {
			env.seedLogin(1, 0, 0);
			var targetThread = Thread.currentThread();
			var committedLogouts = new AtomicInteger();
			var completionAttempts = new AtomicInteger();
			var enterCompletion = new CountDownLatch(1);
			var rivalTask = new AtomicReference<@Nullable Future<Long>>();
			var rivalClient = anotherClient ? "another-client" : ArchOnlineTestEnv.CLIENT_ID;
			var rivalRpc = request(env, env.session(3, ""), false, rivalClient);
			env.online.getLogoutEvents().add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> {
				if (Thread.currentThread() == targetThread) {
					Transaction.whileCommit(() -> {
						committedLogouts.incrementAndGet();
						rivalTask.set(TaskSpec.ofFunc0(() -> {
							assertTrue(enterCompletion.await(5, TimeUnit.SECONDS));
							return invoke(env, rivalRpc);
						}).name("ArchOnlineHandoff.rival").submitNow());
					});
				}
				return Procedure.Success;
			});
			loginEvents(env, relogin).add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> {
				if (Thread.currentThread() == targetThread) {
					completionAttempts.incrementAndGet();
					// The target already read and changed the account row, but owns no commit locks.
					// Let a real rival write commit, forcing the target's completion transaction to redo.
					enterCompletion.countDown();
					var rival = rivalTask.get();
					assertNotNull(rival);
					assertEquals(Procedure.Success, rival.get(5, TimeUnit.SECONDS));
				}
				return Procedure.Success;
			});
			var session = env.session(2, "");
			var rpc = request(env, session, relogin, ArchOnlineTestEnv.CLIENT_ID);
			try {
				var result = invoke(env, rpc);
				assertEquals(1, committedLogouts.get(), "A request must not log out the rival that superseded it");
				if (anotherClient) {
					assertEquals(Procedure.Success, result);
					assertTrue(completionAttempts.get() >= 2, "The completion must genuinely redo after the rival write");
					assertEquals(1, session.replies.stream().filter(reply -> reply == rpc).count());
					assertActive(env, ArchOnlineTestEnv.CLIENT_ID, 3, 2);
					assertActive(env, rivalClient, 2, 3);
					assertEquals(2, env.online.getLoginTimes());
				} else {
					assertEquals(env.online.errorCode(Online.ResultCodeLoginSuperseded), result);
					assertEquals(1, completionAttempts.get(), "The redo must stop before invoking another login event");
					assertTrue(session.replies.isEmpty(), "Aborted completion must not publish a success response");
					assertActive(env, ArchOnlineTestEnv.CLIENT_ID, 2, 3);
					assertEquals(1, env.online.getLoginTimes());
				}
			} finally {
				enterCompletion.countDown();
				var rival = rivalTask.get();
				if (rival != null)
					assertEquals(Procedure.Success, rival.get(5, TimeUnit.SECONDS));
			}
		}
	}

	private static void verifyLoginFailure(boolean relogin) throws Exception {
		try (var env = new ArchOnlineTestEnv(NEXT_SERVER_ID.getAndIncrement())) {
			env.seedLogin(1, 0, 0);
			var committedLogouts = new AtomicInteger();
			env.online.getLogoutEvents().add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> {
				Transaction.whileCommit(committedLogouts::incrementAndGet);
				return Procedure.Success;
			});
			loginEvents(env, relogin).add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> LOGIN_REJECTED);
			var session = env.session(2, "");
			var rpc = request(env, session, relogin, ArchOnlineTestEnv.CLIENT_ID);
			assertEquals(LOGIN_REJECTED, invoke(env, rpc));
			assertEquals(1, committedLogouts.get());
			assertEquals(0, env.online.getLoginTimes());
			assertTrue(session.replies.isEmpty());
			env.run("verifyCommittedLogoutAfterLoginFailure", () -> {
				var account = env.online.getOnline(ArchOnlineTestEnv.ACCOUNT);
				assertNotNull(account);
				var login = account.getLogins().get(ArchOnlineTestEnv.CLIENT_ID);
				assertNotNull(login);
				assertEquals(1, login.getLoginVersion());
				assertEquals(1, login.getLogoutVersion());
				assertEquals(AbstractOnline.eOffline, login.getLink().getState());
				assertNull(env.online._tlocal.get(ArchOnlineTestEnv.ACCOUNT));
				return Procedure.Success;
			});
		}
	}

	private static void verifyPreparationRedo(boolean relogin) throws Exception {
		try (var env = new ArchOnlineTestEnv(NEXT_SERVER_ID.getAndIncrement())) {
			env.seedLogin(1, 0, 0);
			var targetThread = Thread.currentThread();
			var compete = new AtomicBoolean(true);
			var committedTargetLogouts = new AtomicInteger();
			var rivalLogout = env.attach(new Logout(), env.session(1, ArchOnlineTestEnv.CLIENT_ID));
			env.online.getLogoutEvents().add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> {
				if (Thread.currentThread() == targetThread) {
					Transaction.whileCommit(committedTargetLogouts::incrementAndGet);
					if (compete.getAndSet(false)) {
						var rival = TaskSpec.ofFunc0(() -> env.zeze.newProcedure(
								() -> env.online.ProcessLogoutRequest(rivalLogout), "ArchOnlineHandoff.rivalLogout").call())
								.submitNow();
						assertEquals(Procedure.Success, rival.get(5, TimeUnit.SECONDS));
					}
				}
				return Procedure.Success;
			});
			var session = env.session(2, "");
			var rpc = request(env, session, relogin, ArchOnlineTestEnv.CLIENT_ID);
			assertEquals(Procedure.Success, invoke(env, rpc),
					"A preparation that redoes into a direct login must not retain an aborted logout continuation");
			assertFalse(compete.get(), "The rival logout must have been arranged");
			assertEquals(0, committedTargetLogouts.get(), "Only the rival logout committed");
			assertEquals(1, session.replies.stream().filter(reply -> reply == rpc).count());
			assertEquals(1, env.online.getLoginTimes());
			assertActive(env, ArchOnlineTestEnv.CLIENT_ID, 2, 2);
		}
	}

	private static void verifyPreparationSuperseded(boolean relogin) throws Exception {
		try (var env = new ArchOnlineTestEnv(NEXT_SERVER_ID.getAndIncrement())) {
			env.seedLogin(1, 0, 0);
			var targetThread = Thread.currentThread();
			var compete = new AtomicBoolean(true);
			var committedTargetLogouts = new AtomicInteger();
			var rivalLogin = request(env, env.session(3, ""), false, ArchOnlineTestEnv.CLIENT_ID);
			env.online.getLogoutEvents().add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> {
				if (Thread.currentThread() == targetThread) {
					Transaction.whileCommit(committedTargetLogouts::incrementAndGet);
					if (compete.getAndSet(false)) {
						var rival = TaskSpec.ofFunc0(() -> invoke(env, rivalLogin)).submitNow();
						assertEquals(Procedure.Success, rival.get(5, TimeUnit.SECONDS));
					}
				}
				return Procedure.Success;
			});
			var session = env.session(2, "");
			var rpc = request(env, session, relogin, ArchOnlineTestEnv.CLIENT_ID);
			assertEquals(env.online.errorCode(Online.ResultCodeLoginSuperseded), invoke(env, rpc));
			assertFalse(compete.get());
			assertEquals(0, committedTargetLogouts.get(), "The preparation redo must preserve the rival generation");
			assertTrue(session.replies.isEmpty());
			assertEquals(1, env.online.getLoginTimes());
			assertActive(env, ArchOnlineTestEnv.CLIENT_ID, 2, 3);
		}
	}

	private static void verifyNestedRejection(boolean relogin, boolean commitCallback) throws Exception {
		try (var env = new ArchOnlineTestEnv(NEXT_SERVER_ID.getAndIncrement())) {
			env.seedLogin(1, 0, 0);
			var session = env.session(2, "");
			var rpc = request(env, session, relogin, ArchOnlineTestEnv.CLIENT_ID);
			var rejected = new AtomicReference<IllegalStateException>();
			env.run("rejectNestedOnlineHandoff", () -> {
				if (commitCallback)
					Transaction.whileCommit(() -> rejected.set(assertThrows(IllegalStateException.class, () -> invoke(env, rpc))));
				else
					assertThrows(IllegalStateException.class, () -> invoke(env, rpc));
				return Procedure.Success;
			});
			if (commitCallback)
				assertNotNull(rejected.get(), "commit callback must run and reject nested login");
			assertTrue(session.replies.isEmpty());
			assertEquals(0, env.online.getLoginTimes());
			assertActive(env, ArchOnlineTestEnv.CLIENT_ID, 1, 1);
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	public void returningLoginReplacesStaleLocalOnlyAfterSuccessfulRemoval(boolean relogin) throws Exception {
		try (var env = new ArchOnlineTestEnv(FastServerIds.takeoverPoolNext())) {
			var account = ArchOnlineTestEnv.ACCOUNT;
			var client = ArchOnlineTestEnv.CLIENT_ID;
			var removes = new AtomicInteger();
			env.online.getLocalRemoveEvents().add(EventDispatcher.Mode.RunEmbed, (sender, arg) ->
					removes.incrementAndGet() == 1 ? LOGIN_REJECTED : Procedure.Success);
			env.seedLogin(1, 0, 0);
			env.run("remoteLogoutMissedLocal", () -> {
				env.online.setLocalBean(account, client, "old", new BNotify());
				var login = env.online.getOrAddOnline(account).getLogins().getOrAdd(client);
				login.setLogoutVersion(1);
				login.setLink(new BLink(ArchOnlineTestEnv.LINK_NAME, 1, AbstractOnline.eOffline));
				return 0;
			});
			assertEquals(LOGIN_REJECTED, invoke(env, request(env, env.session(2, ""), relogin, client)));
			env.run("failedRemovalRolledBack", () -> {
				assertNotNull(env.online.getLocalBean(account, client, "old"));
				assertEquals(AbstractOnline.eOffline, env.online.getState(account, client));
				return 0;
			});
			assertEquals(0, invoke(env, request(env, env.session(3, ""), relogin, client)));
			assertEquals(2, removes.get());
			assertActive(env, client, 2, 3);
			env.run("freshLocal", () -> {
				assertNull(env.online.getLocalBean(account, client, "old"));
				return 0;
			});
		}
	}

	private static void verifyCrossServerHandoffNoSpuriousLocalRemove(boolean relogin) throws Exception {
		try (var env = new ArchOnlineTestEnv(NEXT_SERVER_ID.getAndIncrement())) {
			var directService = new ProviderDirectService("ArchOnlineHandoff.direct", env.zeze);
			var field = ProviderApp.class.getDeclaredField("providerDirectService");
			field.setAccessible(true);
			field.set(env.online.providerApp, directService);
			try {
				int remoteServerId = env.zeze.getConfig().getServerId() + 1000;
				env.run("seedRemoteOnlineWithoutLocal", () -> {
					var row = env.online.getOrAddOnline(ArchOnlineTestEnv.ACCOUNT);
					row.setAccount(ArchOnlineTestEnv.ACCOUNT);
					row.setLastLoginVersion(1);
					var login = row.getLogins().getOrAdd(ArchOnlineTestEnv.CLIENT_ID);
					login.setLoginVersion(1);
					login.setServerId(remoteServerId);
					login.setLink(new BLink(ArchOnlineTestEnv.LINK_NAME, 1L, AbstractOnline.eLogined));
					return Procedure.Success;
				});
				var localRemoves = new AtomicInteger();
				env.online.getLocalRemoveEvents().add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> {
					localRemoves.incrementAndGet();
					return Procedure.Success;
				});
				var session = env.session(2, "");
				var rpc = request(env, session, relogin, ArchOnlineTestEnv.CLIENT_ID);
				assertEquals(Procedure.Success, invoke(env, rpc));
				assertEquals(0, localRemoves.get(),
						"Cross-server handoff must not fabricate local state or fire localRemoveEvents on the new server");
				assertEquals(1, env.online.getLoginTimes());
				assertEquals(1, session.replies.stream().filter(reply -> reply == rpc).count());
				assertActive(env, ArchOnlineTestEnv.CLIENT_ID, 2, 2);
			} finally {
				directService.stop();
			}
		}
	}

	private static EventDispatcher loginEvents(ArchOnlineTestEnv env, boolean relogin) {
		return relogin ? env.online.getReloginEvents() : env.online.getLoginEvents();
	}

	private static Protocol<?> request(ArchOnlineTestEnv env, ArchOnlineTestEnv.Session session,
			boolean relogin, String clientId) {
		if (relogin) {
			var rpc = env.attach(new ReLogin(), session);
			rpc.Argument.setClientId(clientId);
			return rpc;
		}
		var rpc = env.attach(new Login(), session);
		rpc.Argument.setClientId(clientId);
		return rpc;
	}

	private static long invoke(ArchOnlineTestEnv env, Protocol<?> rpc) {
		return rpc instanceof Login login
				? env.online.ProcessLoginRequest(login)
				: env.online.ProcessReLoginRequest((ReLogin)rpc);
	}

	private static void assertActive(ArchOnlineTestEnv env, String clientId, long version, long linkSid) {
		env.run("verifyActiveLoginHandoff", () -> {
			var login = env.online.getLogin(ArchOnlineTestEnv.ACCOUNT, clientId);
			assertNotNull(login);
			assertEquals(version, login.getLoginVersion());
			assertEquals(AbstractOnline.eLogined, login.getLink().getState());
			assertEquals(ArchOnlineTestEnv.LINK_NAME, login.getLink().getLinkName());
			assertEquals(linkSid, login.getLink().getLinkSid());
			var local = env.online._tlocal.get(ArchOnlineTestEnv.ACCOUNT);
			assertNotNull(local);
			var localLogin = local.getLogins().get(clientId);
			assertNotNull(localLogin);
			assertEquals(version, localLogin.getLoginVersion());
			return Procedure.Success;
		});
	}
}
