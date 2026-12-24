package Zeze.Net;

import java.io.IOException;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Transaction.Procedure;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.OutObject;
import Zeze.Util.ProtocolFactoryFinder;
import Zeze.Util.ZezeCounter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 协议基类：帧编解码（moduleId+protocolId+size 头）、类型注册与派发。
 */
public abstract class Protocol<TArgument extends Serializable> implements Serializable {
	public static final int HEADER_SIZE = 12; // moduleId[4] + protocolId[4] + size[4]
	private static final Logger logger = LogManager.getLogger(Protocol.class);
	private static final LongConcurrentHashMap<Class<? extends Protocol<?>>> protocolClasses = new LongConcurrentHashMap<>();
	protected static final IOException noHandlerException = new IOException("noHandler");

	public static final int eCriticalPlus = 0;
	public static final int eCritical = 1;
	public static final int eNormal = 2;
	public static final int eSheddable = 3;

	private transient @Nullable AsyncSocket sender; // AsyncSocket
	private transient volatile @Nullable Object userState;
	@SuppressWarnings("NotNullFieldNotInitialized") // 由具体协议子类构造器初始化
	public TArgument Argument;
	protected long resultCode;

	public int getCriticalLevel() {
		return eCriticalPlus;
	}

	public int getFamilyClass() {
		return FamilyClass.Protocol;
	}

	public @Nullable AsyncSocket getSender() {
		return sender;
	}

	public AsyncSocket requireSender() {
		var s = sender;
		if (s == null)
			throw new IllegalStateException("protocol sender is not set");
		return s;
	}

	public void setSender(@Nullable AsyncSocket sender) {
		this.sender = sender;
	}

	public @Nullable Service getService() {
		var sender = this.sender;
		return sender != null ? sender.getService() : null;
	}

	public @Nullable Object getUserState() {
		return userState;
	}

	public void setUserState(@Nullable Object userState) {
		this.userState = userState;
	}

	public final long getResultCode() {
		return resultCode;
	}

	public final void setResultCode(long value) {
		resultCode = value;
	}

	public boolean isRequest() {
		return true;
	}

	public void setRequest(boolean request) {
	}

	public TArgument getArgumentBean() {
		return Argument;
	}

	public @Nullable Serializable getResultBean() {
		return null;
	}

	public abstract int getModuleId();

	public abstract int getProtocolId();

	public long getTypeId() {
		return makeTypeId(getModuleId(), getProtocolId());
	}

	public static long makeTypeId(int moduleId, int protocolId) {
		return (long)moduleId << 32 | (protocolId & 0xffff_ffffL);
	}

	public static int getModuleId(long typeId) {
		return (int)(typeId >> 32);
	}

	public static int getProtocolId(long typeId) {
		return (int)typeId;
	}

	protected static void register(long typeId, Class<? extends Protocol<?>> cls) {
		var oldClass = protocolClasses.put(typeId, cls);
		if (oldClass != null && oldClass != cls && !oldClass.getName().equals(cls.getName()))
			logger.warn("register duplicate typeId={}: {} and {}", typeId, oldClass.getName(), cls.getName());
	}

	public static @Nullable Class<? extends Protocol<?>> getClassByTypeId(long typeId) {
		return protocolClasses.get(typeId);
	}

	@Override
	public void encode(ByteBuffer bb) {
		if (resultCode == 0)
			bb.WriteUInt(FamilyClass.Protocol);
		else {
			bb.WriteUInt(FamilyClass.Protocol | FamilyClass.BitResultCode);
			bb.WriteLong(resultCode);
		}
		Argument.encode(bb);
	}

	@Override
	public void decode(IByteBuffer bb) {
		var header = bb.ReadUInt();
		if ((header & FamilyClass.FamilyClassMask) != FamilyClass.Protocol) {
			throw new IllegalStateException("invalid header(" + header + ") for decoding protocol: "
				+ getClass().getName());
		}
		resultCode = (header & FamilyClass.BitResultCode) != 0 ? bb.ReadLong() : 0;
		Argument.decode(bb);
	}

