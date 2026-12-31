package Zeze.Services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import Zeze.Serialize.ByteBuffer;
import Zeze.Services.LeaseControlPlane.ActiveLeaseRecord;
import Zeze.Services.LeaseControlPlane.ControlMode;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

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
		assertThrows(IllegalStateException.class, () -> decoded.bindLeaseTimeouts(10_000, 12_000));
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
		rec.encode(recBb);
		byte[] recRaw = recBb.Copy();
		var recExt = ByteBuffer.Allocate(recRaw.length + 16);
		recExt.Append(recRaw, 0, recRaw.length - 1);
		recExt.WriteTag(5, 9, ByteBuffer.BYTES);
		recExt.WriteString("extra-lease-meta");
		recExt.WriteByte(0);
		assertEquals(rec, ActiveLeaseRecord.decodeRecord(ByteBuffer.Wrap(recExt.Copy())));
	}

	@Test
	public void testRejectNonBeanHeaders() {
		for (byte header : new byte[]{0, 1, 2, 99}) {
			var data = new byte[32];
			data[0] = header;
			assertThrows(IllegalStateException.class, () -> new LeaseControlState().decode(ByteBuffer.Wrap(data)));
			assertThrows(IllegalStateException.class, () -> LeaseControlState.decodeShardTerm(ByteBuffer.Wrap(data), 0));
		}
	}
}
