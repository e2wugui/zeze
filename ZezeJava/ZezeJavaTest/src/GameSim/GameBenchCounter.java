package GameSim;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

import Zeze.Net.Service;
import Zeze.Transaction.TableKey;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.ZezeCounter;
import org.jspecify.annotations.Nullable;

/**
 * Lightweight, zero-lock-on-hot-path {@link ZezeCounter} implementation for L2_MmoGameSim attribution.
 * Activated via {@code -DZezeCounter=GameSim.GameBenchCounter}.
 */
public final class GameBenchCounter implements ZezeCounter {
	private static volatile @Nullable GameBenchCounter active;

	public static @Nullable GameBenchCounter current() {
		return active;
	}

	private final ConcurrentHashMap<String, CounterImpl> counters = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, ObserverImpl> observers = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, ProcCounterImpl> procCounters = new ConcurrentHashMap<>();
	private final LongConcurrentHashMap<LongAdder[]> tableMetrics = new LongConcurrentHashMap<>();

	public GameBenchCounter() {
		active = this;
	}

	@Override
	public void init() {
		// No background log timer; GameSim pulls snapshots at measurement window boundaries.
	}

	@Override
	public LongCounter allocCounter(String name) {
		return counters.computeIfAbsent(name, __ -> new CounterImpl());
	}

	@Override
	public LabeledCounterCreator allocLabeledCounterCreator(String name, String... labelNames) {
		return labels -> allocCounter(labels.length > 0 ? name + "." + String.join(".", labels) : name);
	}

	@Override
	public LabeledObserverCreator allocRunTimeObserverCreator(String name, String... labelNames) {
		return labels -> getRunTimeObserver(labels.length > 0 ? name + "." + String.join(".", labels) : name);
	}

	@Override
	public LongObserver getRunTimeObserver(String name) {
		return observers.computeIfAbsent(name, __ -> new ObserverImpl());
	}

	@Override
	public void serviceStart(Service service) {
	}

	@Override
	public void serviceStop(Service service) {
	}

	@Override
	public ProcedureCounter allocProcedureCounter(String name) {
		return procCounters.computeIfAbsent(name, __ -> new ProcCounterImpl());
	}

	@Override
	public LongCounter tableCounter(long tableId, TableMetric metric) {
		var arr = tableMetrics.get(tableId);
		if (arr == null) {
			var created = new LongAdder[TableMetric.values().length];
			for (int i = 0; i < created.length; i++)
				created[i] = new LongAdder();
			var prev = tableMetrics.putIfAbsent(tableId, created);
			arr = prev != null ? prev : created;
		}
		var adder = arr[metric.ordinal()];
		return adder::add;
	}

	@Override
	public Snapshot snapshotAndReset() {
		return Snapshot.EMPTY;
	}

	@Override
	public Snapshot getLastSnapshot() {
		return Snapshot.EMPTY;
	}

	@Override
	public void addRecvSizeTime(long typeId, @Nullable Class<?> cls, int size, long timeNs) {
	}

	@Override
	public void addRecvDispatchTime(long typeId, long timeNs) {
	}

	@Override
	public void addSendSize(long typeId, int size) {
	}

	// ===== Pull API for window delta snapshots =====

	public RawSnapshot capture() {
		var cMap = new LinkedHashMap<String, Long>();
		for (var e : counters.entrySet())
			cMap.put(e.getKey(), e.getValue().sum());

		var oMap = new LinkedHashMap<String, ObsSnap>();
		for (var e : observers.entrySet())
			oMap.put(e.getKey(), e.getValue().snap());

		var pMap = new LinkedHashMap<String, ProcSnap>();
		for (var e : procCounters.entrySet())
			pMap.put(e.getKey(), e.getValue().snap());

		var tMap = new LinkedHashMap<String, TableSnap>();
		var metrics = TableMetric.values();
		for (var it = tableMetrics.entryIterator(); it.moveToNext(); ) {
			long id = it.key();
			var arr = it.value();
			String name = TableKey.tables.get(id);
			if (name == null)
				name = String.valueOf(id);
			long[] vals = new long[metrics.length];
			for (int i = 0; i < metrics.length; i++)
				vals[i] = arr[i].sum();
			tMap.put(name, new TableSnap(vals));
		}
		return new RawSnapshot(cMap, oMap, pMap, tMap);
	}

