package Zeze.Transaction;

import java.util.List;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.NioByteBuffer;
import Zeze.Transaction.Collections.PList1;
import Zeze.Transaction.Collections.PList2;
import Zeze.Transaction.Collections.PMap1;
import Zeze.Transaction.Collections.PMap2;
import Zeze.Transaction.Collections.PSet1;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestCollectionDecodeCapacity {
	private static IByteBuffer countOnly(boolean nio, int count) {
		var bb = ByteBuffer.Allocate();
		bb.WriteUInt(count);
		var bytes = bb.Copy();
		return nio ? NioByteBuffer.Wrap(bytes, bytes.length) : ByteBuffer.Wrap(bytes);
	}

	private static void assertTruncated(Runnable decode) {
		// MAX_VALUE makes HotSpot reject the array length before consuming heap. Translate
		// that VM error to an ordinary assertion so JUnit can finish the other cases.
		assertThrows(IllegalStateException.class, () -> {
			try {
				decode.run();
			} catch (OutOfMemoryError e) {
				throw new AssertionError("untrusted count reached array allocation: " + e);
			}
		});
	}

	@ParameterizedTest(name = "nio={0}")
	@ValueSource(booleans = {false, true})
	void listValueRejectsTruncatedHugeCount(boolean nio) {
		assertTruncated(() -> new PList1<>(Integer.class).decode(countOnly(nio, Integer.MAX_VALUE)));
	}

	@ParameterizedTest(name = "nio={0}")
	@ValueSource(booleans = {false, true})
	void listBeanRejectsTruncatedHugeCount(boolean nio) {
		assertTruncated(() -> new PList2<>(EmptyBean.class).decode(countOnly(nio, Integer.MAX_VALUE)));
	}

	@ParameterizedTest(name = "nio={0}")
	@ValueSource(booleans = {false, true})
	void setRejectsTruncatedHugeCount(boolean nio) {
		assertTruncated(() -> new PSet1<>(Integer.class).decode(countOnly(nio, Integer.MAX_VALUE)));
	}

	@ParameterizedTest(name = "nio={0}")
	@ValueSource(booleans = {false, true})
	void mapValueRejectsTruncatedHugeCount(boolean nio) {
		assertTruncated(() -> new PMap1<>(Integer.class, Integer.class).decode(countOnly(nio, 1_700_000_000)));
	}

	@ParameterizedTest(name = "nio={0}")
	@ValueSource(booleans = {false, true})
	void mapBeanRejectsTruncatedHugeCount(boolean nio) {
		assertTruncated(() -> new PMap2<>(Integer.class, demo.Bean1.class).decode(countOnly(nio, 1_700_000_000)));
	}

	@Test
	public void testDecodeNegativeSize() {
		// FND2-Z1-2联动（PList1同型）：恶意/损坏流的无符号集合长度varint落在[2^31,2^32)
		// 时ReadUInt读回为负，修复前静默clear+空循环产出"合法但空"的列表；修复后循环头改用
		// ReadUIntPositive抛ISE（校验收进buffer原语，容器decode与生成代码同款紧凑形态）。
		// 抛异常后bean整体作废，容器内容不保证保留。
		var list = new PList1<>(Integer.class);
		list.addAll(List.of(1, 2, 3));
		var bb = ByteBuffer.Wrap(new byte[]{(byte)0xF0, (byte)0x80, 0, 0, 0}); // 0x80000000，读回int为负
		assertThrows(IllegalStateException.class, () -> list.decode(bb));

		// 正常路径不变：clear后按流内容重建
		var ok = ByteBuffer.Allocate();
		ok.WriteUInt(2);
		ok.WriteInt(10);
		ok.WriteInt(20);
		list.decode(ok);
		assertTrue(ok.isEmpty());
		assertEquals(List.of(10, 20), list.getList());
	}

	@Test
	void legitimateCollectionsCanGrowBeyondInitialCapacity() {
		int size = 0x10001;
		var input = ByteBuffer.Allocate();
		input.WriteUInt(size);
		for (int i = 0; i < size; i++)
			input.WriteInt(i);
		var list = new PList1<>(Integer.class);
		list.decode(ByteBuffer.Wrap(input.Copy()));
		assertEquals(size, list.size());
		assertEquals(size - 1, list.get(size - 1));
		var set = new PSet1<>(Integer.class);
		set.decode(ByteBuffer.Wrap(input.Copy()));
		assertEquals(size, set.size());
		assertTrue(set.contains(size - 1));

		input.Reset();
		input.WriteUInt(size);
		for (int i = 0; i < size; i++) {
			input.WriteInt(i);
			input.WriteInt(i + 1);
		}
		var map = new PMap1<>(Integer.class, Integer.class);
		map.decode(input);
		assertEquals(size, map.size());
		assertEquals(size, map.get(size - 1));
	}
}
