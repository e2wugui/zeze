package Zeze.Serialize;

import Zeze.Arch.Beans.BSend;
import Zeze.Builtin.Provider.Send;
import Zeze.Net.Binary;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestPreAllocSize {
	@Test
	public void testUpdatePreAllocSizeGrowthAndDecay() {
		int state = 16;
		// 单次增长限幅：16 遇到 100000 时最多涨到 max(16*4, 64) = 64
		state = ByteBuffer.updatePreAllocSize(state, 100_000);
		assertEquals(64, state & ByteBuffer.PRE_ALLOC_SIZE_MASK);
		assertTrue(state >= 0);

		// 连续大包 4 倍爬坡直到收敛
		state = ByteBuffer.updatePreAllocSize(state, 100_000);
		assertEquals(256, state);
		state = ByteBuffer.updatePreAllocSize(state, 100_000);
		assertEquals(1024, state);
		state = ByteBuffer.updatePreAllocSize(state, 100_000);
		assertEquals(4096, state);
		state = ByteBuffer.updatePreAllocSize(state, 100_000);
		assertEquals(16384, state);
		state = ByteBuffer.updatePreAllocSize(state, 100_000);
		assertEquals(65536, state);
		state = ByteBuffer.updatePreAllocSize(state, 100_000);
		assertEquals(100_000, state);

		// 首次明显偏小（< 1/4）：只置 pending 标志，容量不立即缩容
		int pending = ByteBuffer.updatePreAllocSize(state, 100);
		assertTrue(pending < 0);
		assertEquals(100_000, pending & ByteBuffer.PRE_ALLOC_SIZE_MASK);

		// 若随后恢复正常范围，清除 pending 标志且不缩容
		int cleared = ByteBuffer.updatePreAllocSize(pending, 50_000);
		assertTrue(cleared >= 0);
		assertEquals(100_000, cleared);

		// 连续两次明显偏小：降半并清除 pending 标志
		state = ByteBuffer.updatePreAllocSize(cleared, 100);
		assertTrue(state < 0);
		state = ByteBuffer.updatePreAllocSize(state, 100);
		assertTrue(state >= 0);
		assertEquals(50_000, state);

		// 上限保护：不超过 PRE_ALLOC_SIZE_MAX (1 MB)
		int capped = ByteBuffer.PRE_ALLOC_SIZE_MAX >>> 1;
		capped = ByteBuffer.updatePreAllocSize(capped, 10_000_000);
		assertEquals(ByteBuffer.PRE_ALLOC_SIZE_MAX, capped);
	}

	@Test
	public void testClampAndAddOverflowSafety() {
		assertEquals(0, ByteBuffer.clampPreAllocSize(-1));
		assertEquals(0, ByteBuffer.clampPreAllocSize(0));
		assertEquals(0x4000_0000, ByteBuffer.clampPreAllocSize(Integer.MAX_VALUE));
		assertEquals(0x4000_0000, ByteBuffer.addPreAllocSize(1024, Integer.MAX_VALUE));
		assertEquals(1024, ByteBuffer.addPreAllocSize(1024 | 0x8000_0000, 0));
	}

	@Test
	public void testArchBSendNoPollutionAndLargeNoTruncate() {
		var large = new BSend(12345L, new Binary(new byte[131_072]));
		large.getLinkSids().add(1001L);
		// 两次编码让基础头部水位稳定
		ByteBuffer.encode(large);
		var bbLarge = ByteBuffer.encode(large);
		assertTrue(bbLarge.Bytes.length <= bbLarge.WriteIndex + ByteBuffer.PRE_ALLOC_SIZE_MIN,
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
}
