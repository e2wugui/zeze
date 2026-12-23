package Zeze.Serialize;

import Zeze.Arch.Beans.BSend;
import Zeze.Builtin.Provider.Send;
import Zeze.Net.Binary;
import Zeze.Net.Protocol;
import Zeze.Net.Rpc;
import Zeze.Raft.RaftRpc;
import Zeze.Raft.UniqueRequestId;
import Zeze.Services.GlobalCacheManager.BGlobalKeyState;
import Zeze.Services.ServiceManager.BServerLoad;
import Zeze.Services.ServiceManager.BServiceInfo;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Data;
import Zeze.Transaction.DynamicBean;
import Zeze.Transaction.DynamicData;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestPreAllocSize {
	@Test
	public void testUpdatePreAllocSizeGrowthAndDecay() {
		int state = 16;
		// 单次增长限幅：16 遇到 100000 时最多涨到 max(16*4, 64) = 64
		state = ByteBuffer.PreAllocSize.nextState(state, 100_000);
		assertEquals(64, state & 0x7fff_ffff);
		assertTrue(state >= 0);

		// 连续大包 4 倍爬坡直到收敛
		state = ByteBuffer.PreAllocSize.nextState(state, 100_000);
		assertEquals(256, state);
		state = ByteBuffer.PreAllocSize.nextState(state, 100_000);
		assertEquals(1024, state);
		state = ByteBuffer.PreAllocSize.nextState(state, 100_000);
		assertEquals(4096, state);
		state = ByteBuffer.PreAllocSize.nextState(state, 100_000);
		assertEquals(16384, state);
		state = ByteBuffer.PreAllocSize.nextState(state, 100_000);
		assertEquals(65536, state);
		state = ByteBuffer.PreAllocSize.nextState(state, 100_000);
		assertEquals(100_000, state);

		// 首次明显偏小（< 1/4）：只置 pending 标志，容量不立即缩容
		int pending = ByteBuffer.PreAllocSize.nextState(state, 100);
		assertTrue(pending < 0);
		assertEquals(100_000, pending & 0x7fff_ffff);

		// 若随后恢复正常范围，清除 pending 标志且不缩容
		int cleared = ByteBuffer.PreAllocSize.nextState(pending, 50_000);
		assertTrue(cleared >= 0);
		assertEquals(100_000, cleared);

		// 连续两次明显偏小：降半并清除 pending 标志
		state = ByteBuffer.PreAllocSize.nextState(cleared, 100);
		assertTrue(state < 0);
		state = ByteBuffer.PreAllocSize.nextState(state, 100);
		assertTrue(state >= 0);
		assertEquals(50_000, state);

		// 上限保护：不超过 MAX (1 MB)
		int capped = ByteBuffer.PreAllocSize.MAX >>> 1;
		capped = ByteBuffer.PreAllocSize.nextState(capped, 10_000_000);
		assertEquals(ByteBuffer.PreAllocSize.MAX, capped);
	}

	@Test
	public void testClampAndAddOverflowSafety() {
		assertEquals(0, ByteBuffer.clampPreAllocSize(-1));
		assertEquals(0, ByteBuffer.clampPreAllocSize(0));
		assertEquals(0x4000_0000, ByteBuffer.clampPreAllocSize(Integer.MAX_VALUE));
		var pas = new ByteBuffer.PreAllocSize(1024);
		assertEquals(0x4000_0000, pas.get(Integer.MAX_VALUE));
		assertEquals(1024, pas.get(0));
		pas.reset(ByteBuffer.PreAllocSize.MAX + 123);
		assertEquals(ByteBuffer.PreAllocSize.MAX, pas.get());
		pas.reset(1);
		assertEquals(ByteBuffer.PreAllocSize.MIN, pas.get());
	}

	@Test
	public void testArchBSendNoPollutionAndLargeNoTruncate() {
		var large = new BSend(12345L, new Binary(new byte[131_072]));
		large.getLinkSids().add(1001L);
		// 两次编码让基础头部水位稳定
		ByteBuffer.encode(large);
		var bbLarge = ByteBuffer.encode(large);
		assertTrue(bbLarge.Bytes.length <= bbLarge.WriteIndex + ByteBuffer.PreAllocSize.MIN,
				"128KB BSend 应一次命中无 64KB 截断扩容，实际 capacity=" + bbLarge.Bytes.length + ", size=" + bbLarge.WriteIndex);

		// 紧接着编码 100B 小包，不得被 128KB 污染
		var small = new BSend(12345L, new Binary(new byte[100]));
		small.getLinkSids().add(1001L);
		var bbSmall = ByteBuffer.encode(small);
		assertTrue(bbSmall.Bytes.length <= 256,
				"100B BSend 不应被大包污染，实际 capacity=" + bbSmall.Bytes.length);

		// 空 Binary 边界
		var empty = new BSend(12345L, Binary.Empty);
		var bbEmpty = ByteBuffer.encode(empty);
		assertTrue(bbEmpty.WriteIndex > 0);
		assertTrue(bbEmpty.Bytes.length <= 128);
	}

	@Test
	public void testGeneratedBSendAndProtocolEncode() {
		var largeSend = new Send();
		largeSend.Argument.getLinkSids().add(1001L);
		largeSend.Argument.setProtocolType(999L);
		largeSend.Argument.setProtocolWholeData(new Binary(new byte[131_072]));
		largeSend.encode();
		var bbLarge = largeSend.encode();
		assertTrue(bbLarge.Bytes.length < 132_000,
				"Protocol.encode(128KB Send) 不应因 64KB 截断翻倍扩容到 256KB，实际 capacity=" + bbLarge.Bytes.length);

		var smallSend = new Send();
		smallSend.Argument.getLinkSids().add(1001L);
		smallSend.Argument.setProtocolType(999L);
		smallSend.Argument.setProtocolWholeData(new Binary(new byte[100]));
		var bbSmall = smallSend.encode();
		assertTrue(bbSmall.Bytes.length <= 256,
				"Protocol.encode(100B Send) 不应被大包污染，实际 capacity=" + bbSmall.Bytes.length);

		// 验证 Data 路径同样无污染
		var largeData = new Zeze.Builtin.Provider.BSend.Data();
		largeData.getLinkSids().add(1001L);
		largeData.setProtocolType(999L);
		largeData.setProtocolWholeData(new Binary(new byte[131_072]));
		ByteBuffer.encode(largeData);
		var smallData = new Zeze.Builtin.Provider.BSend.Data();
		smallData.getLinkSids().add(1001L);
		smallData.setProtocolType(999L);
		smallData.setProtocolWholeData(new Binary(new byte[100]));
		var bbSmallData = ByteBuffer.encode(smallData);
		assertTrue(bbSmallData.Bytes.length <= 256,
				"BSend.Data 不应被大包污染，实际 capacity=" + bbSmallData.Bytes.length);
	}

	@Test
	public void testNeedUpdatePreAllocSize() {
		assertFalse(ByteBuffer.PreAllocSize.needUpdate(1024, 1024));
		assertFalse(ByteBuffer.PreAllocSize.needUpdate(1024, 512));
		assertFalse(ByteBuffer.PreAllocSize.needUpdate(1024, 256));
		assertTrue(ByteBuffer.PreAllocSize.needUpdate(1024, 255));
		assertTrue(ByteBuffer.PreAllocSize.needUpdate(1024, 1025));

		// 上限已达 MAX 时，更大包不应反复空写
		assertFalse(ByteBuffer.PreAllocSize.needUpdate(ByteBuffer.PreAllocSize.MAX, ByteBuffer.PreAllocSize.MAX + 1));

		// 处于 pending（最高位为 1）时，稳态包必须放行以清除标志
		int pending = 100_000 | 0x8000_0000;
		assertTrue(ByteBuffer.PreAllocSize.needUpdate(pending, 50_000));
		int cleared = ByteBuffer.PreAllocSize.nextState(pending, 50_000);
		assertTrue(cleared >= 0);
		assertEquals(100_000, cleared);
		assertFalse(ByteBuffer.PreAllocSize.needUpdate(cleared, 50_000));
	}

	@Test
	public void testPendingClearedViaEncodePath() {
		class AdaptiveEncodable implements Encodable {
			final ByteBuffer.PreAllocSize pas = new ByteBuffer.PreAllocSize();
			int payloadSize = 16;

			@Override
			public void encode(ByteBuffer bb) {
				bb.EnsureWrite(payloadSize);
				bb.WriteIndex += payloadSize;
			}

			@Override
			public int preAllocSize() {
				return pas.get();
			}

			@Override
			public void preAllocSize(int size) {
				pas.record(size);
			}
		}

		var obj = new AdaptiveEncodable();
		obj.payloadSize = 4096;
		for (int i = 0; i < 6; i++)
			ByteBuffer.encode(obj);
		assertEquals(4096, obj.pas.rawState());

		// 第 1 次小包：仅置 pending，不降半
		obj.payloadSize = 100;
		ByteBuffer.encode(obj);
		assertTrue(obj.pas.rawState() < 0);
		assertEquals(4096, obj.pas.get());

		// 中间出现正常包：通过真实 ByteBuffer.encode 路径清掉 pending，容量不缩
		obj.payloadSize = 2000;
		ByteBuffer.encode(obj);
		assertTrue(obj.pas.rawState() >= 0);
		assertEquals(4096, obj.pas.rawState());

		// 再次出现第 1 次小包：仍应只置 pending，不降半
		obj.payloadSize = 100;
		ByteBuffer.encode(obj);
		assertTrue(obj.pas.rawState() < 0);
		assertEquals(4096, obj.pas.get());

		// 连续第 2 次小包：此时才真正降半并清 pending
		ByteBuffer.encode(obj);
		assertTrue(obj.pas.rawState() >= 0);
		assertEquals(2048, obj.pas.rawState());
	}

	@Test
	public void testLargeBinaryDoesNotMaskBaseDecay() {
		var largeBin = new Binary(new byte[65_536]);

		// 1) 生成 Bean：Zeze.Builtin.Provider.BSend
		var wideGen = new Zeze.Builtin.Provider.BSend();
		for (long i = 0; i < 3000; i++)
			wideGen.getLinkSids().add(i + 1);
		for (int i = 0; i < 10; i++)
			ByteBuffer.encode(wideGen);
		var emptyGen = new Zeze.Builtin.Provider.BSend();
		assertTrue(emptyGen.preAllocSize() >= 4096, "预热基线应 >= 4096，实际=" + emptyGen.preAllocSize());

		var maskedGen = new Zeze.Builtin.Provider.BSend();
		maskedGen.getLinkSids().add(1L);
		maskedGen.setProtocolWholeData(largeBin);
		for (int i = 0; i < 30; i++)
			ByteBuffer.encode(maskedGen);
		assertTrue(emptyGen.preAllocSize() <= 64,
				"BSend 基线水位不应被 64KB Binary 遮蔽，实际=" + emptyGen.preAllocSize());

		// 2) 生成 Data：Zeze.Builtin.Provider.BSend.Data
		var wideData = new Zeze.Builtin.Provider.BSend.Data();
		for (long i = 0; i < 3000; i++)
			wideData.getLinkSids().add(i + 1);
		for (int i = 0; i < 10; i++)
			ByteBuffer.encode(wideData);
		var emptyData = new Zeze.Builtin.Provider.BSend.Data();
		assertTrue(emptyData.preAllocSize() >= 4096, "BSend.Data 预热基线应 >= 4096，实际=" + emptyData.preAllocSize());

		var maskedData = new Zeze.Builtin.Provider.BSend.Data();
		maskedData.getLinkSids().add(1L);
		maskedData.setProtocolWholeData(largeBin);
		for (int i = 0; i < 30; i++)
			ByteBuffer.encode(maskedData);
		assertTrue(emptyData.preAllocSize() <= 64,
				"BSend.Data 基线水位不应被 64KB Binary 遮蔽，实际=" + emptyData.preAllocSize());

		// 3) Protocol.encode()：Send（Argument 为手写 Zeze.Arch.Beans.BSend）
		var emptyArch = new BSend(1L, Binary.Empty);
		var wideSend = new Send();
		for (long i = 0; i < 3000; i++)
			wideSend.Argument.getLinkSids().add(i + 1);
		for (int i = 0; i < 10; i++)
			wideSend.encode();
		assertTrue(emptyArch.preAllocSize() >= 4096, "Send 预热基线应 >= 4096，实际=" + emptyArch.preAllocSize());

		var maskedSend = new Send();
		maskedSend.Argument.getLinkSids().add(1L);
		maskedSend.Argument.setProtocolWholeData(largeBin);
		for (int i = 0; i < 30; i++)
			maskedSend.encode();
		assertTrue(emptyArch.preAllocSize() <= 64,
				"Protocol.encode(Send) 基线水位不应被 64KB Binary 遮蔽，实际=" + emptyArch.preAllocSize());

		// 4) 手写 Bean：Zeze.Arch.Beans.BSend
		var wideArch = new BSend(1L, Binary.Empty);
		for (long i = 0; i < 3000; i++)
			wideArch.getLinkSids().add(i + 1);
		for (int i = 0; i < 10; i++)
			ByteBuffer.encode(wideArch);
		assertTrue(emptyArch.preAllocSize() >= 4096, "Arch.BSend 预热基线应 >= 4096，实际=" + emptyArch.preAllocSize());

		var maskedArch = new BSend(1L, largeBin);
		maskedArch.getLinkSids().add(1L);
		for (int i = 0; i < 30; i++)
			ByteBuffer.encode(maskedArch);
		assertTrue(emptyArch.preAllocSize() <= 64,
				"Arch.BSend 基线水位不应被 64KB Binary 遮蔽，实际=" + emptyArch.preAllocSize());
	}

	@Test
	public void testDirectPreAllocSizeCallbackOnCustomEncodable() {
		int[] calls = {0};
		int[] lastSize = {-1};
		Encodable custom = new Encodable() {
			@Override
			public void encode(ByteBuffer bb) {
				bb.EnsureWrite(512);
				bb.WriteIndex += 512;
			}

			@Override
			public int preAllocSize() {
				return 1024;
			}

			@Override
			public void preAllocSize(int size) {
				calls[0]++;
				lastSize[0] = size;
			}
		};

		ByteBuffer.encode(custom);
		assertEquals(1, calls[0]);
		assertEquals(512, lastSize[0]);
	}

	@Test
	public void testHandWrittenServiceBeansBinaryStripping() {
		var largeBin = new Binary(new byte[65_536]);
		var smallBin = new Binary(new byte[16]);

		// BGlobalKeyState：含 null 边界与大 globalKey 剥离
		var gksNull = new BGlobalKeyState();
		assertTrue(gksNull.preAllocSize() > 0);
		gksNull.preAllocSize(20);
		var gksLarge = new BGlobalKeyState();
		gksLarge.globalKey = largeBin;
		ByteBuffer.encode(gksLarge);
		ByteBuffer.encode(gksLarge);
		var gksSmall = new BGlobalKeyState();
		gksSmall.globalKey = smallBin;
		var gksSmallBb = ByteBuffer.encode(gksSmall);
		assertTrue(gksSmallBb.Bytes.length <= 128,
				"BGlobalKeyState 不应被大 globalKey 污染，实际 capacity=" + gksSmallBb.Bytes.length);

		// BServerLoad：大 param 剥离
		var loadLarge = new BServerLoad();
		loadLarge.ip = "127.0.0.1";
		loadLarge.port = 1234;
		loadLarge.param = largeBin;
		ByteBuffer.encode(loadLarge);
		ByteBuffer.encode(loadLarge);
		var loadSmall = new BServerLoad();
		loadSmall.ip = "127.0.0.1";
		loadSmall.port = 1234;
		loadSmall.param = smallBin;
		var loadSmallBb = ByteBuffer.encode(loadSmall);
		assertTrue(loadSmallBb.Bytes.length <= 128,
				"BServerLoad 不应被大 param 污染，实际 capacity=" + loadSmallBb.Bytes.length);

		// BServiceInfo：大 extraInfo 剥离
		var infoLarge = new BServiceInfo("svc", "1", 0L, "127.0.0.1", 8080, largeBin);
		ByteBuffer.encode(infoLarge);
		ByteBuffer.encode(infoLarge);
		var infoSmall = new BServiceInfo("svc", "1", 0L, "127.0.0.1", 8080, smallBin);
		var infoSmallBb = ByteBuffer.encode(infoSmall);
		assertTrue(infoSmallBb.Bytes.length <= 128,
				"BServiceInfo 不应被大 extraInfo 污染，实际 capacity=" + infoSmallBb.Bytes.length);
	}

	@Test
	public void testProtocolRpcRaftAndDynamicExactHeaderAndFeedback() {
		class ProbeBean extends Bean {
			int payloadLen = 32;
			int recordedCount;
			int lastRecorded = -1;

			ProbeBean(int payloadLen) {
				this.payloadLen = payloadLen;
			}

			@Override
			public void encode(ByteBuffer bb) {
				bb.EnsureWrite(payloadLen);
				bb.WriteIndex += payloadLen;
			}

			@Override
			public void decode(IByteBuffer bb) {
			}

			@Override
			public int preAllocSize() {
				return payloadLen;
			}

			@Override
			public void preAllocSize(int size) {
				recordedCount++;
				lastRecorded = size;
			}
		}

		class ProbeData extends Data {
			int payloadLen = 32;
			int recordedCount;
			int lastRecorded = -1;

			ProbeData(int payloadLen) {
				this.payloadLen = payloadLen;
			}

			@Override
			public void encode(ByteBuffer bb) {
				bb.EnsureWrite(payloadLen);
				bb.WriteIndex += payloadLen;
			}

			@Override
			public void decode(IByteBuffer bb) {
			}

			@Override
			public void assign(Bean b) {
			}

			@Override
			public Bean toBean() {
				throw new UnsupportedOperationException();
			}

			@Override
			public void reset() {
			}

			@Override
			public Data copy() {
				return new ProbeData(payloadLen);
			}

			@Override
			public int preAllocSize() {
				return payloadLen;
			}

			@Override
			public void preAllocSize(int size) {
				recordedCount++;
				lastRecorded = size;
			}
		}

		// 1) Protocol: resultCode == 0 与 resultCode == 1_000_000L
		var p = new Protocol<ProbeBean>() {
			@Override
			public int getModuleId() {
				return 1;
			}

			@Override
			public int getProtocolId() {
				return 2;
			}
		};
		p.Argument = new ProbeBean(40);
		assertEquals(1 + 40, p.preAllocSize());
		var pbb0 = p.encode();
		assertEquals(Protocol.HEADER_SIZE + 1 + 40, pbb0.WriteIndex);
		assertEquals(pbb0.WriteIndex, pbb0.Bytes.length);
		assertEquals(1, p.Argument.recordedCount);
		assertEquals(40, p.Argument.lastRecorded);

		p.setResultCode(1_000_000L);
		int rcSize = ByteBuffer.WriteLongSize(1_000_000L);
		assertEquals(1 + rcSize + 40, p.preAllocSize());
		var pbb1 = p.encode();
		assertEquals(Protocol.HEADER_SIZE + 1 + rcSize + 40, pbb1.WriteIndex);
		assertEquals(pbb1.WriteIndex, pbb1.Bytes.length);
		assertEquals(2, p.Argument.recordedCount);
		assertEquals(40, p.Argument.lastRecorded);

		// 2) Rpc: Request / 普通 Response / resultEncoded != null
		class TestRpc extends Rpc<ProbeBean, ProbeBean> {
			TestRpc() {
				Argument = new ProbeBean(50);
				Result = new ProbeBean(60);
			}

			void setResultEncoded(Binary bin) {
				resultEncoded = bin;
			}

			@Override
			public int getModuleId() {
				return 1;
			}

			@Override
			public int getProtocolId() {
				return 3;
			}
		}
		var rpc = new TestRpc();
		rpc.setSessionId(123_456L);
		int sidSize = ByteBuffer.WriteLongSize(123_456L);
		assertEquals(1 + sidSize + 50, rpc.preAllocSize());
		var rbbReq = rpc.encode();
		assertEquals(Protocol.HEADER_SIZE + 1 + sidSize + 50, rbbReq.WriteIndex);
		assertEquals(rbbReq.WriteIndex, rbbReq.Bytes.length);
		assertEquals(50, rpc.Argument.lastRecorded);

		rpc.setRequest(false);
		rpc.setResultCode(-999_999L);
		int resRcSize = ByteBuffer.WriteLongSize(-999_999L);
		assertEquals(1 + resRcSize + sidSize + 60, rpc.preAllocSize());
		var rbbRes = rpc.encode();
		assertEquals(Protocol.HEADER_SIZE + 1 + resRcSize + sidSize + 60, rbbRes.WriteIndex);
		assertEquals(rbbRes.WriteIndex, rbbRes.Bytes.length);
		assertEquals(60, rpc.Result.lastRecorded);

		int beforeEncodedCalls = rpc.Result.recordedCount;
		var preEncoded = new Binary(new byte[77]);
		rpc.setResultEncoded(preEncoded);
		assertEquals(1 + resRcSize + sidSize + 77, rpc.preAllocSize());
		var rbbPre = rpc.encode();
		assertEquals(Protocol.HEADER_SIZE + 1 + resRcSize + sidSize + 77, rbbPre.WriteIndex);
		assertEquals(rbbPre.WriteIndex, rbbPre.Bytes.length);
		assertEquals(beforeEncodedCalls, rpc.Result.recordedCount, "resultEncoded 路径不得误回写 Result");

		// 3) UniqueRequestId（含非 ASCII）与 RaftRpc（含 128KB encodeRequest 不截断且精确回写）
		var uid = new UniqueRequestId();
		uid.setClientId("节点-αβγ");
		uid.setRequestId(987_654_321L);
		var uidBb = ByteBuffer.Allocate(0);
		uid.encode(uidBb);
		assertEquals(uidBb.WriteIndex, uid.preAllocSize());

		class TestRaftRpc extends RaftRpc<ProbeBean, ProbeBean> {
			TestRaftRpc() {
				Argument = new ProbeBean(131_072);
				Result = new ProbeBean(32);
			}

			void setResultEncoded(Binary bin) {
				resultEncoded = bin;
			}

			@Override
			public int getModuleId() {
				return 1;
			}

			@Override
			public int getProtocolId() {
				return 4;
			}
		}
		var raft = new TestRaftRpc();
		raft.setSessionId(42L);
		raft.setUnique(uid);
		raft.setCreateTime(1_700_000_000_000L);
		var raftReqBb = raft.encodeRequest();
		assertEquals(raftReqBb.WriteIndex, raftReqBb.Bytes.length, "128KB RaftRpc.encodeRequest 应一次命中无 64KB 截断");
		assertEquals(131_072, raft.Argument.lastRecorded);

		var raftEncBb = raft.encode();
		assertEquals(raftEncBb.WriteIndex, raftEncBb.Bytes.length);
		assertEquals(131_072, raft.Argument.lastRecorded);

		raft.setRequest(false);
		raft.setResultEncoded(new Binary(new byte[88]));
		int raftResCalls = raft.Result.recordedCount;
		var raftPreBb = raft.encode();
		assertEquals(raftPreBb.WriteIndex, raftPreBb.Bytes.length);
		assertEquals(raftResCalls, raft.Result.recordedCount, "RaftRpc resultEncoded 路径不得误回写 Result");

		// 4) DynamicBean / DynamicData 精确 specialTypeId 头长与回写
		long longTypeId = 1_234_567_890_123L;
		int typeIdSize = ByteBuffer.WriteLongSize(longTypeId);
		var probeBean = new ProbeBean(44);
		var dynBean = new DynamicBean(1, probeBean) {
			@Override
			public long toTypeId(Bean value) {
				return longTypeId;
			}

			@Override
			public @Nullable Bean toBean(long id) {
				return probeBean;
			}

			@Override
			protected DynamicBean createCopy(Bean value) {
				return this;
			}
		};
		assertEquals(typeIdSize + 44, dynBean.preAllocSize());
		var dbBb = ByteBuffer.encode(dynBean);
		assertEquals(typeIdSize + 44, dbBb.WriteIndex);
		assertEquals(dbBb.WriteIndex, dbBb.Bytes.length);
		assertEquals(44, probeBean.lastRecorded);

		var probeData = new ProbeData(55);
		var dynData = new DynamicData() {
			@Override
			public long toTypeId(Data value) {
				return longTypeId;
			}

			@Override
			public @Nullable Data toData(long id) {
				return probeData;
			}
		};
		dynData.setData(probeData);
		assertEquals(typeIdSize + 55, dynData.preAllocSize());
		var ddBb = ByteBuffer.encode(dynData);
		assertEquals(typeIdSize + 55, ddBb.WriteIndex);
		assertEquals(ddBb.WriteIndex, ddBb.Bytes.length);
		assertEquals(55, probeData.lastRecorded);
	}
}