	private int protocolHeaderSize() {
		return resultCode == 0 ? 1 : 1 + ByteBuffer.WriteLongSize(resultCode);
	}

	@Override
	public int preAllocSize() {
		return ByteBuffer.clampPreAllocSize((long)protocolHeaderSize() + Argument.preAllocSize());
	}

	@Override
	public void preAllocSize(int size) {
		Argument.preAllocSize(size - protocolHeaderSize());
	}

	public final ByteBuffer encode() {
		var bb = ByteBuffer.Allocate(ByteBuffer.clampPreAllocSize(HEADER_SIZE + (long)preAllocSize()));
		encodeWithHead(bb);
		return bb;
	}

	public final void encodeWithHead(ByteBuffer bb) {
		bb.WriteInt4s(getModuleId(), getProtocolId());
		int saveSize = bb.BeginWriteWithSize4();
		encode(bb);
		bb.EndWriteWithSize4(saveSize);

		int size = bb.size() - saveSize - 4;
		preAllocSize(size);
	}

	public boolean Send(@Nullable AsyncSocket so) {
		if (so == null)
			return false;
		sender = so;
		return so.Send(this);
	}

	public boolean Send(Service service) {
		return Send(service.GetSocket());
	}

	// 用于Rpc发送结果。
	// Rpc会重载实现。
	public void SendResult(@Nullable Binary result) {
	}

	// Rpc 发送结果辅助函数。
	public final void SendResult() {
		SendResult(null);
	}

	// 用于Rpc发送结果。
	// Rpc会重载实现。
	public boolean trySendResultCode(long code) {
		return false;
	}

	public final void SendResultCode(long code) {
		SendResultCode(code, null);
	}

	public final void SendResultCode(long code, @Nullable Binary result) {
		sendResultCode(code, result);
	}

	protected boolean sendResultCode(long code, @Nullable Binary result) {
		resultCode = code;
		SendResult(result);
		return true;
	}

	public void dispatch(Service service,
						 Service.ProtocolFactoryHandle<?> factoryHandle) throws Exception {
		service.dispatchProtocol(this, factoryHandle);
	}

	public long handle(Service service,
					   Service.ProtocolFactoryHandle<?> factoryHandle) throws Exception {
		var handle = factoryHandle.Handle;
		if (handle != null) {
			//noinspection unchecked
			return ((ProtocolHandle<Protocol<?>>)handle).handle(this);
		}

		logger.warn("handle({}): Protocol Handle Not Found: {}", service.getName(), this);
		if (service.getSocketOptions().isCloseWhenMissHandle() && sender != null) {
			sender.close(noHandlerException);
			return 0;
		}

		return Procedure.NotImplement;
	}

	/**
	 * 单个协议解码。输入是一个完整的协议包，返回解出的协议。如果没有找到解码存根，返回null。
	 *
	 * @param service               服务，用来查找协议存根。
	 * @param singleEncodedProtocol 单个完整的协议包。
	 * @return decoded protocol instance. if decode fail return null.
	 */
	public static @Nullable Protocol<?> decode(ProtocolFactoryFinder service,
											   ByteBuffer singleEncodedProtocol,
											   @Nullable OutObject<Service.ProtocolFactoryHandle<?>> outFactoryHandle) {
		int moduleId = singleEncodedProtocol.ReadInt4();
		int protocolId = singleEncodedProtocol.ReadInt4();
		int size = singleEncodedProtocol.ReadInt4();
		int beginReadIndex = singleEncodedProtocol.ReadIndex;
		int endReadIndex = beginReadIndex + size;
		if (size < 0 || size > singleEncodedProtocol.WriteIndex - beginReadIndex)
			throw new IllegalStateException("protocol decode: invalid size " + size + ", buffer "
				+ (singleEncodedProtocol.WriteIndex - beginReadIndex)
				+ ", moduleId=" + moduleId + " protocolId=" + protocolId);
		int savedWriteIndex = singleEncodedProtocol.WriteIndex;
		singleEncodedProtocol.WriteIndex = endReadIndex;

		Protocol<?> p = null;
		var factoryHandle = service.find(makeTypeId(moduleId, protocolId));
		if (factoryHandle != null && factoryHandle.Factory != null) {
			p = factoryHandle.Factory.create();
			p.decode(singleEncodedProtocol);
		}
		singleEncodedProtocol.ReadIndex = endReadIndex;
		singleEncodedProtocol.WriteIndex = savedWriteIndex;
		if (outFactoryHandle != null)
			outFactoryHandle.value = factoryHandle;
		return p;
	}

