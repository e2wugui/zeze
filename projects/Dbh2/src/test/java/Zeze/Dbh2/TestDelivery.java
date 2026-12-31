package Zeze.Dbh2;

import Zeze.Builtin.Dbh2.*;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Raft.RaftRpc;
import Zeze.Transaction.EmptyBean;
import Zeze.Util.*;
import java.nio.file.Path;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Timeout(20)
public class TestDelivery {
	CommitRocks rocks;
	CommitRocks.CoordinatorHost host;
	Dbh2Agent agent;

	@BeforeEach void setup(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var c = new Dbh2Config();
		c.setCommitRocksHome(home.resolve("commit").toString());
		host = mock(CommitRocks.CoordinatorHost.class);
		agent = mock(Dbh2Agent.class);
		when(host.getDbh2Config()).thenReturn(c);
		var ids = new AtomicLong();
		when(host.nextTransactionId("m")).thenAnswer(i -> ids.incrementAndGet());
		when(host.openBucket(anyString())).thenReturn(agent);
		when(agent.prepareBatch(any())).thenAnswer(i -> {
			var prepared = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data,EmptyBean.Data>>();
			prepared.setResult(new PrepareBatch());
			return prepared;
		});
		rocks = new CommitRocks(host, 0);
	}

	CommitRocks.CommitDecision decide(String... names) {
		var b = new BPrepareBatches.Data();
		for (String name : names)
			b.getDatas().put(name, new BPrepareBatch.Data("m", "db", name, name.hashCode(), 1L, null));
		return rocks.commitDecide("localhost", 1, b);
	}
	void reopen() throws Exception {
		rocks.close();
		rocks = new CommitRocks(host, 0);
		rocks.start();
	}
	@AfterEach void cleanup() { rocks.close(); }

	@Test void fencedRecovery() throws Exception {
		String f = Zeze.Transaction.LeaseFence.TABLE_NAME;
		decide("slow", f);
		decide("slow", f);
		decide("healthy", f);
		rocks.close();
		rocks = new CommitRocks(host, 0);
		var field = CommitRocks.class.getDeclaredField("inFlightTids");
		field.setAccessible(true);
		var active = (java.util.Set<Long>)field.get(rocks);
		active.add(3L);
		var occupied = new CountDownLatch(2);
		var sent = new CountDownLatch(1);
		var fence = mock(Dbh2Agent.class);
		when(host.openBucket(f)).thenReturn(fence);
		var responses = new ConcurrentLinkedQueue<TaskCompletionSource<RaftRpc<BBatchTid.Data,EmptyBean.Data>>>();
		when(agent.commitBatch(anyLong())).thenAnswer(i -> {
			var reply = new TaskCompletionSource<RaftRpc<BBatchTid.Data,EmptyBean.Data>>();
			if ((long)i.getArgument(0)==3L) {
				sent.countDown();
				reply.setResult(new CommitBatch());
			} else {
				responses.add(reply);
				occupied.countDown();
			}
			return reply;
		});
		when(fence.commitBatch(anyLong())).thenAnswer(i -> {
			var reply = new TaskCompletionSource<RaftRpc<BBatchTid.Data,EmptyBean.Data>>();
			reply.setResult(new CommitBatch());
			return reply;
		});
		var a = rocks.redoTimer();
		try {
			assertTrue(occupied.await(5,TimeUnit.SECONDS));
			active.remove(3L);
			var b = rocks.redoTimer();
			assertTrue(sent.await(3, TimeUnit.SECONDS));
			for (var task : b) {
				if (!a.contains(task))
					task.get(3, TimeUnit.SECONDS);
			}
			verify(fence).commitBatch(3L);
			verify(fence, never()).commitBatch(1L);
			verify(fence, never()).commitBatch(2L);
			for(var r:responses) r.setResult(new CommitBatch());

			for(var t:a)t.get(5,TimeUnit.SECONDS);
			for(var t:b)t.get(5,TimeUnit.SECONDS);
			verify(fence).commitBatch(1L);
			verify(fence).commitBatch(2L);
		} finally { for (var r:responses) if(!r.isDone()) r.setResult(new CommitBatch()); }
	}
	@Test void interruptedDelivery() throws Exception {
		var d = decide("a");
		var sent = new CountDownLatch(1);
		var count = new AtomicInteger();
		when(agent.commitBatch(anyLong())).thenAnswer(i -> {
			var reply = new TaskCompletionSource<RaftRpc<BBatchTid.Data,EmptyBean.Data>>();
			if (count.incrementAndGet()==1) sent.countDown();
			else reply.setResult(new CommitBatch());
			return reply;
		});
		var task = new FutureTask<Boolean>(() -> {
			assertThrows(RuntimeException.class, () -> rocks.commitDeliver(d));
			return Thread.currentThread().isInterrupted();
		});
		var t = new Thread(task);
		t.start();
		assertTrue(sent.await(3,TimeUnit.SECONDS));
		t.interrupt();
		assertTrue(task.get(4,TimeUnit.SECONDS));
		for (var pending : rocks.redoTimer())
			pending.get(5, TimeUnit.SECONDS);
		assertNull(rocks.queryForTest(1));
		assertEquals(2,count.get());
	}
}
