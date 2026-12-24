package Benchmark.codec;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import Zeze.Arch.Beans.BSend;
import Zeze.Builtin.Online.SReliableNotify;
import Zeze.Builtin.Provider.Send;
import Zeze.Builtin.ServiceManagerWithRaft.Login;
import Zeze.Net.Binary;
import Zeze.Raft.ProxyArgument;
import Zeze.Raft.ProxyRequest;
import Zeze.Serialize.ByteBuffer;
import Zeze.Services.GlobalCacheManagerConst;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/**
 * 嵌套协议原地编码微基准：对照旧的“内层先编码成临时 ByteBuffer/Binary 再拷入外层”与新的“原地嵌套直写”。
 * 覆盖三组场景：
 * 1) SteadyBSendState：固定载荷（64/512/16384/65536），跨 1B/2B/3B 变长长度前缀；
 * 2) JitterBSendState：小/大包严格交替（64↔512、64↔16384），暴露变长前缀宽度猜偏与载荷平移代价；
 * 3) SteadyProxyState：真实 RaftRpc 经 ProxyRequest/ProxyArgument 嵌套编码（256/4096）。
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class NestedProtocolEncodeBench {

	private static SReliableNotify buildNotify(int payloadSize, int seed) {
		var notify = new SReliableNotify();
		notify.Argument.setReliableNotifyIndex(42);
		var data = new byte[payloadSize];
		for (int i = 0; i < payloadSize; i++)
			data[i] = (byte)(i * 31 + seed);
		notify.Argument.getNotifies().add(new Binary(data));
		return notify;
	}

	private static ByteBuffer encodeBSendPreEncoded(SReliableNotify notify) {
		var bin = new Binary(notify.encode());
		var send = new Send(new BSend(notify.getTypeId(), bin));
		send.Argument.getLinkSids().add(1001L);
		send.setSessionId(77L);
		return send.encode();
	}

	private static ByteBuffer encodeBSendNestedDirect(SReliableNotify notify) {
		var send = new Send(new BSend(notify));
		send.Argument.getLinkSids().add(1001L);
		send.setSessionId(77L);
		return send.encode();
	}

	private static void verifyBSendParity(SReliableNotify notify, String label) {
		var expected = encodeBSendPreEncoded(notify).Copy();
		var actual = encodeBSendNestedDirect(notify).Copy();
		if (!Arrays.equals(expected, actual))
			throw new IllegalStateException("BSend parity mismatch for " + label);
	}

	private static ByteBuffer encodeProxyPreEncoded(Login raftRpc) {
		var req = new ProxyRequest(new ProxyArgument("raft-node-1", new Binary(raftRpc.encodeRequest())));
		req.setSessionId(55L);
		return req.encode();
	}

	private static ByteBuffer encodeProxyNestedDirect(Login raftRpc) {
		var req = new ProxyRequest(new ProxyArgument("raft-node-1", raftRpc));
		req.setSessionId(55L);
		return req.encode();
	}

	@State(Scope.Thread)
	public static class SteadyBSendState {
		@Param({"64", "512", "16384", "65536"})
		public int size;

		SReliableNotify notify;

		@Setup(Level.Trial)
		public void setup() {
			notify = buildNotify(size, 7);
			verifyBSendParity(notify, "steady-" + size);
		}
	}

	@State(Scope.Thread)
	public static class JitterBSendState {
		@Param({"64_512", "64_16384"})
		public String pair;

		SReliableNotify[] notifies;
		int cursor;

		@Setup(Level.Trial)
		public void setup() {
			var parts = pair.split("_");
			int s0 = Integer.parseInt(parts[0]);
			int s1 = Integer.parseInt(parts[1]);
			notifies = new SReliableNotify[]{buildNotify(s0, 11), buildNotify(s1, 29)};
			verifyBSendParity(notifies[0], "jitter-" + pair + "-a");
			verifyBSendParity(notifies[1], "jitter-" + pair + "-b");
			cursor = 0;
		}

		SReliableNotify next() {
			var n = notifies[cursor];
			cursor ^= 1;
			return n;
		}
	}

	@State(Scope.Thread)
	public static class SteadyProxyState {
		@Param({"256", "4096"})
		public int size;

		Login raftRpc;

		@Setup(Level.Trial)
		public void setup() {
			raftRpc = new Login();
			raftRpc.Argument.setSessionName("s".repeat(size));
			raftRpc.getUnique().setClientId("client-raft");
			raftRpc.getUnique().setRequestId(88);
			raftRpc.setCreateTime(987654L);
			raftRpc.setResultCode(GlobalCacheManagerConst.AcquireFreshSource);

			var expected = encodeProxyPreEncoded(raftRpc).Copy();
			var actual = encodeProxyNestedDirect(raftRpc).Copy();
			if (!Arrays.equals(expected, actual))
				throw new IllegalStateException("ProxyRequest parity mismatch for size=" + size);
		}
	}

	@Benchmark
	public ByteBuffer bsendPreEncoded(SteadyBSendState s) {
		return encodeBSendPreEncoded(s.notify);
	}

	@Benchmark
	public ByteBuffer bsendNestedDirect(SteadyBSendState s) {
		return encodeBSendNestedDirect(s.notify);
	}

	@Benchmark
	public ByteBuffer bsendJitterPreEncoded(JitterBSendState s) {
		return encodeBSendPreEncoded(s.next());
	}

	@Benchmark
	public ByteBuffer bsendJitterNestedDirect(JitterBSendState s) {
		return encodeBSendNestedDirect(s.next());
	}

	@Benchmark
	public ByteBuffer proxyPreEncoded(SteadyProxyState s) {
		return encodeProxyPreEncoded(s.raftRpc);
	}

	@Benchmark
	public ByteBuffer proxyNestedDirect(SteadyProxyState s) {
		return encodeProxyNestedDirect(s.raftRpc);
	}
}
