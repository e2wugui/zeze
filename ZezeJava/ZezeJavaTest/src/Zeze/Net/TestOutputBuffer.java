package Zeze.Net;
import harness.Fast;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.GatheringByteChannel;
import Zeze.Net.ByteBufferAllocator;
import Zeze.Net.OutputBuffer;
import Zeze.Util.IdentityHashSet;
import org.junit.jupiter.api.Assertions;

/**
 * 100%覆盖测试OutputBuffer,随机暴力黑盒测试验证
 */
@Fast
public class TestOutputBuffer {
	static class Alloc implements ByteBufferAllocator {
		final IdentityHashSet<ByteBuffer> allocSet = new IdentityHashSet<>();
		final int cap;
		int allocCount;

		Alloc(int cap) {
			Assertions.assertTrue(cap > 0);
			this.cap = cap;
		}

		public int getInUseCount() {
			return allocSet.size();
		}

		@Override
		public ByteBuffer alloc() {
			var bb = ByteBuffer.allocate(cap);
			Assertions.assertNotNull(bb);
			allocSet.add(bb);
			allocCount++;
			return bb;
		}

		@Override
		public void free(ByteBuffer bb) {
			Assertions.assertNotNull(bb);
			Assertions.assertTrue(allocSet.remove(bb));
		}
	}

	static class Channel implements GatheringByteChannel {
		final Zeze.Serialize.ByteBuffer sink = Zeze.Serialize.ByteBuffer.Allocate();
		int remaining;

		public int getRemaining() {
			return remaining;
		}

		public void setRemaining(int remaining) {
			this.remaining = remaining;
		}

		public Zeze.Serialize.ByteBuffer getSink() {
			return sink;
		}

		@Override
		public long write(ByteBuffer[] srcs, int offset, int length) throws IOException {
			int left = remaining;
			sink.EnsureWrite(left);
			for (int i = 0; i < length && left > 0; i++) {
				var bb = srcs[offset + i];
				int n = bb.remaining();
				bb.get(sink.Bytes, sink.WriteIndex, Math.min(left, n));
				n -= bb.remaining();
				sink.WriteIndex += n;
				left -= n;
			}
			int n = remaining - left;
			remaining = left;
			return n;
		}

		@Override
		public long write(ByteBuffer[] srcs) throws IOException {
			return write(srcs, 0, srcs.length);
		}

		@Override
		public int write(ByteBuffer src) throws IOException {
			int n = src.remaining();
			sink.EnsureWrite(remaining);
			src.get(sink.Bytes, sink.WriteIndex, Math.min(remaining, n));
			n -= src.remaining();
			sink.WriteIndex += n;
			remaining -= n;
			return n;
		}

		@Override
		public boolean isOpen() {
			return true;
		}

		@Override
		public void close() {
		}
	}

	@Test
	public void failedGrowthKeepsThePreviousTailAndCountsOnlyWrittenBytes() throws IOException {
		var allocator = new Alloc(2) {
			@Override
			public ByteBuffer alloc() {
				if (allocCount == 1)
					throw new IllegalStateException("allocation failed");
				return super.alloc();
			}
		};
		try (var buffer = new OutputBuffer(allocator)) {
			buffer.put((byte)1);
			assertThrows(IllegalStateException.class, () -> buffer.put(new byte[]{2, 3, 4}));
			assertEquals(2, buffer.size());
			assertEquals(1, buffer.getBufferCount());
			assertThrows(IllegalStateException.class, () -> buffer.put((byte)5));
			assertEquals(2, buffer.size());
			var channel = new Channel();
			channel.setRemaining(2);
			assertEquals(2, buffer.writeTo(channel));
			assertArrayEquals(new byte[]{1, 2}, channel.getSink().Copy());
		}
		assertEquals(0, allocator.getInUseCount());
	}

	@Test
	public void test() throws IOException {
		long seed = Long.getLong("zeze.test.outputBuffer.seed", 0x5eedL);
		System.out.println(getClass().getSimpleName() + ": seed = " + seed);
		var r = new java.util.Random(seed);
		for (int cap = 1; cap <= 4; cap++) {
			var a = new Alloc(cap);
			var ob = new OutputBuffer(a);
			var bb = Zeze.Serialize.ByteBuffer.Allocate();

			var c = new Channel();
			// 每种分配器容量 25 万次随机操作（4 种共 100 万），对结尾的记账/内容断言足够
			for (int i = 0; i < 250_000; i++) {
				switch (r.nextInt(4)) {
				case 0:
					var b = (byte)r.nextInt();
					if (r.nextBoolean())
						ob.put(b);
					else
						ob.update(b);
					bb.WriteByte(b);
					break;
				case 1:
					var bs = new byte[r.nextInt(16)];
					r.nextBytes(bs);
					if (r.nextBoolean())
						ob.put(bs);
					else
						ob.update(bs);
					bb.Append(bs);
					break;
				case 2:
					c.setRemaining(r.nextInt(16));
					//noinspection StatementWithEmptyBody
					while (ob.writeTo(c) > 0 && c.getRemaining() > 0)
						;
					break;
				case 3:
					var n = ob.getBufferCount();
					if (ob.size() > 0)
						assertTrue(n > 0, "cap=" + cap + " step=" + i + " seed=" + seed);
					else
						assertEquals(0, n, "cap=" + cap + " step=" + i + " seed=" + seed);
					break;
				}
			}
			if (ob.size() > 0) {
				c.setRemaining(ob.size());
				//noinspection StatementWithEmptyBody
				while (ob.writeTo(c) > 0 && c.getRemaining() > 0)
					;
			}

			Assertions.assertEquals(0, a.getInUseCount());
			Assertions.assertEquals(0, ob.size());
			Assertions.assertEquals(0, ob.getBufferCount());
			Assertions.assertEquals(bb.size(), c.getSink().size());
			Assertions.assertEquals(bb, c.getSink(), "cap=" + cap + " seed=" + seed);

			ob.put(new byte[20]);
			c.setRemaining(7);
			//noinspection StatementWithEmptyBody
			while (ob.writeTo(c) > 0 && c.getRemaining() > 0)
				;
			Assertions.assertEquals(13, ob.size());
			ob.close();
			Assertions.assertEquals(0, ob.size());
			Assertions.assertEquals(0, ob.getBufferCount());
		}
	}
}
