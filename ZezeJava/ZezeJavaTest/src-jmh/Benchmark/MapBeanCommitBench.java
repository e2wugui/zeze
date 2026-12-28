package Benchmark;

import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import Zeze.Application;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Changes;
import Zeze.Transaction.CheckpointMode;
import Zeze.Transaction.Collections.Map2Change;
import Zeze.Transaction.Collections.SortedMap2Change;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Table;
import Zeze.Util.Action3;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;

/**
 * Full single-threaded transactions over existing generated beans and tables.
 * MAP2 edits BRoleBag.Bag[1001].Count; SORTED_MAP2 edits BValue.sortedmap2[1001].int_1.
 * Compare each parameter row with the same row in the other revision, not the two schemas with each other.
 *
 * ENCODE serializes listener change records, LISTENER consumes map upserts, and ENCODE_AND_LISTENER runs both callbacks.
 */
@NullMarked
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Threads(1)
public class MapBeanCommitBench {

	@Param({"MAP2", "SORTED_MAP2"})
	public String family;

	@Param({"EDIT", "REPLACE"})
	public String operation;

	@Param({"16", "1024"})
	public int entries;

	@Param({"NONE", "ENCODE", "LISTENER", "ENCODE_AND_LISTENER"})
	public String consumers;

	// For a larger delta use -p changeCount=64 -p entries=1024; no repeated edits to the same key.
	@Param({"1"})
	public int changeCount;

	private Application app;
	private demo.Game.tRoleBag roleBags;
	private demo.Module1.Table1 sorted;
	private boolean mapFamily;
	private boolean replace;
	private boolean withEncoding;
	private boolean withListener;
	private long sequence;
	private long measuredCommits;
	private long encodings;
	private long notifications;
	private long encodedSink;
	private long listenerSink;
	private int expectedValue;
	private boolean consuming;
	private @Nullable Throwable listenerFailure;
	private int listenerVariableId;
	private int listenerDeltaCount;
	private long listenerDeltaSum;
	private final BiConsumer<Object, Bean> consumeUpsert = (key, item) -> {
		++listenerDeltaCount;
		listenerDeltaSum += mapFamily ? ((demo.Game.BItem)item).getCount()
			: ((demo.Module1.BSimple)item).getInt_1();
	};
	private final Action3<Object, Bean, BeanChange> consumeEdit = (key, value, child) -> consumeUpsert.accept(key, value);

	@Setup(Level.Trial)
	public void setup() throws Exception {
		if (changeCount <= 0 || changeCount > entries)
			throw new IllegalArgumentException("require 0 < changeCount <= entries");
		mapFamily = switch (family) {
			case "MAP2" -> true;
			case "SORTED_MAP2" -> false;
			default -> throw new IllegalArgumentException(family);
		};
		replace = switch (operation) {
			case "EDIT" -> false;
			case "REPLACE" -> true;
			default -> throw new IllegalArgumentException(operation);
		};
		withEncoding = consumers.equals("ENCODE") || consumers.equals("ENCODE_AND_LISTENER");
		withListener = consumers.equals("LISTENER") || consumers.equals("ENCODE_AND_LISTENER");
		if (!withEncoding && !withListener && !consumers.equals("NONE"))
			throw new IllegalArgumentException(consumers);
		listenerVariableId = mapFamily ? demo.Game.tRoleBag.VAR_Bag : demo.Module1.Table1.VAR_sortedmap2;

		var conf = new Config();
		conf.setServerId(Integer.getInteger("mapBeanBench.serverId", 10992));
		conf.setServiceManager("disable");
		conf.setTakeoverMode("off");
		conf.setCheckpointMode(CheckpointMode.Table);
		conf.setCheckpointPeriod(Integer.MAX_VALUE); // no periodic flush noise in this commit-only benchmark
		conf.setDefaultTableConf(new Config.TableConf());
		var db = new Config.DatabaseConf();
		db.setDatabaseUrl("jmh_map_bean_commit_" + conf.getServerId());
		conf.getDatabaseConfMap().put("", db);
		app = new Application("JmhMapBeanCommit", conf);
		app.setSchemas(new demo.Schemas()); // Table1 requires its generated relational-mapping metadata.
		roleBags = new demo.Game.tRoleBag();
		sorted = new demo.Module1.Table1();
		Table table = mapFamily ? roleBags : sorted;
		app.addTable("", table);
		if (withEncoding)
			table.getChangeListenerMap().addListener(this::encodeRecord);
		if (withListener)
			table.getChangeListenerMap().addListener(this::consumeListener);
		try {
			app.start();
			checkResult(app.newProcedure(() -> {
				if (mapFamily) {
					var bag = roleBags.getOrAdd(1L).getBag();
					for (int i = 0; i < entries; ++i)
						bag.put(1001 + i, newItem(1));
				} else {
					var bag = sorted.getOrAdd(1L).getSortedmap2();
					for (int i = 0; i < entries; ++i)
						bag.put(1001 + i, newSimple(1));
				}
				return 0L;
			}, "MapBeanCommitBench.prefill").call());
			app.checkpointRun();
			consuming = true;
			// Validate the consumers on a real edit/replace before entering timed iterations.
			commit();
			verifyConsumers();
			measuredCommits = encodings = notifications = 0;
		} catch (Throwable ex) {
			try {
				app.stop();
			} catch (Throwable stopFailure) {
				ex.addSuppressed(stopFailure);
			}
			throw ex;
		}
	}

