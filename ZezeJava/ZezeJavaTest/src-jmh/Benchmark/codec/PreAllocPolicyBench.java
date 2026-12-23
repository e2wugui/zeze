package Benchmark.codec;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.Encodable;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/**
 * 普通 Bean（不含 O(1) 已知 Binary 载荷）的历史预分配策略对比基准。
 * 对比 A（旧历史最大值上限 64KB）、C（单 int 轻量 Infinispan 风格）、F（固定 64B / 256B 无状态）。
 * 可用 -t 1 和 -t 4 分别评估单线程与多线程共享静态字段写竞争。
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class PreAllocPolicyBench {
	@Param({
			"STABLE_SMALL_32B",
			"OCCASIONAL_64KB_1_IN_1000",
			"ALTERNATING_32B_64KB",
			"STABLE_LARGE_128KB"
	})
	public String distribution;

	private byte[][] payloads;
	private static int stateA = 16;
	private static int stateC = 16;

	@State(Scope.Thread)
	public static class ThreadCursor {
		int cursor;

		int next(int len) {
			int i = cursor;
			cursor = (i + 1 == len) ? 0 : i + 1;
			return i;
		}
	}

	@Setup(Level.Trial)
	public void setup() {
		int[] sizes = switch (distribution) {
			case "STABLE_SMALL_32B" -> new int[]{32};
			case "OCCASIONAL_64KB_1_IN_1000" -> {
				int[] a = new int[1000];
				Arrays.fill(a, 32);
				a[999] = 65536;
				yield a;
			}
			case "ALTERNATING_32B_64KB" -> new int[]{32, 65536};
			case "STABLE_LARGE_128KB" -> new int[]{131072};
			default -> throw new IllegalArgumentException("Unknown distribution: " + distribution);
		};
		payloads = new byte[sizes.length][];
		for (int i = 0; i < sizes.length; i++) {
			byte[] b = new byte[sizes[i]];
			Arrays.fill(b, (byte)(i + 1));
			payloads[i] = b;
		}
		stateA = 16;
		stateC = 16;
	}

	private static void writeBody(ByteBuffer bb, byte[] body) {
		bb.Append(body, 0, body.length);
	}

	@Benchmark
	public ByteBuffer policyA_Max64K(ThreadCursor tc) {
		byte[] body = payloads[tc.next(payloads.length)];
		int pre = stateA;
		var bb = ByteBuffer.Allocate(Math.min(pre, 65536));
		writeBody(bb, body);
		if (pre < bb.WriteIndex)
			stateA = bb.WriteIndex;
		return bb;
	}

	@Benchmark
	public ByteBuffer policyC_Adaptive(ThreadCursor tc) {
		byte[] body = payloads[tc.next(payloads.length)];
		int pre = stateC & ByteBuffer.PRE_ALLOC_SIZE_MASK;
		var bb = ByteBuffer.Allocate(pre);
		writeBody(bb, body);
		int size = bb.WriteIndex;
		if (ByteBuffer.shouldUpdatePreAllocSize(pre, size))
			stateC = ByteBuffer.updatePreAllocSize(stateC, size);
		return bb;
	}

	@Benchmark
	public ByteBuffer policyF_Fixed64(ThreadCursor tc) {
		byte[] body = payloads[tc.next(payloads.length)];
		var bb = ByteBuffer.Allocate(64);
		writeBody(bb, body);
		return bb;
	}

	@Benchmark
	public ByteBuffer policyF_Fixed256(ThreadCursor tc) {
		byte[] body = payloads[tc.next(payloads.length)];
		var bb = ByteBuffer.Allocate(256);
		writeBody(bb, body);
		return bb;
	}

	@SuppressWarnings("unused")
	private static final Encodable DUMMY = bb -> {
	};
}
