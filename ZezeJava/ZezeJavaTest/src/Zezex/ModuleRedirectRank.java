package Zezex;

import java.util.Objects;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.AfterEach;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import Game.Rank.ModuleRank;
import Zeze.Arch.RedirectFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import Game.App;
import Zeze.Transaction.Procedure;
import Zeze.Util.IntHashSet;

@SuppressWarnings("NewClassNamingConvention")
public class ModuleRedirectRank {
	private App app1;
	private App app2;

	@BeforeEach
	protected void setUp() throws Exception {
		app1 = App.create(new String[]{"-ServerId", "30"});
		app2 = App.create(new String[]{"-ServerId", "31", "-ProviderDirectPort", "20002"});

		app1.start();
		app2.start();
		harness.TestEnv.waitServerRegistered(app1.Zeze, 30, 31);
		harness.TestEnv.waitServerRegistered(app2.Zeze, 30, 31);
	}

	@AfterEach
	protected void tearDown() throws Exception {
		if (app2 != null)
			assertAll(app2::stopBeforeModules, app1::stopBeforeModules, app2::stop, app1::stop);
		else if (app1 != null)
			app1.stop();
	}

	@Test
	public void testRedirect() throws Exception {
		var rank = app1.Game_Rank;
		checkServer(rank, 30, 111);
		checkServer(rank, 31, 222);
		checkServer(rank, 30, 333);
		checkServer(rank, 31, 444);
		checkHash(rank, 127366, 30, 555);
		checkHash(rank, 100, 31, 666);
		checkHash(rank, 127366, 30, 777);
		checkHash(rank, 100, 31, 888);
		checkBroadcast(rank);
		assertNull(beanResult(rank, true));
		assertNull(beanResult(rank, null));
		assertNotNull(beanResult(rank, false));
	}

	private static <T> T callback(RedirectFuture<T> request) throws Exception {
		var received = new CompletableFuture<T>();
		request.then((result, error) -> {
			if (error == null)
				received.complete(result);
			else
				received.completeExceptionally(error);
		});
		return received.get(30, TimeUnit.SECONDS);
	}

	private static void checkServer(ModuleRank rank, int server, int input) throws Exception {
		var result = callback(rank.TestToServer(server, input));
		assertEquals(input, result.getOut());
		assertEquals(server, result.getServerId());
	}

	private static void checkHash(ModuleRank rank, int key, int server, int input) throws Exception {
		var hash = Zeze.Serialize.ByteBuffer.calc_hashnr(key);
		var result = callback(rank.TestHash(hash, input));
		assertEquals(hash, result.getHash());
		assertEquals(input, result.getOut());
		assertEquals(server, result.getServerId());
	}

	private static Object beanResult(ModuleRank rank, Boolean input) throws Exception {
		var request = rank.TestToServerBeanResult(30, input);
		var value = request.get(30, TimeUnit.SECONDS);
		// 先完成，再订阅。即使结果为 null 也必须触发成功回调。
		var received = new CompletableFuture<Object>();
		request.onSuccess(received::complete).onFail(received::completeExceptionally);
		assertSame(value, received.get(30, TimeUnit.SECONDS));
		return value;
	}

	private static void checkBroadcast(ModuleRank rank) throws Exception {
		var done = new CompletableFuture<Void>();
		var hashes = new IntHashSet();
		rank.TestToAll(6, 12345).onResult(r -> {
			try {
				int h = r.getHash();
				assertTrue(h >= 0 && h < 6, "hash=" + h);
				assertTrue(hashes.add(h), "duplicate hash=" + h);
				boolean failed = h == 2 || h == 3;
				assertEquals(failed ? Procedure.Exception : Procedure.Success, r.getResultCode(), "hash=" + h);
				assertEquals(failed ? 0 : 12345, r.out, "hash=" + h);
			} catch (Throwable error) {
				done.completeExceptionally(error);
			}
		}).onAllDone(ctx -> {
			try {
				assertFalse(ctx.isTimeout());
				assertEquals(6, hashes.size());
				var results = ctx.getAllResults();
				assertEquals(6, results.size());
				for (int h = 0; h < 6; h++) {
					var result = Objects.requireNonNull(results.get(h));
					assertEquals(h == 2 || h == 3 ? Procedure.Exception : Procedure.Success,
							result.getResultCode(), "hash=" + h);
				}
				done.complete(null);
			} catch (Throwable error) {
				done.completeExceptionally(error);
			}
		});
		done.get(30, TimeUnit.SECONDS);

		var empty = new CompletableFuture<Integer>();
		rank.TestToAll(0, 12345).onAllDone(ctx ->
				empty.complete(ctx.isCompleted() && !ctx.isTimeout() ? ctx.getAllResults().size() : -1));
		assertEquals(0, empty.get(30, TimeUnit.SECONDS));
	}
}
