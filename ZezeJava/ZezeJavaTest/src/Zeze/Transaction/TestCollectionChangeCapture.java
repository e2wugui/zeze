package Zeze.Transaction;

import static org.junit.jupiter.api.Assertions.*;

import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.NioByteBuffer;
import Zeze.Transaction.Collections.Collection;
import Zeze.Transaction.Collections.CollectionTxnLog;
import Zeze.Transaction.Logs.LogInt;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import demo.Module1.tflush;
import harness.Fast;
import org.junit.jupiter.api.Test;

/** Consumer selection must preserve state, rollback, and complete replay across retries. */
@Fast
public class TestCollectionChangeCapture {
	private static List<Collection> collections(BValue root) {
		return List.of(root.getMap15(), root.getMap41(), root.getSortedmap1(), root.getSortedmap2(),
			root.getList30(), root.getList9(), root.getSet10());
	}

	private static void write(BValue root, int value) {
		root.setInt_1(value);
		root.getMap15().clear();
		root.getMap15().put(1L, (long)value);
		var mapItem = new BSimple();
		mapItem.setInt_1(value);
		root.getMap41().clear();
		root.getMap41().put(1L, mapItem);
		root.getSortedmap1().clear();
		root.getSortedmap1().put(1, value);
		var sortedItem = new BSimple();
		sortedItem.setInt_1(value);
		root.getSortedmap2().clear();
		root.getSortedmap2().put(1, sortedItem);
		root.getList30().clear();
		root.getList30().add(value);
		var listItem = new demo.Bean1();
		listItem.setV1(value);
		root.getList9().clear();
		root.getList9().add(listItem);
		root.getSet10().clear();
		root.getSet10().add(value);
	}

	private static void verify(BValue root, int value) {
		assertEquals(value, root.getInt_1());
		assertEquals(value, root.getMap15().get(1L));
		var mapItem = root.getMap41().get(1L);
		assertNotNull(mapItem);
		assertEquals(value, mapItem.getInt_1());
		assertEquals(value, root.getSortedmap1().get(1));
		var sortedItem = root.getSortedmap2().get(1);
		assertNotNull(sortedItem);
		assertEquals(value, sortedItem.getInt_1());
		assertEquals(List.of(value), root.getList30());
		assertEquals(value, root.getList9().get(0).getV1());
		assertEquals(java.util.Set.of(value), root.getSet10());
	}

	private static void verifyCapture(BValue root, boolean capture) {
		var txn = transaction();
		for (var source : collections(root)) {
			var log = (CollectionTxnLog<?>)txn.getLog(source.changeLogKey());
			assertNotNull(log);
			assertFalse(log instanceof Change);
			assertEquals(capture, log.hasDelta(), source.getClass().getSimpleName());
		}
	}

	private static Transaction transaction() {
		var current = Transaction.getCurrent();
		assertNotNull(current);
		return current;
	}

	private static tflush table(Zeze.Application app) {
		var table = (tflush)app.getTable("demo_Module1_tflush");
		assertNotNull(table);
		return table;
	}

	private static BValue existing(tflush table) {
		var root = table.get(1L);
		assertNotNull(root);
		return root;
	}

	private static demo.Bean1 item(int value) {
		var bean = new demo.Bean1();
		bean.setV1(value);
		return bean;
	}

