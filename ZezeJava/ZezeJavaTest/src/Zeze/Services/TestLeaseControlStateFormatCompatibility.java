package Zeze.Services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Services.LeaseControlPlane.ActiveLeaseRecord;
import Zeze.Services.LeaseControlPlane.ControlMode;
import Zeze.Transaction.DatabaseMemory;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 控制面 LeaseControlState 标准 Bean Tag 编解码与历史裸格式升级兼容性测试：
 * 1. Bean Tag 全字段与空状态往返、decodeShardTerm 局部读取、未知字段跳过与默认值；
 * 2. 兼容 62f75d747 前后两代历史裸顺序编码（含 13 字节最小记录与完整非空记录）；
 * 3. 数据库端到端透明原地升级为 Bean 格式；
 * 4. 历史无租期记录含未排空活跃租约或隔离分片时，拒绝缩小至低于默认租约窗口。
 */
@Fast
@Timeout(60)
public class TestLeaseControlStateFormatCompatibility {
	@BeforeAll
	public static void initPool() {
		Task.tryInitThreadPool();
	}

	private static LeaseControlState buildSampleState() {
		var st = new LeaseControlState();
		st.bindLeaseTimeouts(30_000, 35_000);
		st.electLeader(0, "topo-v1", 2, 64);
		st.electLeader(1, "topo-v1", 2, 32);
		long ep1 = st.allocateEpoch(0, 1L, 101, 10101L, 64, 99887766L);
		long ep2 = st.allocateEpoch(1, 1L, 102, 10202L, 32, 55443322L);
		st.markRevoked(1, 1L, ep2, 32, true);
		st.shardRaftTerms.put(0, 7L);
		st.revokedWatermark = 0L;
		assertTrue(ep1 > 0);
		return st;
	}

	@Test
	public void testBeanTagRoundTripEmptyAndFullAndDecodeShardTerm() {
		// 空状态往返：首字节为 Bean 魔数，不与旧格式 UNSET(0) 混淆
		var empty = new LeaseControlState();
		var emptyBb = ByteBuffer.Allocate(16);
		empty.encode(emptyBb);
		byte[] emptyBytes = emptyBb.Copy();
		assertEquals(LeaseControlState.FORMAT_BEAN_V1, emptyBytes[0]);
		assertEquals(2, emptyBytes.length, "空 Bean 仅含 1 字节格式头 + 1 字节结束符 0");

		var emptyDecoded = new LeaseControlState();
		emptyDecoded.decode(ByteBuffer.Wrap(emptyBytes));
		assertEquals(ControlMode.UNSET, emptyDecoded.mode);
		assertEquals(0L, emptyDecoded.nextEpoch);
		assertEquals(0L, LeaseControlState.decodeShardTerm(ByteBuffer.Wrap(emptyBytes), 0));

		// 全字段往返
		var origin = buildSampleState();
		var fullBb = ByteBuffer.Allocate(256);
		origin.encode(fullBb);
		byte[] fullBytes = fullBb.Copy();
		assertEquals(LeaseControlState.FORMAT_BEAN_V1, fullBytes[0]);

		var decoded = new LeaseControlState();
		decoded.decode(ByteBuffer.Wrap(fullBytes));
		assertEquals(origin.mode, decoded.mode);
		assertEquals(origin.nextEpoch, decoded.nextEpoch);
		assertEquals(origin.topologyHash, decoded.topologyHash);
		assertEquals(origin.shardCount, decoded.shardCount);
		assertEquals(origin.revokedWatermark, decoded.revokedWatermark);
		assertEquals(origin.maxFenceSlotCount, decoded.maxFenceSlotCount);
		assertEquals(origin.shardTerms, decoded.shardTerms);
		assertEquals(origin.shardRaftTerms, decoded.shardRaftTerms);
		assertEquals(origin.activeLeases, decoded.activeLeases);
		assertEquals(origin.activeLeaseNonces, decoded.activeLeaseNonces);
		assertEquals(origin.revokedEpochs, decoded.revokedEpochs);
		assertEquals(origin.pendingFenceRevokeEpochs, decoded.pendingFenceRevokeEpochs);
		assertEquals(origin.quarantinedShards, decoded.quarantinedShards);
		assertEquals(30_000, decoded.getLeaseDurationMs());
		assertEquals(35_000, decoded.getReclaimTimeoutMs());

		assertEquals(1L, LeaseControlState.decodeShardTerm(ByteBuffer.Wrap(fullBytes), 0));
		assertEquals(1L, LeaseControlState.decodeShardTerm(ByteBuffer.Wrap(fullBytes), 1));
		assertEquals(0L, LeaseControlState.decodeShardTerm(ByteBuffer.Wrap(fullBytes), 99));
	}

