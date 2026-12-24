package Benchmark;

import java.util.concurrent.TimeUnit;

import Benchmark.codec.CodecFixtures;
import Zeze.Transaction.Collections.PMap2;
import Zeze.Transaction.Record;
import Zeze.Transaction.TableKey;
import codecbench.zeze.BPlayerData;
import demo.Bean1;
import demo.Game.BItem;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import demo.Module1.Key;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/** 对比集合 copy / assign / toData / toBean / initRootInfo 的耗时与分配（仅使用改造前后共有公开 API）。 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class CollectionAssignCopyBench {
	private BPlayerData mediumBean;
	private BPlayerData.Data mediumData;
	private BPlayerData mediumTarget;

	private BPlayerData largeBean;
	private BPlayerData.Data largeData;

	private PMap2<Long, BSimple> map2Src;
	private PMap2<Long, BSimple> map2Dst;
	private PMap2<Long, BItem> map2RootTarget;
	private BItem[] map2RootValues;
	private Record.RootInfo rootInfo;

	private BValue mixedBean;
	private BValue.Data mixedData;

	@Setup(Level.Trial)
	public void setup() {
		var medRaw = CodecFixtures.createPlayerData(CodecFixtures.PlayerScale.MEDIUM);
		mediumBean = CodecFixtures.buildZezePlayerBean(medRaw);
		mediumData = CodecFixtures.buildZezePlayerData(medRaw);
		mediumTarget = new BPlayerData();

		var largeRaw = CodecFixtures.createPlayerData(CodecFixtures.PlayerScale.LARGE);
		largeBean = CodecFixtures.buildZezePlayerBean(largeRaw);
		largeData = CodecFixtures.buildZezePlayerData(largeRaw);

		map2Src = new PMap2<>(Long.class, BSimple.class);
		map2Dst = new PMap2<>(Long.class, BSimple.class);
		map2RootTarget = new PMap2<>(Long.class, BItem.class);
		map2RootValues = new BItem[100];
		for (int i = 0; i < 100; i++) {
			var b1 = new BSimple();
			b1.setInt_1(i);
			map2Src.put((long)i, b1);

			var a = new BItem();
			map2RootTarget.put((long)i, a);
			map2RootValues[i] = a;
		}
		rootInfo = new Record.RootInfo(null, new TableKey(1, 1L));

		mixedBean = new BValue();
		for (int i = 0; i < 100; i++) {
			var s = new BSimple();
			s.setInt_1(i);
			mixedBean.getMap16().put(new Key((short)i, "k" + i), s);

			var s2 = new BSimple();
			s2.setInt_1(i);
			mixedBean.getMap41().put((long)i, s2);

			mixedBean.getMap15().put((long)i, (long)i * 2);
			mixedBean.getMap40().put(i, i * 3);

			var b = new Bean1();
			b.setV1(i);
			mixedBean.getList9().add(b);
			mixedBean.getList30().add(i);
			mixedBean.getSet10().add(i);
			mixedBean.getSet38().add(i);
		}
		mixedData = mixedBean.toData();
	}

	@Benchmark
	public BPlayerData playerMediumBeanCopy() {
		return mediumBean.copy();
	}

	@Benchmark
	public BPlayerData playerMediumBeanAssign() {
		mediumTarget.assign(mediumBean);
		return mediumTarget;
	}

	@Benchmark
	public BPlayerData.Data playerMediumBeanToData() {
		return mediumBean.toData();
	}

	@Benchmark
	public BPlayerData playerMediumDataToBean() {
		return mediumData.toBean();
	}

	@Benchmark
	public BPlayerData.Data playerMediumDataCopy() {
		return mediumData.copy();
	}

	@Benchmark
	public BPlayerData playerLargeBeanCopy() {
		return largeBean.copy();
	}

	@Benchmark
	public BPlayerData.Data playerLargeBeanToData() {
		return largeBean.toData();
	}

	@Benchmark
	public BPlayerData playerLargeDataToBean() {
		return largeData.toBean();
	}

	@Benchmark
	public PMap2<Long, BSimple> map2Copy100() {
		return map2Src.copy();
	}

	@Benchmark
	public PMap2<Long, BSimple> map2Assign100() {
		map2Dst.assign(map2Src);
		return map2Dst;
	}

	@Benchmark
	public PMap2<Long, BItem> map2InitRootInfo100() {
		map2RootTarget.resetRootInfo();
		for (var v : map2RootValues)
			v.resetRootInfo();
		map2RootTarget.initRootInfo(rootInfo, null);
		return map2RootTarget;
	}

	@Benchmark
	public BValue.Data bValueMixedToData() {
		return mixedBean.toData();
	}

	@Benchmark
	public BValue bValueMixedDataToBean() {
		return mixedData.toBean();
	}
}
