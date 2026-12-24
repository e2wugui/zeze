package Zeze.Arch.Beans;

import Zeze.Net.Binary;
import Zeze.Net.Protocol;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Util.LongList;
import Zeze.Util.Str;
import org.jspecify.annotations.Nullable;

/**
 * linkd 发送协议的参数 bean：目标 linkSids、协议类型与完整打包数据。
 */
public class BSend implements Serializable {
	private final LongList _linkSids = new LongList();
	private long _protocolType;
	private Binary _protocolWholeData; // 完整的协议打包，包括了 type, size
	private @Nullable Protocol<?> _protocol; // 单次嵌套编码时持有待编码协议，免去临时缓冲与整包拷贝
	private int _encodedProtocolSize; // 最近一次嵌套编码写出的内层完整协议字节数

	public LongList getLinkSids() {
		return _linkSids;
	}

	public long getProtocolType() {
		return _protocolType;
	}

	public void setProtocolType(long value) {
		_protocolType = value;
	}

	/**
	 * 返回内层完整协议字节。直写模式在未物化且尚未发送前会惰性编码并缓存；
	 * 若发送完成已调用 {@link #clearDirectProtocol()}，本方法返回 {@link Binary#Empty}（实测长度仍可通过 {@link #getEncodedProtocolSize()} 获取）。
	 */
	public Binary getProtocolWholeData() {
		if (_protocolWholeData.size() == 0 && _protocol != null) {
			_protocolWholeData = new Binary(_protocol.encode());
			_encodedProtocolSize = _protocolWholeData.size();
			_protocol = null;
		}
		return _protocolWholeData;
	}

	public void setProtocolWholeData(Binary value) {
		//noinspection ConstantValue
		if (value == null)
			throw new IllegalArgumentException();
		_protocolWholeData = value;
		_protocol = null;
		_encodedProtocolSize = 0;
	}

	/** 发送完成后释放待编码协议引用（保留实测长度），避免 Send 驻留 rpcContexts 期间钉住业务对象树。 */
	public void clearDirectProtocol() {
		_protocol = null;
	}

	/** 返回已编码内层协议的完整字节数（预编码模式为 Binary 长度，嵌套编码模式在 encode 完成后更新）。 */
	public int getEncodedProtocolSize() {
		int wholeSize = _protocolWholeData.size();
		return wholeSize != 0 ? wholeSize : _encodedProtocolSize;
	}

	public BSend() {
		_protocolWholeData = Binary.Empty;
	}

	public BSend(long _protocolType_, Binary _protocolWholeData_) {
		_protocolType = _protocolType_;
		//noinspection ConstantValue
		if (_protocolWholeData_ == null)
			throw new IllegalArgumentException();
		_protocolWholeData = _protocolWholeData_;
	}

	/** 构造单次嵌套编码的发送参数：编码外层 Send 时直接原地写入内层完整协议，不分配临时 Binary。 */
	public BSend(Protocol<?> protocol) {
		//noinspection ConstantValue
		if (protocol == null)
			throw new IllegalArgumentException();
		_protocolType = protocol.getTypeId();
		_protocolWholeData = Binary.Empty;
		_protocol = protocol;
	}

	/** 绑定单次嵌套编码协议（供 Online 在按 Link 分组后，对单活跃 Link 原地直写使用）。 */
	public void setDirectProtocol(Protocol<?> protocol) {
		//noinspection ConstantValue
		if (protocol == null)
			throw new IllegalArgumentException();
		_protocolType = protocol.getTypeId();
		_protocolWholeData = Binary.Empty;
		_protocol = protocol;
		_encodedProtocolSize = 0;
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		buildString(sb, 0);
		return sb.toString();
	}