	private static demo.Game.BItem newItem(int value) {
		var item = new demo.Game.BItem();
		item.setCount(value);
		return item;
	}

	private static demo.Module1.BSimple newSimple(int value) {
		var item = new demo.Module1.BSimple();
		item.setInt_1(value);
		return item;
	}

	private static void checkResult(long result) {
		if (result != 0)
			throw new IllegalStateException("transaction result=" + result);
	}

	@Benchmark
	public long commit() {
		expectedValue = 7 + (int)(++sequence & 1);
		checkResult(app.newProcedure(() -> {
			if (mapFamily) {
				var bag = roleBags.getOrAdd(1L).getBag();
				for (int i = 0; i < changeCount; ++i) {
					if (replace)
						bag.put(1001 + i, newItem(expectedValue));
					else
						//noinspection DataFlowIssue
						bag.get(1001 + i).setCount(expectedValue);
				}
			} else {
				var bag = sorted.getOrAdd(1L).getSortedmap2();
				for (int i = 0; i < changeCount; ++i) {
					if (replace)
						bag.put(1001 + i, newSimple(expectedValue));
					else
						//noinspection DataFlowIssue
						bag.get(1001 + i).setInt_1(expectedValue);
				}
			}
			return 0L; // nonzero would trigger per-operation error logging
		}, "MapBeanCommitBench.commit").call());
		++measuredCommits;
		if (listenerFailure != null)
			throw new IllegalStateException("listener failed", listenerFailure);
		return encodedSink ^ listenerSink ^ sequence;
	}

	private void encodeRecord(Object key, Changes.Record record) {
		if (!consuming)
			return;
		try {
			var encoded = ByteBuffer.Allocate();
			record.encode(encoded);
			if (encoded.isEmpty())
				throw new IllegalStateException("empty listener payload");
			encodedSink = encoded.size() + encoded.Bytes[encoded.WriteIndex - 1];
			++encodings;
		} catch (Throwable failure) {
			listenerFailure = failure;
		}
	}

	private void consumeListener(Object key, Changes.Record record) {
		if (!consuming)
			return;
		try {
			listenerDeltaCount = 0;
			listenerDeltaSum = 0;
			var change = record.getVariableChange(listenerVariableId);
			if (mapFamily && change instanceof Map2Change<?, ?> map) {
				map.forEachModified(consumeUpsert, ignored -> { });
				map.forEachChanged(consumeEdit);
			} else if (!mapFamily && change instanceof SortedMap2Change<?, ?> sortedMap) {
				sortedMap.forEachModified(consumeUpsert, ignored -> { });
				sortedMap.forEachChanged(consumeEdit);
			} else
				throw new IllegalStateException("Missing or unexpected change for " + family);
			if (listenerDeltaCount != changeCount || listenerDeltaSum != (long)changeCount * expectedValue)
				throw new IllegalStateException("listener delta: count=" + listenerDeltaCount
					+ ", sum=" + listenerDeltaSum);
			listenerSink = listenerDeltaSum + (Long)key;
			++notifications;
		} catch (Throwable ex) {
			// Production notification catches exceptions; surface failures to the benchmark caller as well.
			listenerFailure = ex;
		}
	}

	private void verifyConsumers() {
		if (encodings != (withEncoding ? measuredCommits : 0)
			|| notifications != (withListener ? measuredCommits : 0))
			throw new IllegalStateException("consumer count: commits=" + measuredCommits
				+ ", encodings=" + encodings + ", notifications=" + notifications);
	}

	@TearDown(Level.Trial)
	public void tearDown() throws Exception {
		try {
			verifyConsumers();
			checkResult(app.newProcedure(() -> {
				for (int i = 0; i < changeCount; ++i) {
					//noinspection DataFlowIssue
					int value = mapFamily
						? roleBags.getOrAdd(1L).getBag().get(1001 + i).getCount()
						: sorted.getOrAdd(1L).getSortedmap2().get(1001 + i).getInt_1();
					if (value != expectedValue)
						throw new IllegalStateException("final value=" + value);
				}
				return 0L;
			}, "MapBeanCommitBench.verify").call());
		} finally {
			app.stop();
		}
	}
}
