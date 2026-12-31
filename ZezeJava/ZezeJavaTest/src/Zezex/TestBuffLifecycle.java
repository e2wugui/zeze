package Zezex;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import Game.Buf.BBuf;
import Game.Buf.BBufExtra;
import Game.Buf.BufExtra;
import Zeze.Transaction.Procedure;
import Zeze.Util.Task;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import static org.junit.jupiter.api.Assertions.*;

@Isolated
public class TestBuffLifecycle {
	private static BufExtra buff(int id, long duration) {
		var bean = new BBuf();
		bean.setId(id);
		bean.setAttachTime(System.currentTimeMillis());
		bean.setContinueTime(duration);
		bean.setExtra(new BBufExtra());
		return new BufExtra(bean, bean.getExtra_Game_Buf_BBufExtra());
	}

	@Test
	void expiryUsesOwningServerAndPreservesReplacement() throws Exception {
		Task.tryInitThreadPool();
		var env = new ZezexTestEnv();
		try {
			env.prepareNewEnvironment(0, 1, 2);
			var first = env.servers.getFirst();
			var second = env.servers.getLast();
			long shared = 200001L;
			assertEquals(Procedure.Success, first.Zeze.newProcedure(() -> {
				first.Game_Buf.getBufs(shared).attach(buff(3, 500));
				return Procedure.Success;
			}, "firstOwner").call());
			assertEquals(Procedure.Success, second.Zeze.newProcedure(() -> {
				var bufs = second.Game_Buf.getBufs(shared);
				assertNotNull(bufs.getBuf(3));
				bufs.attach(buff(3, 60_000));
				return Procedure.Success;
			}, "replaceOnSecondServer").call());
			assertEquals(Procedure.Success, second.Zeze.newProcedure(() -> {
				second.Game_Buf.getBufs(shared).attach(buff(4, 800));
				var record = Objects.requireNonNull(second.Game_Buf.getTbufsReadOnly().getReadOnly(shared));
				var buf = Objects.requireNonNull(record.getBufsReadOnly().get(4));
				var oldId = buf.getExpiryTimerId();
				assertTrue(second.Zeze.getTimer().cancel(oldId));
				assertNotEquals(oldId, buf.getExpiryTimerId());
				return Procedure.Success;
			}, "recoverCancelledExpiry").call());
			awaitExpiry(first, shared, 3, 4);
			for (var server : env.servers) {
				long roleId = 100000L + server.Zeze.getConfig().getServerId();
				assertSame(server, server.Game_Buf.App);
				assertEquals(Procedure.Success, server.Zeze.newProcedure(() -> {
					var bufs = server.Game_Buf.getBufs(roleId);
					bufs.attach(buff(1, 1));
					bufs.attach(buff(1, 60_000));
					bufs.attach(buff(2, 50));
					return Procedure.Success;
				}, "attachBuffs").call());

				awaitExpiry(server, roleId, 1, 2);
			}
		} finally {
			env.stopAll();
		}
	}

	private static void awaitExpiry(Game.App server, long roleId, int kept, int expired) throws Exception {
		var done = new AtomicBoolean();
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		do {
			assertEquals(Procedure.Success, server.Zeze.newProcedure(() -> {
				var bufs = server.Game_Buf.getBufs(roleId);
				assertNotNull(bufs.getBuf(kept));
				done.set(bufs.getBuf(expired) == null);
				if (done.get())
					bufs.detach(kept);
				return Procedure.Success;
			}, "checkBuffs").call());
			if (done.get())
				return;
			Thread.sleep(20);
		} while (System.nanoTime() < deadline);
		fail("Buff did not expire");
	}
}