	public static @Nullable Protocol<?> decode(Service service,
											   ByteBuffer singleEncodedProtocol) {
		return decode(service::findProtocolFactoryHandle, singleEncodedProtocol, null);
	}

	/**
	 * moduleId[4] + protocolId[4] + size[4] + protocol.bytes[size]
	 */
	public static void decode(Service service, AsyncSocket so, ByteBuffer bb)
		throws Exception {
		var admission = so.getDecodeAdmission(); // 本缓冲区按快照准入状态逐帧校验
		while (bb.size() >= HEADER_SIZE) {
			var bytes = bb.Bytes;
			int beginReadIndex = bb.ReadIndex;
			int moduleId = ByteBuffer.ToInt(bytes, beginReadIndex);
			int protocolId = ByteBuffer.ToInt(bytes, beginReadIndex + 4);
			int size = ByteBuffer.ToInt(bytes, beginReadIndex + 8);
			var typeId = makeTypeId(moduleId, protocolId);
			if (admission != null && !admission.test(typeId))
				throw new IllegalStateException(service.getName() + " reject protocol before admission passed: moduleId="
					+ moduleId + " protocolId=" + protocolId + " so=" + so);

			// 协议最大大小由 SocketOptions.InputBufferMaxProtocolSize 统一限制
			long longSize = size & 0xffff_ffffL;
			if (HEADER_SIZE + longSize > bb.size()) {
				// 数据不够时检查。这个检测不需要严格的。如果数据够，那就优先处理。
				int maxSize = service.getSocketOptions().getInputBufferMaxProtocolSize();
				if (longSize > maxSize) {
					var factoryHandle = service.findProtocolFactoryHandle(typeId);
					var pName = factoryHandle != null && factoryHandle.Factory != null ?
						factoryHandle.Factory.create().getClass().getName() : "?";
					throw new IllegalStateException(
						String.format("protocol '%s' in '%s' module=%d protocol=%d size=%d>%d too large!",
							pName, service.getName(), moduleId, protocolId, longSize, maxSize));
				}
				return; // 数据不足，等下次继续
			}
			bb.ReadIndex = beginReadIndex += HEADER_SIZE;
			int endReadIndex = beginReadIndex + size;
			int savedWriteIndex = bb.WriteIndex;
			bb.WriteIndex = endReadIndex;

			if (service.checkThrottle(so, moduleId, protocolId, size)
				&& !service.discard(so, moduleId, protocolId, size)) { // 默认超速是丢弃请求
				var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
				var factoryHandle = service.findProtocolFactoryHandle(typeId);
				if (factoryHandle != null && factoryHandle.Factory != null)
					service.dispatchProtocol(typeId, bb, factoryHandle, so);
				else {
					if (AsyncSocket.ENABLE_PROTOCOL_LOG && AsyncSocket.canLogProtocol(typeId))
						AsyncSocket.log("RECV", so.getSessionId(), moduleId, protocolId, bb);
					service.dispatchUnknownProtocol(so, moduleId, protocolId, bb);
				}
				if (timeBegin != 0)
					ZezeCounter.instance.addRecvSizeTime(typeId, factoryHandle != null ? factoryHandle.Class : null,
						HEADER_SIZE + size, System.nanoTime() - timeBegin);
			}
			bb.ReadIndex = endReadIndex;
			bb.WriteIndex = savedWriteIndex;
		}
	}

	@Override
	public String toString() {
		return String.format("%s ResultCode=%d\nArgument=%s", getClass().getName(), resultCode, Argument);
	}
}
