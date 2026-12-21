package Benchmark;

import java.util.concurrent.TimeUnit;

import Zeze.Application;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Changes;
import Zeze.Transaction.CheckpointMode;
import Zeze.Transaction.Procedure;
import demo.Module1.BValue;
import demo.Module1.tflush;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.openjdk.jmh.annotations.*;

/** Complete list/set commits, using identical business APIs on both baseline and candidate revisions. */
@NullMarked
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
public class CollectionCommitBench {
	@Param({"LIST1", "LIST2", "SET1"}) public String family = "LIST1";
	@Param({"REPLACE", "CLEAR"}) public String operation = "REPLACE";
	@Param({"16", "1024"}) public int entries;
	@Param({"NONE", "ENCODE", "LISTENER", "ENCODE_AND_LISTENER"}) public String consumers = "NONE";

	// JMH calls setup before any benchmark or teardown invocation.
	@SuppressWarnings("NotNullFieldNotInitialized")
	private Application app;
	@SuppressWarnings("NotNullFieldNotInitialized")
	private tflush table;
	private int variableId;
	private int previous;
	private int expected;
	private long sequence;
	private long measuredCommits;
	private long encodings;
	private long notifications;
	private long encodedSink;
	private long listenerSink;
	private boolean withEncoding;
	private boolean withListener;
	private boolean consuming;
	private @Nullable Throwable listenerFailure;

	private static void check(long result) {
		if (result != Procedure.Success) throw new IllegalStateException("transaction result=" + result);
	}

	private static demo.Bean1 item(int value) {
		var bean = new demo.Bean1();
		bean.setV1(value);
		return bean;
	}

	private void fill(BValue root, int first) {
		switch (family) {
		case "LIST1" -> {
			root.getList30().clear();
			for (int i = 0; i < entries; i++) root.getList30().add(i == 0 ? first : i);
		}
		case "LIST2" -> {
			root.getList9().clear();
			for (int i = 0; i < entries; i++) root.getList9().add(item(i == 0 ? first : i));
		}
		case "SET1" -> {
			root.getSet10().clear();
			for (int i = 0; i < entries; i++) root.getSet10().add(i == 0 ? first : i);
		}
		default -> throw new IllegalArgumentException(family);
		}
	}

	private int value(BValue root) {
		return switch (family) {
			case "LIST1" -> root.getList30().get(0);
			case "LIST2" -> root.getList9().get(0).getV1();
			case "SET1" -> root.getSet10().contains(expected) ? expected : Integer.MIN_VALUE;
			default -> throw new IllegalArgumentException(family);
		};
	}

	@Setup(Level.Trial)
	public void setup() throws Exception {
		if (entries <= 0 || operation.equals("EDIT") && !family.equals("LIST2"))
			throw new IllegalArgumentException("EDIT requires LIST2 and entries must be positive");
		withEncoding = consumers.equals("ENCODE") || consumers.equals("ENCODE_AND_LISTENER");
		withListener = consumers.equals("LISTENER") || consumers.equals("ENCODE_AND_LISTENER");
		var conf = new Config();
		conf.setServerId(Integer.getInteger("collectionCommitBench.serverId", 10995));
		conf.setServiceManager("disable");
		conf.setTakeoverMode("off");
		conf.setCheckpointMode(CheckpointMode.Table);
		conf.setCheckpointPeriod(Integer.MAX_VALUE);
		conf.setDefaultTableConf(new Config.TableConf());
		var db = new Config.DatabaseConf();
		db.setDatabaseUrl("jmh_collection_commit_" + family + '_' + operation + '_' + entries + '_' + consumers);
		conf.getDatabaseConfMap().put("", db);
		app = new Application("JmhCollectionCommit", conf);
		app.setSchemas(new demo.Schemas());
		table = new tflush();
		app.addTable("", table);
		if (withEncoding)
			table.getChangeListenerMap().addListener(this::encodeRecord);
		if (withListener)
			table.getChangeListenerMap().addListener(this::consume);
		try {
			app.start();
			check(app.newProcedure(() -> {
				var root = table.getOrAdd(1L);
				fill(root, 0);
				variableId = switch (family) {
					case "LIST1" -> root.getList30().variableId();
					case "LIST2" -> root.getList9().variableId();
					default -> root.getSet10().variableId();
				};
				return Procedure.Success;
			}, "CollectionCommitBench.prefill").call());
			app.checkpointRun();
			consuming = true;
			commit();
			verifyConsumers();
			measuredCommits = encodings = notifications = 0;
		} catch (Throwable failure) {
			try {
				app.stop();
			} catch (Throwable stop) {
				failure.addSuppressed(stop);
			}
			throw failure;
		}
	}

	@Benchmark
	public long commit() {
		expected = entries + 7 + (int)(++sequence & 1);
		check(app.newProcedure(() -> {
			var root = table.getOrAdd(1L);
			if (operation.equals("CLEAR")) fill(root, expected);
			else switch (family) {
			case "LIST1" -> root.getList30().set(0, expected);
			case "LIST2" -> {
				if (operation.equals("EDIT")) root.getList9().get(0).setV1(expected);
				else root.getList9().set(0, item(expected));
			}
			case "SET1" -> {
				root.getSet10().remove(previous);
				root.getSet10().add(expected);
			}
			default -> throw new IllegalArgumentException(family);
			}
			return Procedure.Success;
		}, "CollectionCommitBench.commit").call());
		previous = expected;
		++measuredCommits;
		if (listenerFailure != null) throw new IllegalStateException("listener failed", listenerFailure);
		return sequence ^ encodedSink ^ listenerSink;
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

	private void consume(Object key, Changes.Record record) {
		if (!consuming)
			return;
		try {
			var root = (BValue)record.getValue();
			if (root == null || record.getVariableChange(variableId) == null || value(root) != expected)
				throw new IllegalStateException("incomplete collection notification");
			listenerSink = value(root);
			++notifications;
		} catch (Throwable failure) {
			listenerFailure = failure;
		}
	}

	private void verifyConsumers() {
		if (encodings != (withEncoding ? measuredCommits : 0) || notifications != (withListener ? measuredCommits : 0))
			throw new IllegalStateException("consumer count mismatch");
	}

	@TearDown(Level.Trial)
	public void tearDown() throws Exception {
		try {
			verifyConsumers();
			check(app.newProcedure(() -> {
				var root = table.get(1L);
				assert root != null;
				int size = switch (family) {
					case "LIST1" -> root.getList30().size();
					case "LIST2" -> root.getList9().size();
					default -> root.getSet10().size();
				};
				if (size != entries || value(root) != expected) throw new IllegalStateException("final state mismatch");
				return Procedure.Success;
			}, "CollectionCommitBench.verify").call());
		} finally {
			app.stop();
		}
	}
}