	@Test
	public void testBeanTagForwardCompatibilitySkipsUnknownFields() {
		var origin = buildSampleState();
		var bb = ByteBuffer.Allocate(256);
		origin.encode(bb);
		// 截掉末尾的 0 结束字节，追加未来版本新增的未知字段（tag 20 INTEGER, tag 21 BYTES, tag 22 LIST）后再补 0
		byte[] raw = bb.Copy();
		assertEquals(0, raw[raw.length - 1]);
		var extended = ByteBuffer.Allocate(raw.length + 64);
		extended.Append(raw, 0, raw.length - 1);
		int lastId = 15;
		lastId = extended.WriteTag(lastId, 20, ByteBuffer.INTEGER);
		extended.WriteLong(123456789L);
		lastId = extended.WriteTag(lastId, 21, ByteBuffer.BYTES);
		extended.WriteString("future-field-value");
		extended.WriteTag(lastId, 22, ByteBuffer.LIST);
		extended.WriteListType(2, ByteBuffer.INTEGER);
		extended.WriteInt(42);
		extended.WriteInt(99);
		extended.WriteByte(0);

		byte[] extBytes = extended.Copy();
		var decoded = new LeaseControlState();
		decoded.decode(ByteBuffer.Wrap(extBytes));
		assertEquals(origin.mode, decoded.mode);
		assertEquals(origin.nextEpoch, decoded.nextEpoch);
		assertEquals(origin.activeLeases, decoded.activeLeases);
		assertEquals(30_000, decoded.getLeaseDurationMs());
		assertEquals(35_000, decoded.getReclaimTimeoutMs());
		assertEquals(1L, LeaseControlState.decodeShardTerm(ByteBuffer.Wrap(extBytes), 0));

		// 嵌套 ActiveLeaseRecord 同样支持未知字段跳过
		var recBb = ByteBuffer.Allocate(64);
		var rec = new ActiveLeaseRecord(88L, 2001, 777777L, 1, 5L);
		rec.encodeBean(recBb);
		byte[] recRaw = recBb.Copy();
		var recExt = ByteBuffer.Allocate(recRaw.length + 16);
		recExt.Append(recRaw, 0, recRaw.length - 1);
		recExt.WriteTag(5, 9, ByteBuffer.BYTES);
		recExt.WriteString("extra-lease-meta");
		recExt.WriteByte(0);
		assertEquals(rec, ActiveLeaseRecord.decodeBean(ByteBuffer.Wrap(recExt.Copy())));
	}