	public void buildString(StringBuilder sb, int level) {
		var i1 = Str.indent(level + 4);
		var i2 = Str.indent(level + 8);
		sb.append("Zeze.Arch.Beans.BSend: {\n");
		sb.append(i1).append("linkSids=[");
		if (!_linkSids.isEmpty()) {
			sb.append('\n');
			for (int i = 0, n = _linkSids.size(); i < n; i++)
				sb.append(i2).append("Item=").append(_linkSids.get(i)).append(",\n");
			sb.append(i1);
		}
		sb.append("],\n");
		sb.append(i1).append("protocolType=").append(getProtocolType()).append(",\n");
		if (_protocolWholeData.size() == 0 && _protocol != null)
			sb.append(i1).append("protocolWholeData=<direct:").append(_protocol.getClass().getSimpleName()).append(">\n");
		else if (_protocolWholeData.size() == 0 && _encodedProtocolSize > 0)
			sb.append(i1).append("protocolWholeData=<sent:").append(_encodedProtocolSize).append("B>\n");
		else
			sb.append(i1).append("protocolWholeData=").append(_protocolWholeData).append('\n');
		sb.append(Str.indent(level)).append('}');
	}

	private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

	private int estimatedProtocolSize() {
		int wholeSize = _protocolWholeData.size();
		if (wholeSize != 0)
			return wholeSize;
		if (_protocol != null)
			return ByteBuffer.clampPreAllocSize(Protocol.HEADER_SIZE + (long)_protocol.preAllocSize());
		return 0;
	}

	@Override
	public int preAllocSize() {
		return _PRE_ALLOC_SIZE_.get(estimatedProtocolSize());
	}

	@Override
	public void preAllocSize(int size) {
		_PRE_ALLOC_SIZE_.record(size, getEncodedProtocolSize());
	}

	@SuppressWarnings("UnusedAssignment")
	@Override
	public void encode(ByteBuffer _o_) {
		int _i_ = 0;
		{
			var _x_ = _linkSids;
			int _n_ = _x_.size();
			if (_n_ != 0) {
				_i_ = _o_.WriteTag(_i_, 1, ByteBuffer.LIST);
				_o_.WriteListType(_n_, ByteBuffer.INTEGER);
				for (int _j_ = 0; _j_ < _n_; _j_++)
					_o_.WriteLong(_x_.get(_j_));
			}
		}
		{
			long _x_ = _protocolType;
			if (_x_ != 0) {
				_i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
				_o_.WriteLong(_x_);
			}
		}
		{
			var _x_ = _protocolWholeData;
			if (_x_.size() != 0) {
				_i_ = _o_.WriteTag(_i_, 3, ByteBuffer.BYTES);
				_o_.WriteBinary(_x_);
			} else if (_protocol != null) {
				_encodedProtocolSize = 0;
				int tagSaveSize = _o_.size();
				_i_ = _o_.WriteTag(_i_, 3, ByteBuffer.BYTES);
				int est = ByteBuffer.clampPreAllocSize(Protocol.HEADER_SIZE + (long)_protocol.preAllocSize());
				long save = _o_.BeginWriteWithSize(est);
				try {
					_protocol.encodeWithHead(_o_);
					_encodedProtocolSize = _o_.EndWriteWithSize(save);
				} catch (Throwable t) {
					if (_o_.TryCancelWriteWithSize(save) && tagSaveSize >= 0 && tagSaveSize <= _o_.size())
						_o_.WriteIndex = _o_.ReadIndex + tagSaveSize;
					throw t;
				}
			}
		}
		_o_.WriteByte(0);
	}

	@SuppressWarnings("UnusedAssignment")
	@Override
	public void decode(IByteBuffer _o_) {
		_protocol = null;
		_encodedProtocolSize = 0;
		int _t_ = _o_.ReadByte();
		int _i_ = _o_.ReadTagSize(_t_);
		if (_i_ == 1) {
			var _x_ = _linkSids;
			_x_.clear();
			if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
				int n = _o_.ReadTagSize(_t_ = _o_.ReadByte());
				if (_x_.capacity() < n) {
					_x_.wraps(new long[Math.min(n, 0x10000)]);
					_x_.clear();
				}
				for (; n > 0; n--)
					_x_.add(_o_.ReadLong(_t_));
			} else
				_o_.SkipUnknownFieldOrThrow(_t_, "Collection");
			_i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
		}
		if (_i_ == 2) {
			_protocolType = _o_.ReadLong(_t_);
			_i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
		}
		if (_i_ == 3) {
			_protocolWholeData = _o_.ReadBinary(_t_);
			_i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
		}
		while (_t_ != 0) {
			_o_.SkipUnknownField(_t_);
			_o_.ReadTagSize(_t_ = _o_.ReadByte());
		}
	}
}
