package Zeze.Game;

import static java.util.Objects.requireNonNull;

import java.util.concurrent.atomic.AtomicInteger;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import Zeze.AppBase;
import Zeze.Application;
import Zeze.Arch.ProviderApp;
import Zeze.Builtin.Game.Rank.BConcurrentKey;
import Zeze.Builtin.Game.Rank.BRankList;
import Zeze.Builtin.Game.Rank.BRankValue;
import Zeze.Builtin.Game.Rank.BValueLong;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;

/**
 * 多段榜单归并结果是独立快照：修改查询结果的元素不得改写表内数据。
 * <p>
 * merge(Collection,countNeed)的单段分支copy，多段分支新建BRankList却直接追加输入
 * BRankValue引用，最终返回current——源码注释自称"最后Copy一次"但没做。结果未受管而
 * 元素仍属原表：业务在事务中修改查询结果元素即改写原记录（受管bean的修改被日志记录
 * 并随提交落表）；缓存持有相同引用时buildTime与内容也无法解释为稳定快照。
 * 修复：中间归并只读借用、top-K截断后唯一出口copy一次，零/单/多段一致；缓存发布
 * 私有copy与局部结果隔离。mergeRank的两参merge仍借用、落表前copy不变。
 * 独立内存库（url=前缀+serverId派生），不验证持久库与跨节点缓存。
 */
@Fast
public class TestRankMergeSnapshotIndependent {
	private static final int SERVER_ID = FastServerIds.TEST_RANK_MERGE_SNAPSHOT_INDEPENDENT;

	private Application zeze;
	private Rank rank;