	@Test
	public void testLegacyFormatsDecodeWithoutLoss() {
		// 1. 历史无租期最小空记录（13 字节，复现原 ensureRead 13+1 > 13 崩溃场景）
		var minimal = new LeaseControlState();
		var minBb = ByteBuffer.Allocate(32);
		minimal.encodeLegacyForTest(minBb, false);
		byte[] minBytes = minBb.Copy();
		assertEquals(13, minBytes.length);
		var minDecoded = new LeaseControlState();
		minDecoded.decode(ByteBuffer.Wrap(minBytes));
		assertEquals(ControlMode.UNSET, minDecoded.mode);
		assertEquals(0, minDecoded.getLeaseDurationMs());
		assertEquals(0, minDecoded.getReclaimTimeoutMs());

		// 2. 历史无租期完整非空记录：全部状态完整还原
		var origin = buildSampleState();
		var legacyNoTimeoutBb = ByteBuffer.Allocate(256);
		origin.encodeLegacyForTest(legacyNoTimeoutBb, false);
		byte[] legacyNoTimeoutBytes = legacyNoTimeoutBb.Copy();
		var decodedOld = new LeaseControlState();
		decodedOld.decode(ByteBuffer.Wrap(legacyNoTimeoutBytes));
		assertEquals(origin.mode, decodedOld.mode);
		assertEquals(origin.nextEpoch, decodedOld.nextEpoch);
		assertEquals(origin.topologyHash, decodedOld.topologyHash);
		assertEquals(origin.shardCount, decodedOld.shardCount);
		assertEquals(origin.shardTerms, decodedOld.shardTerms);
		assertEquals(origin.activeLeases, decodedOld.activeLeases);
		assertEquals(origin.revokedEpochs, decodedOld.revokedEpochs);
		assertEquals(origin.pendingFenceRevokeEpochs, decodedOld.pendingFenceRevokeEpochs);
		assertEquals(origin.quarantinedShards, decodedOld.quarantinedShards);
		assertEquals(0, decodedOld.getLeaseDurationMs());
		assertEquals(0, decodedOld.getReclaimTimeoutMs());
		assertEquals(1L, LeaseControlState.decodeShardTerm(ByteBuffer.Wrap(legacyNoTimeoutBytes), 0));

		// 3. 历史带租期裸格式记录：完整保留已绑定租期并继续拒绝不一致配置
		var legacyWithTimeoutBb = ByteBuffer.Allocate(256);
		origin.encodeLegacyForTest(legacyWithTimeoutBb, true);
		byte[] legacyWithTimeoutBytes = legacyWithTimeoutBb.Copy();
		var decodedWithTimeout = new LeaseControlState();
		decodedWithTimeout.decode(ByteBuffer.Wrap(legacyWithTimeoutBytes));
		assertEquals(30_000, decodedWithTimeout.getLeaseDurationMs());
		assertEquals(35_000, decodedWithTimeout.getReclaimTimeoutMs());
		assertThrows(IllegalStateException.class, () -> decodedWithTimeout.bindLeaseTimeouts(10_000, 12_000));

		// 4. 非法格式首字节拒绝
		var badBb = ByteBuffer.Allocate(4);
		badBb.WriteByte((byte)0xAA);
		assertThrows(IllegalStateException.class, () -> new LeaseControlState().decode(ByteBuffer.Wrap(badBb.Copy())));
		assertThrows(IllegalStateException.class,
				() -> LeaseControlState.decodeShardTerm(ByteBuffer.Wrap(badBb.Copy()), 0));
	}

	private static String sha256Hex(String text) throws Exception {
		var md = MessageDigest.getInstance("SHA-256");
		return HexFormat.of().formatHex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
	}

