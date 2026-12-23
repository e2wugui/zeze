package Zeze.Raft.RocksRaft;

import Zeze.Config;
import Zeze.Net.Binary;
import Zeze.Raft.IRaftRpc;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RaftLog;
import Zeze.Raft.RocksRaft.Record.RootInfo;
import Zeze.Raft.UniqueRequestId;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Util.Task;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证 RocksRaft Record.flush / Rocks.flush 批次内复用 ByteBuffer 的正确性：
 * 超大记录释放缓冲避免滞留、删除与小记录无残留、preAllocSize 水位正常回写，
 * 以及 atomicLongs / uniqueAppliedStub / appliedWatermark 批量原子落盘。
 */
@Fast
public class TestRecordFlushBufferReuse {
	private static final String RAFT_NAME = "127.0.0.1:17655";
	private static final String TEMPLATE_NAME = "tFlushReuse";

	public static final class BPayloadBean extends Bean {
		private final ByteBuffer.PreAllocSize preAlloc = new ByteBuffer.PreAllocSize();
		private byte[] data = ByteBuffer.Empty;

		public BPayloadBean() {
		}

		public BPayloadBean(byte[] data) {
			this.data = data;
		}

		public byte[] getData() {
			return data;
		}

		@Override
		public int preAllocSize() {
			return preAlloc.get();
		}

		@Override
		public void preAllocSize(int size) {
			preAlloc.record(size);
		}

		@Override
		public Bean copy() {
			return new BPayloadBean(data.clone());
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteBytes(data);
		}

		@Override
		public void decode(IByteBuffer bb) {
			data = bb.ReadBytes();
		}

		@Override
		protected void initChildrenRootInfo(@Nullable RootInfo root) {
		}

		@Override
		public void followerApply(Log log) {
		}

		@Override
		public void leaderApplyNoRecursive(Log vlog) {
		}
	}

	private static final class StubUniqueRequest implements IRaftRpc {
		private final UniqueRequestId unique;
		private final long createTime;

		StubUniqueRequest(String clientId, long requestId, long createTime) {
			unique = new UniqueRequestId();
			unique.setClientId(clientId);
			unique.setRequestId(requestId);
			this.createTime = createTime;
		}

		@Override
		public UniqueRequestId getUnique() {
			return unique;
		}

		@Override
		public void setUnique(UniqueRequestId value) {
		}

		@Override
		public long getCreateTime() {
			return createTime;
		}

		@Override
		public void setCreateTime(long value) {
		}

		@Override
		public long getSendTime() {
			return 0;
		}

		@Override
		public void setSendTime(long value) {
		}
	}

	private static RaftConfig newRaftConfig(Path dbHome) {
		var escaped = dbHome.toString().replace("&", "&amp;").replace("\"", "&quot;");
		return RaftConfig.loadFromString("""
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="%s" DbHome="%s">
					<node Host="127.0.0.1" Port="17655"/>
					<node Host="127.0.0.1" Port="17656"/>
					<node Host="127.0.0.1" Port="17657"/>
				</raft>
				""".formatted(RAFT_NAME, escaped));
	}

	@BeforeEach
	public void setUp() throws Exception {
		// 该主机不支持 rocksdbjni 使用的 BMI2 指令。
		Assumptions.assumeFalse(
				InetAddress.getLocalHost().getHostName().equals("DESKTOP-48A4UQ1"), "BMI2 unavailable");
		Task.tryInitThreadPool();
	}

	private static Rocks newRocks(Path dbHome) throws Exception {
		var rocks = new Rocks(RAFT_NAME, RocksMode.Pessimism, newRaftConfig(dbHome), new Config());
		rocks.registerTableTemplate(TEMPLATE_NAME, Integer.class, BPayloadBean.class);
		return rocks;
	}

	private static Record<Integer> newRecord(Table<Integer, BPayloadBean> table, int key, @Nullable BPayloadBean value) {
		var r = new Record<>(Integer.class);
		r.setTable(table);
		r.setKey(key);
		r.setValue(value);
		return r;
	}

	private static byte @Nullable [] readRaw(Table<Integer, BPayloadBean> table, int key) throws Exception {
		var keyBB = ByteBuffer.Allocate();
		table.encodeKey(keyBB, key);
		return table.getRocksTable().get(keyBB.Bytes, 0, keyBB.WriteIndex);
	}

	private static byte[] pattern(int length, byte seed) {
		var bytes = new byte[length];
		Arrays.fill(bytes, seed);
		if (length > 0) {
			bytes[0] = (byte)(seed ^ 0x5A);
			bytes[length - 1] = (byte)(seed ^ 0xA5);
		}
		return bytes;
	}

