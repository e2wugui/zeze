package Zeze.Raft;

import org.jspecify.annotations.Nullable;

import Zeze.Net.Binary;
import Zeze.Net.Protocol;
import Zeze.Net.Rpc;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/**
 * 代理协议的请求参数。
 */
public class ProxyArgument implements Serializable {
	private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

	private @Nullable String raftId;
	private Binary rpc = Binary.Empty;
	private @Nullable Rpc<?, ?> rpcProtocol;
	private int encodedRpcSize;

	public ProxyArgument() {
	}

	public ProxyArgument(String raftId, Binary rpc) {
		this.raftId = raftId;
		this.rpc = rpc;
	}

	public ProxyArgument(String raftId, Rpc<?, ?> rr) {
		//noinspection ConstantValue
		if (rr == null)
			throw new IllegalArgumentException();
		this.raftId = raftId;
		this.rpcProtocol = rr;
	}

	/** 发送完成后释放待编码 RPC 引用，避免 ProxyRequest 驻留 rpcContexts 期间钉住业务对象树。 */
	public void clearDirectRpc() {
		rpcProtocol = null;
	}

	public @Nullable String getRaftName() {
		return raftId;
	}

	/**
	 * 返回编码后的内层 RPC 字节。直写模式在未物化且尚未发送前会惰性编码并缓存；
	 * 若发送完成已调用 {@link #clearDirectRpc()}，本方法返回 {@link Binary#Empty}。
	 */
	public Binary getRpcBinary() {
		if (rpc.size() == 0 && rpcProtocol != null) {
			var bb = rpcProtocol instanceof RaftRpc<?, ?> raftRpc ? raftRpc.encodeRequest() : rpcProtocol.encode();
			rpc = new Binary(bb);
			encodedRpcSize = rpc.size();
			rpcProtocol = null;
		}
		return rpc;
	}

	private int estimatedRpcSize() {
		int binSize = rpc.size();
		if (binSize != 0)
			return binSize;
		if (rpcProtocol instanceof RaftRpc<?, ?> raftRpc)
			return raftRpc.requestPreAllocSize();
		if (rpcProtocol != null)
			return ByteBuffer.clampPreAllocSize(Protocol.HEADER_SIZE + (long)rpcProtocol.preAllocSize());
		return 0;
	}

	@Override
	public int preAllocSize() {
		return _PRE_ALLOC_SIZE_.get(estimatedRpcSize());
	}

	@Override
	public void preAllocSize(int size) {
		int actualRpcSize = rpc.size() != 0 ? rpc.size() : encodedRpcSize;
		_PRE_ALLOC_SIZE_.record(size, actualRpcSize);
	}

	@Override
	public void encode(ByteBuffer bb) {
		if (rpc.size() != 0 || rpcProtocol == null) {
			bb.WriteString(raftId);
			bb.WriteBinary(rpc);
		} else {
			int startSaveSize = bb.size();
			bb.WriteString(raftId);
			encodedRpcSize = 0;
			int est = estimatedRpcSize();
			long save = bb.BeginWriteWithSize(est);
			try {
				if (rpcProtocol instanceof RaftRpc<?, ?> raftRpc)
					raftRpc.encodeRequestWithHead(bb);
				else
					rpcProtocol.encodeWithHead(bb);
				encodedRpcSize = bb.EndWriteWithSize(save);
			} catch (Throwable t) {
				if (bb.TryCancelWriteWithSize(save) && startSaveSize >= 0 && startSaveSize <= bb.size())
					bb.WriteIndex = bb.ReadIndex + startSaveSize;
				throw t;
			}
		}
	}

	@Override
	public void decode(IByteBuffer bb) {
		raftId = bb.ReadString();
		rpc = bb.ReadBinary();
		rpcProtocol = null;
		encodedRpcSize = 0;
	}
}