	@Test
	public void testDatabaseInPlaceUpgradeAndActiveLegacyLeaseShrinkProtection() throws Exception {
		String tag = UUID.randomUUID().toString();
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("mem_c2_upgrade_" + tag);
		var db = new DatabaseMemory(null, dbConf);
		try {
			var ops = db.requireDirectOperates();
			var cp = new DatabaseLeaseControlPlane(db, List.of(db));

			// 场景 A：干净停机的旧裸格式记录（无活跃租约/无隔离分片）可无缝升级为 Bean 格式并绑定自定义租约
			String cleanDep = "dep-legacy-clean-" + tag;
			var cleanLegacy = new LeaseControlState();
			cleanLegacy.electLeader(0, sha256Hex("topo-clean"), 1, 32);
			long cleanEp = cleanLegacy.allocateEpoch(0, 1L, 501, 5010L, 32, 0L);
			cleanLegacy.markClosedCleanly(0, 1L, cleanEp);
			var cleanKey = ByteBuffer.Wrap(("Zeze.LeaseControlPlane.v2." + cleanDep).getBytes(StandardCharsets.UTF_8));
			var cleanData = ByteBuffer.Allocate(128);
			cleanLegacy.encodeLegacyForTest(cleanData, false);
			ops.saveDataWithSameVersion(cleanKey, cleanData, 0L);

			var cleanCoord = GlobalLeaseCoordinator.open(
					null, cp, List.of(db), cleanDep, 0, 1, "topo-clean", 10_000, 12_000, 32);
			try {
				assertFalse(cleanCoord.isReclaiming());
				assertEquals(2L, cleanCoord.getGlobalTerm(), "升级选主应保留历史 term 并递增");
				long nextEp = cleanCoord.allocateEpochAndRegister(502, 5020L);
				assertEquals(cleanEp + 1, nextEp, "升级后 nextEpoch 必须严格单调衔接旧值");
			} finally {
				cleanCoord.close();
			}
			var upgradedRaw = ops.getDataWithVersion(cleanKey);
			assertTrue(upgradedRaw != null && upgradedRaw.data != null && !upgradedRaw.data.isEmpty());
			assertEquals(LeaseControlState.FORMAT_BEAN_V1, upgradedRaw.data.Bytes[upgradedRaw.data.ReadIndex],
					"首次写回后应原地升级为 Bean Tag 格式");

			// 场景 B：未排空的旧裸格式记录（存在活跃租约且缺失历史租期）拒绝使用低于默认值的短租约启动
			String dirtyDep = "dep-legacy-dirty-" + tag;
			var dirtyLegacy = new LeaseControlState();
			dirtyLegacy.electLeader(0, sha256Hex("topo-dirty"), 1, 32);
			long activeEp = dirtyLegacy.allocateEpoch(0, 1L, 601, 6010L, 32, 0L);
			var dirtyKey = ByteBuffer.Wrap(("Zeze.LeaseControlPlane.v2." + dirtyDep).getBytes(StandardCharsets.UTF_8));
			var dirtyData = ByteBuffer.Allocate(128);
			dirtyLegacy.encodeLegacyForTest(dirtyData, false);
			ops.saveDataWithSameVersion(dirtyKey, dirtyData, 0L);

			assertThrows(IllegalStateException.class,
					() -> GlobalLeaseCoordinator.open(
							null, cp, List.of(db), dirtyDep, 0, 1, "topo-dirty", 5_000, 6_000, 32),
					"未排空旧记录升级时禁止缩小至低于默认租约/回收窗口");

			// 使用 >= 默认租约/回收窗口（30s/35s）则正常升级并保留历史活跃租约进入 RECLAIM
			var safeCoord = GlobalLeaseCoordinator.open(
					null, cp, List.of(db), dirtyDep, 0, 1, "topo-dirty",
					AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS,
					AchillesHeelConfig.DEFAULT_GLOBAL_LEASE_RECLAIM_MS, 32);
			try {
				assertTrue(safeCoord.isReclaiming(), "未排空历史活跃租约升级后必须进入 RECLAIM");
				assertEquals(activeEp, safeCoord.lookupPendingReclaim(601, 6010L, activeEp).permissionEpoch());
			} finally {
				safeCoord.close();
			}
			var dirtyUpgraded = ops.getDataWithVersion(dirtyKey);
			assertTrue(dirtyUpgraded != null && dirtyUpgraded.data != null && !dirtyUpgraded.data.isEmpty());
			assertEquals(LeaseControlState.FORMAT_BEAN_V1, dirtyUpgraded.data.Bytes[dirtyUpgraded.data.ReadIndex]);
		} finally {
			db.close();
		}
	}
}