	@Test
	public void randomRecordReplayMatchesCommittedSnapshots() throws Exception {
		var app = Map2TestSupport.newApp("randomRecordReplay");
		try {
			var table = table(app);
			var written = new AtomicReference<TransactionLog>();
			var before = new AtomicReference<BValue>();
			var payload = new AtomicReference<byte[]>();
			var secondPayload = new AtomicReference<byte[]>();
			table.getChangeListenerMap().addListener((key, record) -> {
				if (record.getState() != Changes.Record.Edit)
					return;
				var root = java.util.Objects.requireNonNull(record.getBeanChange());
				var count = new AtomicInteger();
				root.forEachVariable(field -> {
					assertSame(field, record.getVariableChange(field.getVariableId()));
					count.incrementAndGet();
				});
				assertEquals(root.getVariableCount(), count.get());
				var out = ByteBuffer.Allocate();
				record.encode(out);
				secondPayload.set(out.Copy());
			});
			table.getChangeListenerMap().addListener((key, record) -> {
				var out = ByteBuffer.Allocate();
				record.encode(out);
				if (record.getState() == Changes.Record.Edit) {
					var log = java.util.Objects.requireNonNull(record.getBeanChange());
					assertFalse(log instanceof TransactionLog);
					var field = assertInstanceOf(LogInt.class, record.getVariableChange(1));
					assertSame(written.getAndSet(null), field);
					assertEquals(before.get().getInt_1() + 1, field.value);
					TestNativeDeltaBoundaries.checkDelta(log, input -> before.get().copy().applyDelta(input));
				}
				payload.set(out.Copy());
			});
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var root = table.getOrAdd(1L);
				write(root, 1);
				root.getDynamic14().setBean(item(1));
				return Procedure.Success;
			}, "seed").call());
			var random = new Random(598);
			var after = new AtomicReference<BValue>();
			for (int round = 0; round < 64; round++) {
				int step = round + 2;
				payload.set(null);
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					var root = existing(table);
					before.set(root.copy());
					root.setInt_1(step);
					written.set(transaction().getLog(root.objectId() + 1));
					root.getMap15().put(1L, (long)step);
					root.getSortedmap1().put(1, step);
					var list = root.getList30();
					var beans = root.getList9();
					// 旧元素先编辑，再移到新下标。
					beans.get(0).setV1(step);
					beans.add(0, item(-step));
					if (step % 3 == 0)
						root.getDynamic14().setBean(item(step));
					else
						((demo.Bean1)root.getDynamic14().getBean()).setV1(step);
					for (int i = 0; i < 32; i++) {
						int k = random.nextInt(6);
						int v = random.nextInt();
						switch (random.nextInt(14)) {
						case 0 -> list.add(random.nextInt(list.size() + 1), v);
						case 1 -> list.addAll(List.of(v, 0, -v));
						case 2 -> {
							if (!list.isEmpty()) list.set(random.nextInt(list.size()), v);
						}
						case 3 -> {
							if (!list.isEmpty()) list.remove(random.nextInt(list.size()));
						}
						case 4 -> list.clear();
						case 5 -> beans.add(random.nextInt(beans.size() + 1), item(v));
						case 6 -> beans.set(random.nextInt(beans.size()), item(v));
						case 7 -> {
							if (beans.size() > 1) beans.remove(random.nextInt(beans.size()));
						}
						case 8 -> beans.get(random.nextInt(beans.size())).setV1(v);
						case 9 -> root.getMap41().getOrAdd((long)k).setInt_1(v);
						case 10 -> root.getSortedmap2().getOrAdd(k).setInt_1(v);
						case 11 -> {
							root.getMap41().remove((long)k);
							root.getSortedmap2().remove(k);
						}
						case 12 -> root.getSet10().add(k);
						case 13 -> root.getSet10().remove(k);
						}
					}
					return Procedure.Success;
				}, "edit").call());
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					after.set(existing(table).copy());
					return Procedure.Success;
				}, "snapshot").call());
				var bytes = payload.get();
				assertNotNull(bytes);
				assertArrayEquals(bytes, secondPayload.getAndSet(null));
				for (var input : new IByteBuffer[]{ByteBuffer.Wrap(bytes), NioByteBuffer.Wrap(bytes)}) {
					var target = before.get().copy();
					assertSame(target, table.applyChange(target, input));
					assertTrue(input.isEmpty());
					assertEquals(after.get(), target, "round " + round);
				}
			}
		} finally {
			app.stop();
		}
	}

	private static <K> Map<K, BSimple> lazyMap(K key) {
		return new AbstractMap<>() {
			@Override
			public Set<Entry<K, BSimple>> entrySet() {
				var value = new BSimple();
				value.setInt_1(7);
				return Set.of(Map.entry(key, value));
			}
		};
	}

	private static List<Integer> batchValues(BValue root) {
		var mapItem = root.getMap41().get(1L);
		var sortedItem = root.getSortedmap2().get(1);
		assertNotNull(mapItem);
		assertNotNull(sortedItem);
		return List.of(root.getList9().get(0).getV1(), mapItem.getInt_1(), sortedItem.getInt_1());
	}

	@Test
	public void lazyBatchValuesParticipateInSavepointsAndReplay() throws Exception {
		for (boolean capture : new boolean[]{false, true}) {
			var app = Map2TestSupport.newApp("lazyBatch" + capture);
			try {
				var table = table(app);
				var follower = new BValue();
				var callbacks = new AtomicInteger();
				if (capture) {
					table.getChangeListenerMap().addListener((key, record) -> {
						if (record.getState() != Changes.Record.Edit)
							return;
						var bb = ByteBuffer.Allocate();
						var log = record.getBeanChange();
						assertNotNull(log);
						log.encode(bb);
						follower.applyDelta(bb);
						assertTrue(bb.isEmpty());
						callbacks.incrementAndGet();
					});
				}
				assertEquals(0, app.newProcedure(() -> {
					table.getOrAdd(1L);
					return 0;
				}, "seed").call());
				assertEquals(0, app.newProcedure(() -> {
					var root = existing(table);
					root.getList9().addAll(new AbstractList<demo.Bean1>() {
						@Override
						public demo.Bean1 get(int index) {
							return item(7);
						}

						@Override
						public int size() {
							return 1;
						}
					});
					root.getMap41().putAll(lazyMap(1L));
					root.getSortedmap2().putAll(lazyMap(1));
					var listItem = root.getList9().get(0);
					var mapItem = root.getMap41().get(1L);
					var sortedItem = root.getSortedmap2().get(1);
					assertNotNull(mapItem);
					assertNotNull(sortedItem);
					assertEquals(1, app.newProcedure(() -> {
						listItem.setV1(9);
						mapItem.setInt_1(9);
						sortedItem.setInt_1(9);
						assertEquals(List.of(9, 9, 9), batchValues(root));
						return 1;
					}, "rollback").call());
					assertEquals(List.of(7, 7, 7), batchValues(root));
					assertTrue(listItem.isManaged() && mapItem.isManaged() && sortedItem.isManaged());
					assertSame(root.getList9(), listItem.parent());
					assertSame(root.getMap41(), mapItem.parent());
					assertSame(root.getSortedmap2(), sortedItem.parent());
					assertEquals(1L, mapItem.mapKey());
					assertEquals(1, sortedItem.mapKey());
					return 0;
				}, "batch").call());
				if (capture)
					assertEquals(List.of(7, 7, 7), batchValues(follower));
				assertEquals(0, app.newProcedure(() -> {
					var root = existing(table);
					assertEquals(List.of(7, 7, 7), batchValues(root));
					root.getList9().get(0).setV1(9);
					var mapItem = root.getMap41().get(1L);
					var sortedItem = root.getSortedmap2().get(1);
					assertNotNull(mapItem);
					assertNotNull(sortedItem);
					mapItem.setInt_1(9);
					sortedItem.setInt_1(9);
					return 0;
				}, "commit").call());
				assertEquals(capture ? 2 : 0, callbacks.get());
				if (capture)
					assertEquals(List.of(9, 9, 9), batchValues(follower));
			} finally {
				app.stop();
			}
		}
	}

	@Test
	public void listAndSetBulkOperationsSavepointsAndReplayAgreeInBothCaptureModes() throws Exception {
		for (boolean capture : new boolean[]{false, true}) {
			var app = Map2TestSupport.newApp("collectionBulk" + capture);
			try {
				var table = table(app);
				var follower = new BValue();
				var callbacks = new AtomicInteger();
				if (capture) table.getChangeListenerMap().addListener((key, record) -> {
					if (record.getState() == Changes.Record.Put)
						return;
					var bb = ByteBuffer.Allocate();
					var log = record.getBeanChange();
					assertNotNull(log);
					log.encode(bb);
					follower.applyDelta(bb);
					var root = (BValue)record.getValue();
					assertNotNull(root);
					assertEquals(root.getList30(), follower.getList30());
					assertEquals(root.getList9(), follower.getList9());
					assertEquals(root.getSet10(), follower.getSet10());
					assertTrue(bb.isEmpty());
					callbacks.incrementAndGet();
				});
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					table.getOrAdd(1L);
					return Procedure.Success;
				}, "seed").call());
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					var root = table.getOrAdd(1L);
					var list = root.getList30();
					var beans = root.getList9();
					var set = root.getSet10();
					list.addAll(List.of(1, 2, 1, 3));
					assertTrue(list.removeAll(List.of(1, 9)));
					assertFalse(list.removeAll(List.of(9)));
					list.add(1, 5);
					assertEquals(2, list.set(0, 7));
					assertTrue(list.remove((Integer)3));
					beans.addAll(List.of(item(1), item(2), item(3)));
					beans.set(0, item(7));
					beans.get(1).setV1(9);
					beans.remove(2);
					set.addAll(List.of(1, 2, 3));
					assertTrue(set.addAll(List.of(2, 4)));
					assertFalse(set.addAll(List.of(2, 4)));
					assertTrue(set.removeAll(List.of(1, 99)));
					assertFalse(set.removeAll(List.of(99)));
					assertEquals(1L, app.newProcedure(() -> {
						list.clear();
						beans.clear();
						set.clear();
						return 1L;
					}, "bulkRollback").call());
					assertEquals(List.of(7, 5), list);
					assertEquals(2, beans.size());
					assertEquals(java.util.Set.of(2, 3, 4), set);
					assertEquals(Procedure.Success, app.newProcedure(() -> {
						list.addAll(List.of(5, 11));
						list.removeAll(List.of(5));
						beans.add(1, item(11));
						set.remove(3);
						set.add(11);
						return Procedure.Success;
					}, "bulkNestedCommit").call());
					assertEquals(List.of(7, 11), list);
					assertEquals(List.of(item(7), item(11), item(9)), beans);
					assertEquals(java.util.Set.of(2, 4, 11), set);
					return Procedure.Success;
				}, "bulk").call());
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					var root = existing(table);
					root.getList9().get(0).setV1(13);
					root.getList30().clear();
					root.getList30().add(13);
					root.getSet10().clear();
					return Procedure.Success;
				}, "bulkNextCommit").call());
				assertEquals(capture ? 2 : 0, callbacks.get());
			} finally {
				app.stop();
			}
		}
	}

	@Test
	public void userLogCommitsWithoutEnteringChangeCollection() throws Exception {
		var app = Map2TestSupport.newApp("collectionUserLog");
		try {
			var table = table(app);
			var commits = new AtomicInteger();
			var callbacks = new AtomicInteger();
			table.getChangeListenerMap().addListener((key, record) -> {
				if (record.getState() == Changes.Record.Put)
					return;
				assertNotNull(record.getVariableChange(tflush.VAR_int_1));
				assertNull(record.getVariableChange(Bean.OBJECT_ID_STEP - 1));
				callbacks.incrementAndGet();
			});
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.getOrAdd(1L);
				return Procedure.Success;
			}, "seed").call());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var root = table.getOrAdd(1L);
				root.setInt_1(7);
				transaction().putLog(new TransactionLog() {
					@Override
					public Bean getBelong() {
						return root;
					}

					@Override
					public int getVariableId() {
						return Bean.OBJECT_ID_STEP - 1;
					}

					@Override
					public void commit() {
						commits.incrementAndGet();
					}
				});
				return Procedure.Success;
			}, "userLog").call());
			assertEquals(1, callbacks.get());
			assertEquals(1, commits.get());
		} finally {
			app.stop();
		}
	}

	@Test
	public void untrackedCollectionsPreserveNestedRollbackAndCommit() throws Exception {
		var app = Map2TestSupport.newApp("collectionState");
		try {
			var table = table(app);
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var root = table.getOrAdd(1L);
				write(root, 7);
				verifyCapture(root, false);
				assertEquals(1L, app.newProcedure(() -> {
					write(root, 9);
					verifyCapture(root, false);
					return 1L;
				}, "rollback").call());
				verify(root, 7);
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					write(root, 11);
					verifyCapture(root, false);
					return Procedure.Success;
				}, "nestedCommit").call());
				verify(root, 11);
				verifyCapture(root, false);
				return Procedure.Success;
			}, "untracked").call());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				verify(existing(table), 11);
				return Procedure.Success;
			}, "read").call());
		} finally {
			app.stop();
		}
	}

	@Test
	public void listenerRegisteredWhileCommitStartsWithNextTransaction() throws Exception {
		var app = Map2TestSupport.newApp("collectionWhileCommitListener");
		try {
			var table = table(app);
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.getOrAdd(1L);
				return Procedure.Success;
			}, "seed").call());
			var rounds = new AtomicInteger();
			var callbacks = new AtomicInteger();
			ChangeListener listener = (key, record) -> {
				var bb = ByteBuffer.Allocate();
				var log = record.getBeanChange();
				assertNotNull(log);
				log.encode(bb);
				var follower = new BValue();
				follower.applyDelta(bb);
				verify(follower, 7);
				assertTrue(bb.isEmpty());
				callbacks.incrementAndGet();
			};
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				rounds.incrementAndGet();
				var root = table.getOrAdd(1L);
				write(root, 7);
				verifyCapture(root, false);
				Transaction.whileCommit(() -> table.getChangeListenerMap().addListener(listener));
				return Procedure.Success;
			}, "registerListener").call());
			assertEquals(1, rounds.get());
			assertEquals(0, callbacks.get());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var root = existing(table);
				write(root, 7);
				verifyCapture(root, true);
				return Procedure.Success;
			}, "afterListener").call());
			assertEquals(1, callbacks.get());
		} finally {
			app.stop();
		}
	}

	@Test
	public void rolledBackUntrackedLogsDoNotNotifyWhileCommitListener() throws Exception {
		var app = Map2TestSupport.newApp("collectionRolledBackCapture");
		try {
			var table = table(app);
			var rounds = new AtomicInteger();
			var callbacks = new AtomicInteger();
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				rounds.incrementAndGet();
				var root = table.getOrAdd(1L);
				assertEquals(1L, app.newProcedure(() -> {
					write(root, 7);
					return 1L;
				}, "rollback").call());
				root.setInt_1(11);
				Transaction.whileCommit(() -> table.getChangeListenerMap()
					.addListener((key, record) -> callbacks.incrementAndGet()));
				return Procedure.Success;
			}, "rolledBack").call());
			assertEquals(1, rounds.get());
			assertEquals(0, callbacks.get());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				existing(table).setInt_1(12);
				return Procedure.Success;
			}, "afterRollback").call());
			assertEquals(1, callbacks.get());
		} finally {
			app.stop();
		}
	}

	@Test
	public void listenerRegistrationInsideRunningTransactionIsRejected() throws Exception {
		var app = Map2TestSupport.newApp("collectionRunningListenerRegistration");
		try {
			var table = table(app);
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				write(table.getOrAdd(1L), 7);
				assertThrows(IllegalStateException.class, () -> table.getChangeListenerMap()
					.addListener((key, record) -> { }));
				return Procedure.Success;
			}, "runningListenerRegistration").call());
			assertFalse(table.getChangeListenerMap().hasListener());
		} finally {
			app.stop();
		}
	}

	@Test
	public void concurrentLateListenerSkipsOnlyIncompleteRecordEdits() throws Exception {
		var app = Map2TestSupport.newApp("collectionConcurrentLateListener");
		try {
			var table = table(app);
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.getOrAdd(1L);
				table.getOrAdd(2L);
				return Procedure.Success;
			}, "seed").call());
			var firstWriteCompleted = new CountDownLatch(1);
			var callbackKeys = new CopyOnWriteArrayList<Long>();
			var registration = new FutureTask<Void>(() -> {
				assertTrue(firstWriteCompleted.await(30, TimeUnit.SECONDS));
				table.getChangeListenerMap().addListener((key, record) -> callbackKeys.add((Long)key));
				return null;
			});
			var registrationThread = Thread.ofPlatform().daemon().start(registration);
			try {
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					var first = existing(table);
					write(first, 7);
					verifyCapture(first, false);
					// 子字段沿父链挂接时也会遇到未采集增量的集合。
					java.util.Objects.requireNonNull(first.getMap41().get(1L)).setInt_1(8);
					java.util.Objects.requireNonNull(first.getSortedmap2().get(1)).setInt_1(8);
					first.getList9().get(0).setV1(8);
					firstWriteCompleted.countDown();
					registration.get(30, TimeUnit.SECONDS);
					var second = table.getOrAdd(2L);
					write(second, 9);
					verifyCapture(second, true);
					return Procedure.Success;
				}, "concurrentLateListener").call());
				assertEquals(List.of(2L), callbackKeys);
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					write(existing(table), 11);
					return Procedure.Success;
				}, "afterConcurrentRegistration").call());
				assertEquals(List.of(2L, 1L), callbackKeys);
			} finally {
				firstWriteCompleted.countDown();
				registrationThread.join(TimeUnit.SECONDS.toMillis(30));
			}
		} finally {
			app.stop();
		}
	}

	@Test
	public void concurrentLateListenerStillReceivesWholeRecordPut() throws Exception {
		var app = Map2TestSupport.newApp("collectionLateListenerPut");
		try {
			var table = table(app);
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.getOrAdd(1L);
				return Procedure.Success;
			}, "seed").call());
			var firstWriteCompleted = new CountDownLatch(1);
			var notifications = new CopyOnWriteArrayList<Changes.Record>();
			var registration = new FutureTask<Void>(() -> {
				assertTrue(firstWriteCompleted.await(30, TimeUnit.SECONDS));
				table.getChangeListenerMap().addListener((key, record) -> notifications.add(record));
				return null;
			});
			var registrationThread = Thread.ofPlatform().daemon().start(registration);
			try {
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					var root = existing(table);
					write(root, 7);
					verifyCapture(root, false);
					java.util.Objects.requireNonNull(root.getMap41().get(1L)).setInt_1(8);
					firstWriteCompleted.countDown();
					registration.get(30, TimeUnit.SECONDS);
					var replacement = new BValue();
					write(replacement, 9);
					table.put(1L, replacement);
					return Procedure.Success;
				}, "lateListenerPut").call());
				assertEquals(1, notifications.size());
				var notification = notifications.getFirst();
				assertEquals(Changes.Record.Put, notification.getState());
				verify((BValue)java.util.Objects.requireNonNull(notification.getValue()), 9);
			} finally {
				firstWriteCompleted.countDown();
				registrationThread.join(TimeUnit.SECONDS.toMillis(30));
			}
		} finally {
			app.stop();
		}
	}

	private static BValue replayEdit(String name, Consumer<BValue> change) throws Exception {
		var app = Map2TestSupport.newApp(name);
		try {
			var table = table(app);
			var edit = ByteBuffer.Allocate();
			table.getChangeListenerMap().addListener((key, record) -> {
				if (record.getState() == Changes.Record.Edit)
					record.encode(edit);
			});
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				write(table.getOrAdd(1L), 7);
				return Procedure.Success;
			}, "seed").call());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				change.accept(existing(table));
				return Procedure.Success;
			}, name).call());
			var replica = new BValue();
			write(replica, 7);
			assertSame(replica, table.applyChange(replica, edit));
			return replica;
		} finally {
			app.stop();
		}
	}

	@Test
	public void bulkUpdatesFromMissingEntriesReplayAllChanges() throws Exception {
		var replica = replayEdit("missingEntries", root -> {
			var set = root.getSet10();
			var missing = new AbstractList<Integer>() {
				@Override
				public Integer get(int index) {
					return 8;
				}

				@Override
				public int size() {
					return set.contains(8) ? 0 : 1;
				}
			};
			assertTrue(set.addAll(missing));
			assertFalse(set.addAll(missing));
			addIfMissing(root.getMap15(), 2L, 8L);
			addIfMissing(root.getSortedmap1(), 2, 8);
		});
		assertAll(
				() -> assertEquals(Set.of(7, 8), replica.getSet10()),
				() -> assertEquals(Map.of(1L, 7L, 2L, 8L), replica.getMap15()),
				() -> assertEquals(Map.of(1, 7, 2, 8), replica.getSortedmap1()));
	}

	private static <K, V> void addIfMissing(Map<K, V> target, K key, V value) {
		target.putAll(new AbstractMap<K, V>() {
			@Override
			public Set<Entry<K, V>> entrySet() {
				return target.containsKey(key) ? Set.of() : Set.of(Map.entry(key, value));
			}
		});
		assertEquals(value, target.get(key));
	}

	@Test
	public void sortedAssignmentCapturesLiveViewsBeforeClear() throws Exception {
		var expected = Map.of(2, 20, 3, 30);
		var replica = replayEdit("sortedAssignment", root -> {
			var sorted = root.getSortedmap1();
			sorted.assignData(expected);
			sorted.assignData(sorted);
			assertEquals(expected, sorted);
			sorted.assignData(java.util.Collections.unmodifiableMap(sorted));
			assertEquals(expected, sorted);
			assertThrows(IllegalArgumentException.class, () ->
					sorted.assignData(java.util.Collections.singletonMap(4, null)));
			assertEquals(expected, sorted);
		});
		assertEquals(expected, replica.getSortedmap1());
	}

	@Test
	public void mapDataAssignmentCreatesIndependentChildrenAndReplays() throws Exception {
		var replica = replayEdit("mapData", root -> {
			var map = root.getMap41();
			var original = map.get(1L);
			assertNotNull(original);
			var data = original.toData();
			assertThrows(IllegalArgumentException.class, () -> map.assignData(2, put -> {
				put.accept(2L, data);
				put.accept(3L, null);
			}));
			assertSame(original, map.get(1L));
			assertFalse(map.containsKey(2L));
			map.assignData(2, put -> {
				put.accept(2L, data);
				put.accept(3L, data);
			});
			assertEquals(1L, original.mapKey());
			assertEquals(2L, map.get(2L).mapKey());
			assertEquals(3L, map.get(3L).mapKey());
			assertNotSame(map.get(2L), map.get(3L));
			map.get(2L).setInt_1(9);
		});
		assertEquals(Set.of(2L, 3L), replica.getMap41().keySet());
		assertEquals(9, replica.getMap41().get(2L).getInt_1());
		assertEquals(7, replica.getMap41().get(3L).getInt_1());
	}

	@Test
	public void existingBeanFieldEditDoesNotCreateCollectionTransactionState() throws Exception {
		var app = Map2TestSupport.newApp("collectionFieldOnly");
		try {
			var table = table(app);
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				write(table.getOrAdd(1L), 7);
				return Procedure.Success;
			}, "seed").call());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var root = existing(table);
				var item = root.getMap41().get(1L);
				assertNotNull(item);
				item.setInt_1(9);
				assertNull(transaction().getLog(root.getMap41().changeLogKey()));
				return Procedure.Success;
			}, "fieldOnly").call());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var item = existing(table).getMap41().get(1L);
				assertNotNull(item);
				assertEquals(9, item.getInt_1());
				return Procedure.Success;
			}, "readField").call());
		} finally {
			app.stop();
		}
	}

	@Test
	public void nestedCollectionEditsPersistWithAndWithoutListener() throws Exception {
		for (boolean capture : new boolean[]{false, true}) {
			var app = Map2TestSupport.newApp("collectionCapture" + capture);
			try {
				var table = table(app);
				var edits = new AtomicInteger();
				if (capture) table.getChangeListenerMap().addListener((key, record) -> {
					if (record.getState() == Changes.Record.Put)
						return; // 初始化记录，后续 Edit 才需要重放。
					assertEquals(Changes.Record.Edit, record.getState());
					var bb = ByteBuffer.Allocate();
					var log = record.getBeanChange();
					assertNotNull(log);
					log.encode(bb);
					var follower = new BValue();
					follower.applyDelta(bb);
					verify(follower, 11);
					assertTrue(bb.isEmpty());
					edits.incrementAndGet();
				});
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					table.getOrAdd(1L);
					return Procedure.Success;
				}, "seed").call());
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					var root = existing(table);
					write(root, 7);
					verifyCapture(root, capture);
					assertEquals(1L, app.newProcedure(() -> {
						write(root, 9);
						verifyCapture(root, capture);
						return 1L;
					}, "rollback").call());
					verify(root, 7);
					assertEquals(Procedure.Success, app.newProcedure(() -> {
						write(root, 11);
						verifyCapture(root, capture);
						return Procedure.Success;
					}, "nestedCommit").call());
					verify(root, 11);
					verifyCapture(root, capture);
					return Procedure.Success;
				}, "edit").call());
				assertEquals(capture ? 1 : 0, edits.get());
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					verify(existing(table), 11);
					return Procedure.Success;
				}, "read").call());
				app.checkpointRun();
				var stored = table.selectFromDatabase(1L);
				assertNotNull(stored);
				verify(stored, 11);
			} finally {
				app.stop();
			}
		}
	}
}
