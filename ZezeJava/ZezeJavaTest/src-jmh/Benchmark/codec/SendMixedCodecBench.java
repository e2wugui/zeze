package Benchmark.codec;

import Zeze.Arch.Beans.BSend;
import Zeze.Serialize.ByteBuffer;
import com.google.flatbuffers.FlatBufferBuilder;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

import java.util.concurrent.TimeUnit;

/** 场景二（扩展）：BSend 大小包混合与突发后恢复分布，专门暴露静态 _PRE_ALLOC_SIZE_ 水位污染。 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class SendMixedCodecBench {
	@Param({
			"FIXED_100B",
			"FIXED_128KB",
			"OCCASIONAL_64KB_1_IN_1000",
			"PERIODIC_64KB_1_IN_10",
			"ALTERNATING_100B_64KB",
			"BURST_THEN_100B"
	})
	public String distribution;

	private CodecFixtures.RawSend[] rawRing;
	private BSend[] zezeRing;
	private int[] zezeExactSizes;
	private codecbench.proto.Send[] protoRing;
	private ByteBuffer reusableZezeBuf;
	private FlatBufferBuilder reusableFbBuilder;
	private int cursor;

	@Setup(Level.Trial)
	public void setup() {
		int[] sizes = buildSizes(distribution);
		int n = sizes.length;
		rawRing = new CodecFixtures.RawSend[n];
		zezeRing = new BSend[n];
		zezeExactSizes = new int[n];
		protoRing = new codecbench.proto.Send[n];

		int maxExact = 0;
		int maxPayload = 0;
		for (int i = 0; i < n; i++) {
			var r = CodecFixtures.createSend(sizes[i], i);
			var z = CodecFixtures.buildZezeSend(r);
			int exact = ZezeExactSize.exactSize(z);
			rawRing[i] = r;
			zezeRing[i] = z;
			zezeExactSizes[i] = exact;
			protoRing[i] = CodecFixtures.buildProtoSend(r);
			if (exact > maxExact)
				maxExact = exact;
			if (sizes[i] > maxPayload)
				maxPayload = sizes[i];
		}

		// 重置 BSend 静态水位
		zezeRing[0].preAllocSize(16);
		if ("BURST_THEN_100B".equals(distribution)) {
			// 模拟突发一个 64KB 大包污染静态 _PRE_ALLOC_SIZE_，随后流量全部恢复为 100B 小包
			var burst = CodecFixtures.buildZezeSend(CodecFixtures.createSend(65536, 999));
			ByteBuffer.encode(burst);
			maxPayload = Math.max(maxPayload, 65536);
		}

		reusableZezeBuf = ByteBuffer.Allocate(maxExact + 64);
		reusableFbBuilder = new FlatBufferBuilder(maxPayload + 64);
		cursor = 0;
	}

	private static int[] buildSizes(String dist) {
		return switch (dist) {
			case "FIXED_100B", "BURST_THEN_100B" -> new int[]{100};
			case "FIXED_128KB" -> new int[]{131072};
			case "OCCASIONAL_64KB_1_IN_1000" -> {
				int[] a = new int[1000];
				java.util.Arrays.fill(a, 100);
				a[999] = 65536;
				yield a;
			}
			case "PERIODIC_64KB_1_IN_10" -> {
				int[] a = new int[10];
				java.util.Arrays.fill(a, 100);
				a[9] = 65536;
				yield a;
			}
			case "ALTERNATING_100B_64KB" -> new int[]{100, 65536};
			default -> throw new IllegalArgumentException("Unknown distribution: " + dist);
		};
	}

	private int nextIndex() {
		int i = cursor;
		cursor = (i + 1 == rawRing.length) ? 0 : i + 1;
		return i;
	}

	@Benchmark
	public ByteBuffer encodeZezeDefault() {
		return ByteBuffer.encode(zezeRing[nextIndex()]);
	}

	@Benchmark
	public ByteBuffer encodeZezeKnownSize() {
		int i = nextIndex();
		var bb = ByteBuffer.Allocate(zezeExactSizes[i]);
		zezeRing[i].encode(bb);
		return bb;
	}

	@Benchmark
	public ByteBuffer encodeZezeExactCalc() {
		var z = zezeRing[nextIndex()];
		return ZezeExactSize.encodeExact(z, ZezeExactSize.exactSize(z));
	}

	@Benchmark
	public byte[] encodeZezeExactArray() {
		return ByteBuffer.encode(zezeRing[nextIndex()]).CopyIf();
	}

	@Benchmark
	public int encodeZezeReused() {
		reusableZezeBuf.Reset();
		zezeRing[nextIndex()].encode(reusableZezeBuf);
		return reusableZezeBuf.WriteIndex;
	}

	@Benchmark
	public byte[] encodeProtobufCached() {
		return protoRing[nextIndex()].toByteArray();
	}

	@Benchmark
	public byte[] buildEncodeProtobuf() {
		return CodecFixtures.buildProtoSend(rawRing[nextIndex()]).toByteArray();
	}

	@Benchmark
	public java.nio.ByteBuffer buildEncodeFlatBuffersOwned() {
		var r = rawRing[nextIndex()];
		var fb = new FlatBufferBuilder(r.payload.length + 64);
		CodecFixtures.encodeFlatBuffersSend(fb, r);
		return fb.dataBuffer();
	}

	@Benchmark
	public byte[] buildEncodeFlatBuffersExactArray() {
		var r = rawRing[nextIndex()];
		var fb = new FlatBufferBuilder(r.payload.length + 64);
		CodecFixtures.encodeFlatBuffersSend(fb, r);
		return fb.sizedByteArray();
	}

	@Benchmark
	public java.nio.ByteBuffer buildEncodeFlatBuffersReused() {
		reusableFbBuilder.clear();
		CodecFixtures.encodeFlatBuffersSend(reusableFbBuilder, rawRing[nextIndex()]);
		return reusableFbBuilder.dataBuffer();
	}
}