	public record ObsSnap(long count, long totalNanos) {
		public ObsSnap minus(ObsSnap before) {
			return new ObsSnap(count - before.count, totalNanos - before.totalNanos);
		}

		public double avgUs() {
			return count > 0 ? (totalNanos / 1000.0) / count : 0.0;
		}
	}

	public record ProcSnap(long count, long redo, long redoRelease) {
		public ProcSnap minus(ProcSnap before) {
			return new ProcSnap(count - before.count, redo - before.redo, redoRelease - before.redoRelease);
		}
	}

	public static final class TableSnap {
		public final long[] values;

		TableSnap(long[] values) {
			this.values = values;
		}

		public long get(TableMetric m) {
			return values[m.ordinal()];
		}

		public TableSnap minus(TableSnap before) {
			long[] diff = new long[values.length];
			for (int i = 0; i < values.length; i++)
				diff[i] = values[i] - before.values[i];
			return new TableSnap(diff);
		}
	}

	public record RawSnapshot(
			Map<String, Long> counters,
			Map<String, ObsSnap> observers,
			Map<String, ProcSnap> procedures,
			Map<String, TableSnap> tables
	) {
		public long counterDelta(RawSnapshot before, String name) {
			return counters.getOrDefault(name, 0L) - before.counters.getOrDefault(name, 0L);
		}

		public ObsSnap observerDelta(RawSnapshot before, String name) {
			var a = observers.getOrDefault(name, new ObsSnap(0, 0));
			var b = before.observers.getOrDefault(name, new ObsSnap(0, 0));
			return a.minus(b);
		}

		public Map<String, ProcSnap> procedureDeltas(RawSnapshot before) {
			var out = new LinkedHashMap<String, ProcSnap>();
			for (var e : procedures.entrySet()) {
				var b = before.procedures.getOrDefault(e.getKey(), new ProcSnap(0, 0, 0));
				var d = e.getValue().minus(b);
				if (d.count > 0 || d.redo > 0 || d.redoRelease > 0)
					out.put(e.getKey(), d);
			}
			return out;
		}

		public Map<String, TableSnap> tableDeltas(RawSnapshot before) {
			var out = new LinkedHashMap<String, TableSnap>();
			var zero = new TableSnap(new long[TableMetric.values().length]);
			for (var e : tables.entrySet()) {
				var b = before.tables.getOrDefault(e.getKey(), zero);
				out.put(e.getKey(), e.getValue().minus(b));
			}
			return out;
		}
	}

	private static final class CounterImpl extends LongAdder implements LongCounter {
		@Override
		public void inc(long v) {
			add(v);
		}
	}

	private static final class ObserverImpl implements LongObserver {
		final LongAdder count = new LongAdder();
		final LongAdder totalNanos = new LongAdder();

		@Override
		public void observe(long v) {
			count.increment();
			totalNanos.add(v);
		}

		ObsSnap snap() {
			return new ObsSnap(count.sum(), totalNanos.sum());
		}
	}

	private static final class ProcCounterImpl implements ProcedureCounter {
		final LongAdder count = new LongAdder();
		final LongAdder redo = new LongAdder();
		final LongAdder redoRelease = new LongAdder();

		@Override
		public void start() {
		}

		@Override
		public void end(long resultCode, long timeNs) {
			count.increment();
		}

		@Override
		public void redo() {
			redo.increment();
		}

		@Override
		public void redoAndReleaseLock() {
			redoRelease.increment();
		}

		@Override
		public void manyLocks(int count) {
		}

		ProcSnap snap() {
			return new ProcSnap(count.sum(), redo.sum(), redoRelease.sum());
		}
	}
}