	@Test
	public void recordFlushReusesBuffersAndReleasesOversized(@TempDir Path tempDir) throws Exception {
		try (var rocks = newRocks(tempDir)) {
			var table = requireNonNull(rocks.<Integer, BPayloadBean>getTableTemplate(TEMPLATE_NAME)).openTable(0);
			var storage = requireNonNull(rocks.getStorage());

			// 预置待删除记录
			var deletedSeed = newRecord(table, 3, new BPayloadBean(pattern(32, (byte)7)));
			try (var batch = storage.borrowBatch()) {
				deletedSeed.flush(batch);
				batch.commit();
			}
			assertNotNull(readRaw(table, 3));

			var small1 = new BPayloadBean(pattern(12, (byte)1));
			var medium = new BPayloadBean(pattern(128, (byte)5));
			var huge = new BPayloadBean(pattern(Record.MAX_RETAINED_FLUSH_BUFFER_BYTES + 1024, (byte)2));
			var small2 = new BPayloadBean(pattern(8, (byte)3));
			var emptyVal = new BPayloadBean(ByteBuffer.Empty);

			var keyBB = ByteBuffer.Allocate(32);
			var valueBB = ByteBuffer.Allocate(0);
			try (var batch = storage.borrowBatch()) {
				newRecord(table, 1, small1).flush(batch, keyBB, valueBB);
				assertTrue(valueBB.capacity() <= Record.MAX_RETAINED_FLUSH_BUFFER_BYTES);
				assertEquals(ByteBuffer.PreAllocSize.MIN, small1.preAllocSize());

				newRecord(table, 6, medium).flush(batch, keyBB, valueBB);
				// 单次增长限幅为 max(MIN * 4, 64) = 64，证明 flush 确实调用了 value.preAllocSize(writeIndex)
				assertEquals(64, medium.preAllocSize());
				newRecord(table, 6, medium).flush(batch, keyBB, valueBB);
				assertEquals(ByteBuffer.WriteUIntSize(128) + 128, medium.preAllocSize());

				newRecord(table, 2, huge).flush(batch, keyBB, valueBB);
				// 超大缓冲必须在 flush 后释放，避免滞留在共享复用缓冲上
				assertEquals(0, valueBB.capacity());
				assertTrue(huge.preAllocSize() > ByteBuffer.PreAllocSize.MIN);

				// 删除记录（value == null）
				newRecord(table, 3, null).flush(batch, keyBB, valueBB);

				// 紧跟小记录：长度精确、无脏字节残留
				newRecord(table, 4, small2).flush(batch, keyBB, valueBB);
				assertEquals(ByteBuffer.PreAllocSize.MIN, small2.preAllocSize());

				// 空载荷边界
				newRecord(table, 5, emptyVal).flush(batch, keyBB, valueBB);
				batch.commit();
			}

			var decoded1 = new BPayloadBean();
			decoded1.decode(ByteBuffer.Wrap(requireNonNull(readRaw(table, 1))));
			assertArrayEquals(small1.getData(), decoded1.getData());

			var decoded6 = new BPayloadBean();
			decoded6.decode(ByteBuffer.Wrap(requireNonNull(readRaw(table, 6))));
			assertArrayEquals(medium.getData(), decoded6.getData());

			var decoded2 = new BPayloadBean();
			decoded2.decode(ByteBuffer.Wrap(requireNonNull(readRaw(table, 2))));
			assertArrayEquals(huge.getData(), decoded2.getData());

			assertNull(readRaw(table, 3));

			var decoded4 = new BPayloadBean();
			decoded4.decode(ByteBuffer.Wrap(requireNonNull(readRaw(table, 4))));
			assertArrayEquals(small2.getData(), decoded4.getData());

			var decoded5 = new BPayloadBean();
			decoded5.decode(ByteBuffer.Wrap(requireNonNull(readRaw(table, 5))));
			assertArrayEquals(ByteBuffer.Empty, decoded5.getData());
		}
	}

	@Test
	public void rocksFlushWritesRecordsAtomicLongsStubAndWatermark(@TempDir Path tempDir) throws Exception {
		try (var rocks = newRocks(tempDir)) {
			var table = requireNonNull(rocks.<Integer, BPayloadBean>getTableTemplate(TEMPLATE_NAME)).openTable(0);
			var huge = new BPayloadBean(pattern(Record.MAX_RETAINED_FLUSH_BUFFER_BYTES + 2048, (byte)9));
			var small = new BPayloadBean(pattern(10, (byte)4));
			var records = List.<Record<?>>of(
					newRecord(table, 100, huge),
					newRecord(table, 101, small)
			);

			var req = new StubUniqueRequest("client-reuse", 42L, System.currentTimeMillis());
			var changes = new Changes(rocks, null, req);
			var expectedRpcResult = new Binary(new byte[]{1, 2, 3, 4});
			changes.setRpcResult(expectedRpcResult);
			changes.getAtomicLongs().put(7, 987654321L);
			var raftLog = new RaftLog(3, 11, changes);

			rocks.flush(records, changes, true, raftLog);

			var decodedHuge = new BPayloadBean();
			decodedHuge.decode(ByteBuffer.Wrap(requireNonNull(readRaw(table, 100))));
			assertArrayEquals(huge.getData(), decodedHuge.getData());

			var decodedSmall = new BPayloadBean();
			decodedSmall.decode(ByteBuffer.Wrap(requireNonNull(readRaw(table, 101))));
			assertArrayEquals(small.getData(), decodedSmall.getData());

			// 验证 atomicLongs 已写入 RocksDB（key=UInt(7), value=Long(987654321L)）
			var atomicTable = requireNonNull(requireNonNull(rocks.getStorage()).getTable("Zeze.Raft.RocksRaft.AtomicLongs"));
			var atomicKey = ByteBuffer.Allocate(5);
			atomicKey.WriteUInt(7);
			var atomicBytes = atomicTable.get(atomicKey.CopyIf());
			assertNotNull(atomicBytes);
			assertEquals(987654321L, ByteBuffer.Wrap(atomicBytes).ReadLong());

			// 验证 uniqueAppliedStub 已写入 RocksDB 且解码一致
			var stub = rocks.getUniqueAppliedStub(req);
			assertNotNull(stub);
			assertTrue(stub.isApplied());
			assertEquals(expectedRpcResult, stub.getRpcResult());

			// 验证 appliedWatermark 已写入 RocksDB（index=11, term=3）
			var watermarkTable = requireNonNull(requireNonNull(rocks.getStorage()).getTable("Zeze.Raft.RocksRaft.AppliedWatermark"));
			var wmBytes = watermarkTable.get(new byte[]{0});
			assertNotNull(wmBytes);
			var wmBB = ByteBuffer.Wrap(wmBytes);
			assertEquals(11L, wmBB.ReadLong());
			assertEquals(3L, wmBB.ReadLong());
		}
	}
}