	@BeforeEach
	public void setUp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(SERVER_ID);
		conf.setDefaultTableConf(new Config.TableConf());
		var db = new Config.DatabaseConf();
		db.setDatabaseType(Config.DbType.Memory);
		db.setDatabaseUrl("rank_merge_snapshot_" + SERVER_ID);
		conf.getDatabaseConfMap().put("", db);
		zeze = new Application("TestRankMergeSnapshotIndependent", conf);
		var app = new AppBase() {
			@Override
			public Application getZeze() {
				return zeze;
			}
		};
		new ProviderApp(zeze);
		rank = new Rank(app);
		rank.Initialize(app);
		rank.setFuncConcurrentLevel(t -> 2); // 多段归并路径
		zeze.registerExtensions(java.util.List.of(new Zeze.Metadata.Schema.Extension(
				Zeze.Builtin.Game.Rank.RankPayload.REGISTRY, CountedValue.SCHEMA)));
		zeze.start();
	}

	@AfterEach
	public void tearDown() throws Exception {
		if (zeze.getStartState() != Application.StartState.eStopped)
			zeze.stop();
	}

	@Test
	public void testMultiSegmentResultElementsAreIndependentSnapshot() throws Exception {
		var key = Rank.newRankKey(1, 9971L);
		var rc = zeze.newProcedure(() -> {
			rank.updateRank(0, key, 77, new BValueLong(100));
			return 0L;
		}, "seed-rank").call();
		Assertions.assertEquals(0L, rc, "种子事务必须成功");

		// 多段归并结果：元素必须是独立快照（修复前：直接引用表内受管bean，isManaged=true）。
		// getRankDirect触碰表，须在事务内调用。
		rc = zeze.newProcedure(() -> {
			var direct = rank.getRankDirect(key);
			Assertions.assertFalse(direct.getRankList().isEmpty(), "榜单必须有条目");
			Assertions.assertFalse(direct.getRankList().get(0).isManaged(),
					"查询结果元素不得是表内受管bean（修复前多段分支直接引用表行）");
			return 0L;
		}, "check-direct").call();
		Assertions.assertEquals(0L, rc);
		// 事务中修改查询结果元素并提交：表内数据必须保持原值（修复前：写穿到原表）。
		rc = zeze.newProcedure(() -> {
			var result = rank.getRankDirect(key);
			result.getRankList().get(0).setRoleId(999);
			return 0L;
		}, "mutate-result").call();
		Assertions.assertEquals(0L, rc);
		rc = zeze.newProcedure(() -> {
			var reRead = rank.getRankDirect(key);
			Assertions.assertEquals(77L, reRead.getRankList().get(0).getRoleId(),
					"修改查询结果不得改写原表（修复前：下一事务读到999）");
			return 0L;
		}, "verify-table").call();
		Assertions.assertEquals(0L, rc);
	}

	@Test
	public void testOldSnapshotStaysStableAfterTableUpdate() throws Exception {
		var key = Rank.newRankKey(1, 9972L);
		final Rank.RankTotal[] holder = new Rank.RankTotal[1];
		Assertions.assertEquals(0L, zeze.newProcedure(() -> {
			rank.updateRank(0, key, 88, new BValueLong(200));
			return 0L;
		}, "seed-rank-stable").call());
		// 建立榜单快照并保留引用（getRankTotal对外只暴露只读视图，元素不可变——
		// 缓存与局部结果的隔离由merge出口copy+发布私有copy结构性保证）。
		Assertions.assertEquals(0L, zeze.newProcedure(() -> {
			holder[0] = rank.getRankTotal(key);
			return 0L;
		}, "build-snapshot").call());

		// 更新原表：同roleId换新值（updateRank按remove/re-add替换行对象）。
		Assertions.assertEquals(0L, zeze.newProcedure(() -> {
			rank.updateRank(0, key, 88, new BValueLong(999));
			return 0L;
		}, "update-table").call());

		// 旧快照引用保持旧值：快照与表彻底别名隔离，表更新不改变已发出的快照。
		var oldEntry = requireNonNull(holder[0].getTableValue()).getRankListReadOnly().get(0);
		Assertions.assertEquals(200L, ((BValueLong)oldEntry.getDynamicReadOnly().getBean()).getValue(),
				"旧快照内容不得随表更新变化");
		Assertions.assertEquals(88L, oldEntry.getRoleId());
	}

	@Test
	public void sparseRankCopiesOnlyTheReturnedPrefix() {
		rank.setFuncConcurrentLevel(t -> 4);
		rank.setFuncRankSize(t -> 1);
		var hint = Rank.newRankKey(1, 9974L);
		var copies = new AtomicInteger();
		Assertions.assertEquals(0, zeze.newProcedure(() -> {
			var segment = new BRankList();
			var first = new BRankValue(77);
			first.getDynamic().setBean(new BValueLong(100));
			var tail = new BRankValue(88);
			tail.getDynamic().setBean(new CountedValue(copies));
			segment.getRankList().add(first);
			segment.getRankList().add(tail);
			rank._trank.put(shard(hint, 0), segment);
			var result = rank.getRankDirect(hint);
			Assertions.assertEquals(0, copies.get());
			Assertions.assertEquals(1, result.getRankList().size());
			Assertions.assertEquals(77, result.getRankList().get(0).getRoleId());
			result.getRankList().get(0).setRoleId(99);
			Assertions.assertEquals(77, first.getRoleId());
			return 0;
		}, "sparse-rank-prefix").call());
		Assertions.assertEquals(0, zeze.newProcedure(() -> {
			for (int shard = 1; shard < 4; ++shard)
				Assertions.assertNull(rank._trank.get(shard(hint, shard)));
			return 0;
		}, "sparse-rank-shards").call());
	}

	private static BConcurrentKey shard(BConcurrentKey hint, int id) {
		return new BConcurrentKey(hint.getRankType(), id, hint.getTimeType(), hint.getYear(), hint.getOffset());
	}

	public static final class CountedValue extends Bean {
		public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.DynamicFixtures.bean(CountedValue.class, CountedValue::new);

		private final AtomicInteger copies;

		public CountedValue() {
			this(new AtomicInteger());
		}

		private CountedValue(AtomicInteger copies) {
			this.copies = copies;
		}

		@Override
		public Bean copy() {
			copies.incrementAndGet();
			return new CountedValue(copies);
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteByte(0);
		}

		@Override
		public void decode(IByteBuffer bb) {
			bb.ReadByte();
		}
	}

	@Test
	public void cachedResultIsSharedSnapshotByContract() {
		// 约定（见 getRankTotal 命中路径注释）：返回值视为只读，调用方不得修改。
		// 本测试钉共享语义：命中返回共享缓存快照，修改会直接反映到后续查询。
		var key = Rank.newRankKey(1, 9973L);
		Assertions.assertEquals(0, zeze.newProcedure(() -> {
			rank.updateRank(0, key, 99, new BValueLong(300));
			rank.getRankTotal(key);
			return 0;
		}, "publish-rank-snapshot").call());
		var hit = rank.getRankTotal(key);
		var entry = requireNonNull(hit.getTableValue()).getRankListReadOnly().get(0);
		((BValueLong)entry.getDynamicReadOnly().getBean()).setValue(999);
		var next = rank.getRankTotal(key);
		var nextEntry = requireNonNull(next.getTableValue()).getRankListReadOnly().get(0);
		Assertions.assertEquals(999, ((BValueLong)nextEntry.getDynamicReadOnly().getBean()).getValue());
		hit.setTableValue(new Zeze.Builtin.Game.Rank.BRankList());
		Assertions.assertEquals(0, requireNonNull(rank.getRankTotal(key).getTableValue()).getRankListReadOnly().size());
	}

	@Test
	public void unknownTailCannotBeTruncatedOrReplaced() throws Exception {
		rank.setFuncRankSize(t -> 1);
		var hint = Rank.newRankKey(1, 9975L);
		Assertions.assertEquals(0, zeze.newProcedure(() -> {
			var segment = new BRankList();
			var first = new BRankValue();
			first.getDynamic().setBean(new BValueLong(100));
			segment.getRankList().add(first);
			var tail = new BRankValue();
			tail.setRoleId(42);
			var bytes = ByteBuffer.Allocate();
			bytes.WriteLong(12345);
			bytes.WriteByte(0);
			tail.getDynamic().decode(bytes);
			segment.getRankList().add(tail);
			rank._trank.put(shard(hint, 0), segment);
			var error = Zeze.Transaction.UnknownDynamicTypeException.class;
			Assertions.assertThrows(error, () -> rank.getRankDirect(hint));
			Assertions.assertThrows(error, () -> rank.updateRank(0, hint, 42, new BValueLong(1)));
			Assertions.assertEquals(2, segment.getRankList().size());
			return 0;
		}, "unknownRankTail").call());
	}
}
