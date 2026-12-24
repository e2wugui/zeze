package Zeze.Serialize;

import java.util.Objects;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectOutputStream;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.function.Function;
import Zeze.Net.Binary;
import Zeze.Util.BitConverter;
import Zeze.Util.IdentityHashSet;
import Zeze.Util.IntHashMap;
import Zeze.Util.LongHashMap;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;

/** Zeze 堆内存字节缓冲：实现变长整数、向量、字符串等的读写协议，容量按2的幂扩容。 */
public class ByteBuffer implements IByteBuffer, Comparable<ByteBuffer> {
	public static final VarHandle intLeHandler = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
	public static final VarHandle intBeHandler = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);
	public static final VarHandle longLeHandler = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
	public static final VarHandle longBeHandler = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);
	public static final byte[] Empty = new byte[0];
	private static final byte[] EMPTY_BEAN_BODY = {0};

	public byte [] Bytes;
	public int ReadIndex;
	public int WriteIndex;

	@Override
	public int getReadIndex() {
		return ReadIndex;
	}

	@Override
	public void setReadIndex(int ri) {
		ReadIndex = ri;
	}

	@Override
	public int getWriteIndex() {
		return WriteIndex;
	}

	@Override
	public int capacity() {
		return Bytes.length;
	}

	@Override
	public int size() {
		return WriteIndex - ReadIndex;
	}

	@Override
	public boolean isEmpty() {
		return ReadIndex >= WriteIndex;
	}

	public static ByteBuffer Wrap(ByteBuffer bb) {
		return Wrap(bb.Bytes, bb.ReadIndex, bb.size());
	}

	public static ByteBuffer Wrap(byte [] bytes) {
		return new ByteBuffer(bytes, 0, bytes.length);
	}

	public static ByteBuffer Wrap(byte [] bytes, int length) {
		VerifyArrayIndex(bytes, length);
		return new ByteBuffer(bytes, 0, length);
	}

	public static ByteBuffer Wrap(byte [] bytes, int offset, int length) {
		VerifyArrayIndex(bytes, offset, length);
		return new ByteBuffer(bytes, offset, offset + length);
	}

	public static ByteBuffer Wrap(Binary binary) {
		return binary.Wrap();
	}

	public static ByteBuffer Allocate() {
		return Allocate(16);
	}

	public static ByteBuffer Allocate(int capacity) {
		// 不做池化：Bytes是公开的，可能被其他地方引用，无法确定何时回收。
		return new ByteBuffer(capacity);
	}

	protected ByteBuffer(int capacity) {
		Bytes = capacity == 0 ? Empty : new byte[capacity];
	}

	protected ByteBuffer(byte [] bytes, int readIndex, int writeIndex) {
		Bytes = bytes;
		ReadIndex = readIndex;
		WriteIndex = writeIndex;
	}

	@Override
	public void FreeInternalBuffer() {
		Bytes = Empty;
		Reset();
	}

	public void wraps(byte [] bytes) {
		Bytes = bytes;
		ReadIndex = 0;
		WriteIndex = bytes.length;
	}

	public void wraps(byte [] bytes, int length) {
		VerifyArrayIndex(bytes, length);
		Bytes = bytes;
		ReadIndex = 0;
		WriteIndex = length;
	}

	public void wraps(byte [] bytes, int offset, int length) {
		VerifyArrayIndex(bytes, offset, length);
		Bytes = bytes;
		ReadIndex = offset;
		WriteIndex = offset + length;
	}

	public void Append(byte [] bs) {
		Append(bs, 0, bs.length);
	}

	public void Append(byte [] bs, int offset, int len) {
		EnsureWrite(len);
		System.arraycopy(bs, offset, Bytes, WriteIndex, len);
		WriteIndex += len;
	}

	public void Replace(int writeIndex, byte [] src) {
		Replace(writeIndex, src, 0, src.length);
	}

	public void Replace(int writeIndex, byte [] src, int offset, int len) {
		if (writeIndex < ReadIndex || len < 0 || len > WriteIndex - writeIndex) {
			throw new IllegalStateException("Replace writeIndex=" + writeIndex + ", len=" + len
					+ " at " + ReadIndex + '/' + WriteIndex);
		}
		System.arraycopy(src, offset, Bytes, writeIndex, len);
	}

	public int BeginWriteWithSize4() {
		int saveSize = size();
		EnsureWrite(4);
		WriteIndex += 4;
		return saveSize;
	}

	public void EndWriteWithSize4(int saveSize) {
		if (saveSize < 0 || saveSize > WriteIndex - ReadIndex - 4) {
			throw new IllegalStateException("EndWriteWithSize4 saveSize=" + saveSize
					+ " at " + ReadIndex + '/' + WriteIndex);
		}
		int oldWriteIndex = ReadIndex + saveSize;
		intLeHandler.set(Bytes, oldWriteIndex, WriteIndex - oldWriteIndex - 4);
	}

	/**
	 * 开始写入变长 {@link #WriteUInt(int)} 长度前缀的载荷块（默认按 0 预估，预留 1 字节，覆盖 0..127 字节载荷）。
	 * 需与 {@link #EndWriteWithSize(long)}（或异常时 {@link #CancelWriteWithSize(long)}）配对，
	 * 产出字节流与 {@link #WriteBytes(byte[], int, int)} / {@link #WriteByteBuffer(ByteBuffer)} 完全一致。
	 */
	public long BeginWriteWithSize() {
		return BeginWriteWithSize(0);
	}

	/**
	 * 开始写入变长 {@link #WriteUInt(int)} 长度前缀的载荷块：按 {@code estimatedSize} 预留 1..5 字节前缀空间。
	 * 仅确保预留前缀本身可写，不替载荷预分配容量；编码期间允许扩容压缩（相对 {@code ReadIndex} 定位），
	 * 但不得手动修改 {@code ReadIndex}。
	 */
	public long BeginWriteWithSize(int estimatedSize) {
		if (estimatedSize < 0)
			throw new IllegalArgumentException("BeginWriteWithSize estimatedSize=" + estimatedSize);
		int saveSize = size();
		if (saveSize < 0) {
			throw new IllegalStateException("BeginWriteWithSize invalid indices at "
					+ ReadIndex + '/' + WriteIndex);
		}
		int reserved = WriteUIntSize(estimatedSize);
		EnsureWrite(reserved);
		WriteIndex += reserved;
		return ((long)reserved << 32) | (saveSize & 0xffff_ffffL);
	}

	/**
	 * 结束 {@link #BeginWriteWithSize(int)} 对应的变长长度前缀写入，回填最短规范 {@link #WriteUInt(int)} 长度并返回实际载荷字节数。
	 * 仅在实际前缀宽度与预留宽度不一致时平移载荷；扩容边界合并为一次分配与拷贝。
	 */
	public int EndWriteWithSize(long token) {
		int saveSize = (int)token;
		int reserved = (int)(token >>> 32);
		int curSize = size();
		if (reserved < 1 || reserved > 5 || saveSize < 0 || curSize < reserved || saveSize > curSize - reserved) {
			throw new IllegalStateException("EndWriteWithSize saveSize=" + saveSize + ", reserved=" + reserved
					+ " at " + ReadIndex + '/' + WriteIndex);
		}
		int payloadLen = curSize - saveSize - reserved;
		int actualWidth = WriteUIntSize(payloadLen);
		int diff = actualWidth - reserved;
		if (diff == 0) {
			writeUIntAt(Bytes, ReadIndex + saveSize, payloadLen, actualWidth);
		} else if (diff < 0) {
			byte[] bytes = Bytes;
			int start = ReadIndex + saveSize;
			if (payloadLen > 0)
				System.arraycopy(bytes, start + reserved, bytes, start + actualWidth, payloadLen);
			WriteIndex += diff;
			writeUIntAt(bytes, start, payloadLen, actualWidth);
		} else {
			int newWriteIndex = WriteIndex + diff;
			byte[] bytes = Bytes;
			if (newWriteIndex >= 0 && newWriteIndex <= bytes.length) {
				int start = ReadIndex + saveSize;
				System.arraycopy(bytes, start + reserved, bytes, start + actualWidth, payloadLen);
				WriteIndex = newWriteIndex;
				writeUIntAt(bytes, start, payloadLen, actualWidth);
			} else {
				// 空间不足（或 WriteIndex + diff 溢出）：合并压缩扩容与载荷右移，避免双拷贝；
				// needSize 按压缩后所需总长计算，溢出或超过 1GiB 由 toPower2 统一抛异常且不改原状态。
				int needSize = curSize + diff;
				byte[] newBytes = new byte[toPower2(needSize)];
				int readIndex = ReadIndex;
				if (saveSize > 0)
					System.arraycopy(bytes, readIndex, newBytes, 0, saveSize);
				System.arraycopy(bytes, readIndex + saveSize + reserved, newBytes, saveSize + actualWidth, payloadLen);
				writeUIntAt(newBytes, saveSize, payloadLen, actualWidth);
				Bytes = newBytes;
				ReadIndex = 0;
				WriteIndex = needSize;
			}
		}
		return payloadLen;
	}

	/** 放弃 {@link #BeginWriteWithSize(int)} 开启的写入，将 {@code WriteIndex} 恢复到对应的逻辑起点。 */
	public void CancelWriteWithSize(long token) {
		if (!TryCancelWriteWithSize(token)) {
			throw new IllegalStateException("CancelWriteWithSize saveSize=" + (int)token
					+ ", reserved=" + (int)(token >>> 32) + " at " + ReadIndex + '/' + WriteIndex);
		}
	}

	/**
	 * 供 {@code catch} 块使用的非抛异常回滚版本：若令牌合法且当前缓冲仍包含该逻辑起点，则恢复 {@code WriteIndex} 并返回 {@code true}；
	 * 否则返回 {@code false}，避免二次异常掩盖原始异常。
	 */
	public boolean TryCancelWriteWithSize(long token) {
		int saveSize = (int)token;
		int reserved = (int)(token >>> 32);
		if (reserved < 1 || reserved > 5 || saveSize < 0 || saveSize > size())
			return false;
		WriteIndex = ReadIndex + saveSize;
		return true;
	}

	// 按已知规范宽度 width (1..5) 原地写入非负 UInt，字节表示与 WriteUInt 完全一致。
	static void writeUIntAt(byte[] bytes, int pos, int v, int width) {
		switch (width) {
		case 1 -> bytes[pos] = (byte)v;
		case 2 -> {
			bytes[pos] = (byte)((v >>> 8) + 0x80);
			bytes[pos + 1] = (byte)v;
		}
		case 3 -> {
			bytes[pos] = (byte)((v >>> 16) + 0xc0);
			bytes[pos + 1] = (byte)(v >>> 8);
			bytes[pos + 2] = (byte)v;
		}
		case 4 -> intBeHandler.set(bytes, pos, v + 0xe000_0000);
		case 5 -> {
			bytes[pos] = (byte)0xf0;
			intBeHandler.set(bytes, pos + 1, v);
		}
		default -> throw new IllegalStateException("writeUIntAt invalid width=" + width);
		}
	}

	public static int ToInt(byte [] bytes, int offset) {
		return (int)intLeHandler.get(bytes, offset);
	}

	public static int ToIntBE(byte [] bytes, int offset) {
		return (int)intBeHandler.get(bytes, offset);
	}

	public static long ToLong(byte [] bytes, int offset) {
		return (long)longLeHandler.get(bytes, offset);
	}

	public static long ToLongBE(byte [] bytes, int offset) {
		return (long)longBeHandler.get(bytes, offset);
	}

	@SuppressWarnings("fallthrough")
	public static long ToLong(byte [] bytes, int offset, int length) {
		long v = 0;
		//@formatter:off
		switch (length) {
		//noinspection DefaultNotLastCaseInSwitch
		default: return (long)longLeHandler.get(bytes, offset);
		case 7:	v = ((long)(bytes[offset + 6] & 0xff) << 48);
		case 6: v += ((long)(bytes[offset + 5] & 0xff) << 40);
		case 5: v += ((long)(bytes[offset + 4] & 0xff) << 32);
		case 4: v += ((int)intLeHandler.get(bytes, offset) & 0xffff_ffffL); break;
		case 3: v += ((bytes[offset + 2] & 0xff) << 16);
		case 2: v += ((bytes[offset + 1] & 0xff) << 8);
		case 1: v += (bytes[offset] & 0xff);
		case 0:
		}
		//@formatter:on
		return v;
	}

	@SuppressWarnings("fallthrough")
	public static long ToLongBE(byte [] bytes, int offset, int length) {
		long v = 0;
		int s = 0;
		//@formatter:off
		switch (length) {
		//noinspection DefaultNotLastCaseInSwitch
		default: return (long)longBeHandler.get(bytes, offset);
		case 7:	v = (bytes[offset + 6] & 0xff); s = 8;
		case 6: v += (bytes[offset + 5] & 0xff) << s; s += 8;
		case 5: v += (bytes[offset + 4] & 0xff) << s; s += 8;
		case 4: v += ((int)intBeHandler.get(bytes, offset) & 0xffff_ffffL) << s; break;
		case 3: v += (bytes[offset + 2] & 0xff); s = 8;
		case 2: v += (bytes[offset + 1] & 0xff) << s; s += 8;
		case 1: v += (bytes[offset] & 0xff) << s;
		case 0:
		}
		//@formatter:on
		return v;
	}

	public static float ToFloat(byte [] bytes, int offset) {
		return Float.intBitsToFloat(ToInt(bytes, offset));
	}

	public static float ToFloatBE(byte [] bytes, int offset) {
		return Float.intBitsToFloat(ToIntBE(bytes, offset));
	}

	public static double ToDouble(byte [] bytes, int offset) {
		return Double.longBitsToDouble(ToLong(bytes, offset));
	}

	public static double ToDoubleBE(byte [] bytes, int offset) {
		return Double.longBitsToDouble(ToLongBE(bytes, offset));
	}

	/**
	 * 这个方法把剩余可用数据移到buffer开头。
	 * 【注意】这个方法会修改ReadIndex，WriteIndex。
	 * 最好仅在全部读取写入处理完成以后调用处理一次，
	 * 为下一次写入读取做准备。
	 */
	public void Compact() {
		int size = size();
		if (size > 0) {
			if (ReadIndex > 0) {
				System.arraycopy(Bytes, ReadIndex, Bytes, 0, size);
				ReadIndex = 0;
				WriteIndex = size;
			}
		} else
			Reset();
	}

	@Override
	public byte [] Copy() {
		int size = size();
		if (size == 0)
			return Empty;
		byte[] copy = new byte[size];
		System.arraycopy(Bytes, ReadIndex, copy, 0, size);
		return copy;
	}

	public byte [] CopyIf() {
		return WriteIndex == Bytes.length && ReadIndex == 0 ? Bytes : Copy();
	}

	@Override
	public byte [] getBytes(int offset, int length) {
		VerifyArrayIndex(Bytes, offset, length);
		var bytes = new byte[length];
		System.arraycopy(Bytes, offset, bytes, 0, length);
		return bytes;
	}

	@Override
	public void Reset() {
		ReadIndex = 0;
		WriteIndex = 0;
	}

	protected int toPower2(int needSize) {
		if (Integer.compareUnsigned(needSize, 0x4000_0000) > 0) {
			throw new IllegalStateException("invalid needSize=" + needSize
					+ " at " + ReadIndex + '/' + WriteIndex);
		}
		int size = 16;
		while (size < needSize)
			size <<= 1;
		return size;
	}

	private void growCapacity(int newSize) {
		byte[] newBytes = new byte[toPower2(newSize)];
		System.arraycopy(Bytes, ReadIndex, newBytes, 0, WriteIndex -= ReadIndex);
		ReadIndex = 0;
		Bytes = newBytes;
	}

	public void EnsureWrite(int size) {
		int newSize = WriteIndex + size;
		if ((size | newSize) < 0 || newSize > Bytes.length) // 负 size 或加法溢出交由 toPower2 统一抛上限异常
			growCapacity(size < 0 ? size : newSize);
	}

	private void growCapacityNoCompact(int newSize) {
		byte[] newBytes = new byte[toPower2(newSize)];
		System.arraycopy(Bytes, 0, newBytes, 0, WriteIndex);
		Bytes = newBytes;
	}

	public void ensureWriteNoCompact(int size) {
		int newSize = WriteIndex + size;
		if ((size | newSize) < 0 || newSize > Bytes.length) // 同 EnsureWrite，拦截负 size 与溢出回绕
			growCapacityNoCompact(size < 0 ? size : newSize);
	}

	@Override
	public void ensureRead(int size) {
		// 溢出安全校验：防止 ReadIndex + size 回绕或 size 为负。
		if (size < 0 || size > WriteIndex - ReadIndex)
			throwEnsureReadException(size);
	}

	public void WriteBool(boolean b) {
		EnsureWrite(1);
		Bytes[WriteIndex++] = (byte)(b ? 1 : 0);
	}

	@Override
	public boolean ReadBool() {
		ensureRead(1);
		int b = Bytes[ReadIndex];
		if ((b & ~1) == 0) { // fast-path
			ReadIndex++;
			return b != 0;
		}
		return ReadLong() != 0; // rare-path
	}

	public void WriteByte(byte v) {
		EnsureWrite(1);
		Bytes[WriteIndex++] = v;
	}

	public void WriteByte(int v) {
		EnsureWrite(1);
		Bytes[WriteIndex++] = (byte)v;
	}

	@Override
	public byte ReadByte() {
		ensureRead(1);
		return Bytes[ReadIndex++];
	}

	public void WriteInt4(int v) {
		EnsureWrite(4);
		int writeIndex = WriteIndex;
		WriteIndex = writeIndex + 4;
		intLeHandler.set(Bytes, writeIndex, v);
	}

	public void WriteInt4BE(int v) {
		EnsureWrite(4);
		int writeIndex = WriteIndex;
		WriteIndex = writeIndex + 4;
		intBeHandler.set(Bytes, writeIndex, v);
	}

	public void WriteInt4s(int v0, int v1) {
		WriteLong8(((long)v1 << 32) + (v0 & 0xffff_ffffL));
	}

	public void WriteInt4s(int [] buf, int offset, int length) {
		Objects.checkFromIndexSize(offset, length, buf.length);
		int n = Math.multiplyExact(length, Integer.BYTES);
		EnsureWrite(n);
		int writeIndex = WriteIndex;
		WriteIndex = writeIndex + n;
		for (int i = 0; i < length; i++, writeIndex += 4)
			intLeHandler.set(Bytes, writeIndex, buf[offset + i]);
	}

	@Override
	public int ReadInt4() {
		ensureRead(4);
		int v = ToInt(Bytes, ReadIndex);
		ReadIndex += 4;
		return v;
	}

	@Override
	public void ReadInt4s(int [] buf, int offset, int length) {
		Objects.checkFromIndexSize(offset, length, buf.length);
		int n = Math.multiplyExact(length, Integer.BYTES);
		ensureRead(n);
		int readIndex = ReadIndex;
		ReadIndex = readIndex + n;
		for (int i = 0; i < length; i++, readIndex += 4)
			buf[offset + i] = ToInt(Bytes, readIndex);
	}

	public void WriteLong8(long v) {
		EnsureWrite(8);
		int writeIndex = WriteIndex;
		WriteIndex = writeIndex + 8;
		longLeHandler.set(Bytes, writeIndex, v);
	}

	public void WriteLong8BE(long v) {
		EnsureWrite(8);
		int writeIndex = WriteIndex;
		WriteIndex = writeIndex + 8;
		longBeHandler.set(Bytes, writeIndex, v);
	}

	public void WriteLong8s(long v0, long v1) {
		EnsureWrite(16);
		int writeIndex = WriteIndex;
		WriteIndex = writeIndex + 16;
		longLeHandler.set(Bytes, writeIndex, v0);
		longLeHandler.set(Bytes, writeIndex + 8, v1);
	}

	public void WriteLong8s(long [] buf, int offset, int length) {
		Objects.checkFromIndexSize(offset, length, buf.length);
		int n = Math.multiplyExact(length, Long.BYTES);
		EnsureWrite(n);
		int writeIndex = WriteIndex;
		WriteIndex = writeIndex + n;
		for (int i = 0; i < length; i++, writeIndex += 8)
			longLeHandler.set(Bytes, writeIndex, buf[offset + i]);
	}

	@Override
	public long ReadLong8() {
		ensureRead(8);
		long v = ToLong(Bytes, ReadIndex);
		ReadIndex += 8;
		return v;
	}

	@Override
	public void ReadLong8s(long [] buf, int offset, int length) {
		Objects.checkFromIndexSize(offset, length, buf.length);
		int n = Math.multiplyExact(length, Long.BYTES);
		ensureRead(n);
		int readIndex = ReadIndex;
		ReadIndex = readIndex + n;
		for (int i = 0; i < length; i++, readIndex += 8)
			buf[offset + i] = ToLong(Bytes, readIndex);
	}

	// v看成无符号数时,与WriteULongSize的结果一致,即相当于WriteULongSize(v & 0xffff_ffffL);
	public static int WriteUIntSize(int v) {
		long u = v & 0xffff_ffffL;
		//@formatter:off
		if (u <        0x80) return 1;
		if (u <      0x4000) return 2;
		if (u <   0x20_0000) return 3;
		if (u < 0x1000_0000) return 4;
		return 5;
		//@formatter:on
	}

	// v看成无符号数时,与WriteULong的结果一致,即相当于WriteULong(v & 0xffff_ffffL);
	public void WriteUInt(int v) {
		long u = v & 0xffff_ffffL;
		if (u < 0x80) { // 0xxx xxxx
			EnsureWrite(1);
			Bytes[WriteIndex++] = (byte)u;
		} else if (u < 0x4000) { // 10xx xxxx +1B
			EnsureWrite(2);
			byte[] bytes = Bytes;
			int writeIndex = WriteIndex;
			WriteIndex = writeIndex + 2;
			bytes[writeIndex] = (byte)((u >> 8) + 0x80);
			bytes[writeIndex + 1] = (byte)u;
		} else if (u < 0x20_0000) { // 110x xxxx +2B
			EnsureWrite(3);
			byte[] bytes = Bytes;
			int writeIndex = WriteIndex;
			WriteIndex = writeIndex + 3;
			bytes[writeIndex] = (byte)((u >> 16) + 0xc0);
			bytes[writeIndex + 1] = (byte)(u >> 8);
			bytes[writeIndex + 2] = (byte)u;
		} else if (u < 0x1000_0000) { // 1110 xxxx +3B
			EnsureWrite(4);
			int writeIndex = WriteIndex;
			WriteIndex = writeIndex + 4;
			intBeHandler.set(Bytes, writeIndex, v + 0xe000_0000);
		} else { // 1111 0000 +4B
			EnsureWrite(5);
			byte[] bytes = Bytes;
			int writeIndex = WriteIndex;
			WriteIndex = writeIndex + 5;
			bytes[writeIndex] = (byte)0xf0;
			intBeHandler.set(bytes, writeIndex + 1, v);
		}
	}

	@Override
	public void SkipUInt() {
		ensureRead(1);
		int readIndex = ReadIndex;
		int v = Bytes[readIndex] & 0xff;
		if (v < 0x80)
			ReadIndex = readIndex + 1;
		else if (v < 0xc0) {
			ensureRead(2);
			ReadIndex = readIndex + 2;
		} else if (v < 0xe0) {
			ensureRead(3);
			ReadIndex = readIndex + 3;
		} else if (v < 0xf0) {
			ensureRead(4);
			ReadIndex = readIndex + 4;
		} else {
			ensureRead(5);
			ReadIndex = readIndex + 5;
		}
	}

	@SuppressWarnings("SuspiciousIndentAfterControlStatement")
	public static int WriteLongSize(long v) {
		//@formatter:off
		if (v >= 0) {
			if (v <                0x40 ) return 1;
			if (v <              0x2000 ) return 2;
			if (v <           0x10_0000 ) return 3;
			if (v <          0x800_0000 ) return 4;
			if (v <       0x4_0000_0000L) return 5;
			if (v <     0x200_0000_0000L) return 6;
			if (v <  0x1_0000_0000_0000L) return 7;
			if (v < 0x80_0000_0000_0000L) return 8;
										  return 9;
		}
		if (v >= -               0x40 ) return 1;
		if (v >= -             0x2000 ) return 2;
		if (v >= -          0x10_0000 ) return 3;
		if (v >= -         0x800_0000 ) return 4;
		if (v >= -      0x4_0000_0000L) return 5;
		if (v >= -    0x200_0000_0000L) return 6;
		if (v >= - 0x1_0000_0000_0000L) return 7;
		if (v >= -0x80_0000_0000_0000L) return 8;
		return 9;
		//@formatter:on
	}

	public void WriteLong(long v) {
		if (v >= 0) {
			if (v < 0x40) { // 00xx xxxx
				EnsureWrite(1);
				Bytes[WriteIndex++] = (byte)v;
			} else if (v < 0x2000) { // 010x xxxx +1B
				EnsureWrite(2);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 2;
				bytes[writeIndex] = (byte)((v >> 8) + 0x40);
				bytes[writeIndex + 1] = (byte)v;
			} else if (v < 0x10_0000) { // 0110 xxxx +2B
				EnsureWrite(3);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 3;
				bytes[writeIndex] = (byte)((v >> 16) + 0x60);
				bytes[writeIndex + 1] = (byte)(v >> 8);
				bytes[writeIndex + 2] = (byte)v;
			} else if (v < 0x800_0000) { // 0111 0xxx +3B
				EnsureWrite(4);
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 4;
				intBeHandler.set(Bytes, writeIndex, (int)v + 0x7000_0000);
			} else if (v < 0x4_0000_0000L) { // 0111 10xx +4B
				EnsureWrite(5);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 5;
				bytes[writeIndex] = (byte)((v >> 32) + 0x78);
				intBeHandler.set(bytes, writeIndex + 1, (int)v);
			} else if (v < 0x200_0000_0000L) { // 0111 110x +5B
				EnsureWrite(6);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 6;
				bytes[writeIndex] = (byte)((v >> 40) + 0x7c);
				bytes[writeIndex + 1] = (byte)(v >> 32);
				intBeHandler.set(bytes, writeIndex + 2, (int)v);
			} else if (v < 0x1_0000_0000_0000L) { // 0111 1110 +6B
				EnsureWrite(7);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 7;
				bytes[writeIndex] = (byte)0x7e;
				bytes[writeIndex + 1] = (byte)(v >> 40);
				bytes[writeIndex + 2] = (byte)(v >> 32);
				intBeHandler.set(bytes, writeIndex + 3, (int)v);
			} else if (v < 0x80_0000_0000_0000L) { // 0111 1111 0 +7B
				EnsureWrite(8);
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 8;
				longBeHandler.set(Bytes, writeIndex, v + 0x7f00_0000_0000_0000L);
			} else { // 0111 1111 1 +8B
				EnsureWrite(9);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 9;
				bytes[writeIndex] = (byte)0x7f;
				longBeHandler.set(bytes, writeIndex + 1, v + 0x8000_0000_0000_0000L);
			}
		} else {
			if (v >= -0x40) { // 11xx xxxx
				EnsureWrite(1);
				Bytes[WriteIndex++] = (byte)v;
			} else if (v >= -0x2000) { // 101x xxxx +1B
				EnsureWrite(2);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 2;
				bytes[writeIndex] = (byte)((v >> 8) - 0x40);
				bytes[writeIndex + 1] = (byte)v;
			} else if (v >= -0x10_0000) { // 1001 xxxx +2B
				EnsureWrite(3);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 3;
				bytes[writeIndex] = (byte)((v >> 16) - 0x60);
				bytes[writeIndex + 1] = (byte)(v >> 8);
				bytes[writeIndex + 2] = (byte)v;
			} else if (v >= -0x800_0000) { // 1000 1xxx +3B
				EnsureWrite(4);
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 4;
				intBeHandler.set(Bytes, writeIndex, (int)v - 0x7000_0000);
			} else if (v >= -0x4_0000_0000L) { // 1000 01xx +4B
				EnsureWrite(5);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 5;
				bytes[writeIndex] = (byte)((v >> 32) - 0x78);
				intBeHandler.set(bytes, writeIndex + 1, (int)v);
			} else if (v >= -0x200_0000_0000L) { // 1000 001x +5B
				EnsureWrite(6);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 6;
				bytes[writeIndex] = (byte)((v >> 40) - 0x7c);
				bytes[writeIndex + 1] = (byte)(v >> 32);
				intBeHandler.set(bytes, writeIndex + 2, (int)v);
			} else if (v >= -0x1_0000_0000_0000L) { // 1000 0001 +6B
				EnsureWrite(7);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 7;
				bytes[writeIndex] = (byte)0x81;
				bytes[writeIndex + 1] = (byte)(v >> 40);
				bytes[writeIndex + 2] = (byte)(v >> 32);
				intBeHandler.set(bytes, writeIndex + 3, (int)v);
			} else if (v >= -0x80_0000_0000_0000L) { // 1000 0000 1 +7B
				EnsureWrite(8);
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 8;
				longBeHandler.set(Bytes, writeIndex, v - 0x7f00_0000_0000_0000L);
			} else { // 1000 0000 0 +8B
				EnsureWrite(9);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 9;
				bytes[writeIndex] = (byte)0x80;
				longBeHandler.set(bytes, writeIndex + 1, v - 0x8000_0000_0000_0000L);
			}
		}
	}

	public static int WriteULongSize(long v) {
		//@formatter:off
		if (v <                 0x80 ) return v >= 0 ? 1 : 9;
		if (v <               0x4000 ) return 2;
		if (v <            0x20_0000 ) return 3;
		if (v <          0x1000_0000 ) return 4;
		if (v <        0x8_0000_0000L) return 5;
		if (v <      0x400_0000_0000L) return 6;
		if (v <   0x2_0000_0000_0000L) return 7;
		if (v < 0x100_0000_0000_0000L) return 8;
		return 9;
		//@formatter:on
	}

	// 参数v被看作是无符号64位整数
	public void WriteULong(long v) {
		if (v < 0x80) {
			if (v >= 0) { // 0xxx xxxx
				EnsureWrite(1);
				Bytes[WriteIndex++] = (byte)v;
				return;
			}
		} else {
			if (v < 0x4000) { // 10xx xxxx +1B
				EnsureWrite(2);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 2;
				bytes[writeIndex] = (byte)((v >> 8) + 0x80);
				bytes[writeIndex + 1] = (byte)v;
				return;
			}
			if (v < 0x20_0000) { // 110x xxxx +2B
				EnsureWrite(3);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 3;
				bytes[writeIndex] = (byte)((v >> 16) + 0xc0);
				bytes[writeIndex + 1] = (byte)(v >> 8);
				bytes[writeIndex + 2] = (byte)v;
				return;
			}
			if (v < 0x1000_0000) { // 1110 xxxx +3B
				EnsureWrite(4);
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 4;
				intBeHandler.set(Bytes, writeIndex, (int)v + 0xe000_0000);
				return;
			}
			if (v < 0x8_0000_0000L) { // 1111 0xxx +4B
				EnsureWrite(5);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 5;
				bytes[writeIndex] = (byte)((v >> 32) + 0xf0);
				intBeHandler.set(bytes, writeIndex + 1, (int)v);
				return;
			}
			if (v < 0x400_0000_0000L) { // 1111 10xx +5B
				EnsureWrite(6);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 6;
				bytes[writeIndex] = (byte)((v >> 40) + 0xf8);
				bytes[writeIndex + 1] = (byte)(v >> 32);
				intBeHandler.set(bytes, writeIndex + 2, (int)v);
				return;
			}
			if (v < 0x2_0000_0000_0000L) { // 1111 110x +6B
				EnsureWrite(7);
				byte[] bytes = Bytes;
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 7;
				bytes[writeIndex] = (byte)((v >> 48) + 0xfc);
				bytes[writeIndex + 1] = (byte)(v >> 40);
				bytes[writeIndex + 2] = (byte)(v >> 32);
				intBeHandler.set(bytes, writeIndex + 3, (int)v);
				return;
			}
			if (v < 0x100_0000_0000_0000L) { // 1111 1110 +7B
				EnsureWrite(8);
				int writeIndex = WriteIndex;
				WriteIndex = writeIndex + 8;
				longBeHandler.set(Bytes, writeIndex, v + 0xfe00_0000_0000_0000L);
				return;
			}
		}
		EnsureWrite(9); // 1111 1111 +8B
		byte[] bytes = Bytes;
		int writeIndex = WriteIndex;
		WriteIndex = writeIndex + 9;
		bytes[writeIndex] = (byte)0xff;
		longBeHandler.set(bytes, writeIndex + 1, v);
	}

	public void WriteVector2(Vector2 v) {
		EnsureWrite(8);
		byte[] bytes = Bytes;
		int i = WriteIndex;
		WriteIndex = i + 8;
		intLeHandler.set(bytes, i, Float.floatToRawIntBits(v.x));
		intLeHandler.set(bytes, i + 4, Float.floatToRawIntBits(v.y));
	}

	public void WriteVector3(Vector3 v) {
		EnsureWrite(12);
		byte[] bytes = Bytes;
		int i = WriteIndex;
		WriteIndex = i + 12;
		intLeHandler.set(bytes, i, Float.floatToRawIntBits(v.x));
		intLeHandler.set(bytes, i + 4, Float.floatToRawIntBits(v.y));
		intLeHandler.set(bytes, i + 8, Float.floatToRawIntBits(v.z));
	}

	public void WriteVector4(Vector4 v) {
		EnsureWrite(16);
		byte[] bytes = Bytes;
		int i = WriteIndex;
		WriteIndex = i + 16;
		intLeHandler.set(bytes, i, Float.floatToRawIntBits(v.x));
		intLeHandler.set(bytes, i + 4, Float.floatToRawIntBits(v.y));
		intLeHandler.set(bytes, i + 8, Float.floatToRawIntBits(v.z));
		intLeHandler.set(bytes, i + 12, Float.floatToRawIntBits(v.w));
	}

	public void WriteQuaternion(Quaternion v) {
		WriteVector4(v);
	}

	public void WriteVector2Int(Vector2Int v) {
		WriteInt(v.x);
		WriteInt(v.y);
	}

	public void WriteVector3Int(Vector3Int v) {
		WriteInt(v.x);
		WriteInt(v.y);
		WriteInt(v.z);
	}

	@Override
	public long ReadLong2BE() {
		ensureRead(2);
		byte[] bytes = Bytes;
		int readIndex = ReadIndex;
		ReadIndex = readIndex + 2;
		return ((bytes[readIndex] & 0xff) << 8) +
				(bytes[readIndex + 1] & 0xff);
	}

	@Override
	public long ReadLong3BE() {
		ensureRead(3);
		byte[] bytes = Bytes;
		int readIndex = ReadIndex;
		ReadIndex = readIndex + 3;
		return ((bytes[readIndex] & 0xff) << 16) +
				((bytes[readIndex + 1] & 0xff) << 8) +
				(bytes[readIndex + 2] & 0xff);
	}

	@Override
	public long ReadLong4BE() {
		ensureRead(4);
		int readIndex = ReadIndex;
		ReadIndex = readIndex + 4;
		return (int)intBeHandler.get(Bytes, readIndex) & 0xffff_ffffL;
	}

	@Override
	public long ReadLong5BE() {
		ensureRead(5);
		byte[] bytes = Bytes;
		int readIndex = ReadIndex;
		ReadIndex = readIndex + 5;
		return ((long)(bytes[readIndex] & 0xff) << 32) +
				((int)intBeHandler.get(bytes, readIndex + 1) & 0xffff_ffffL);
	}

	@Override
	public long ReadLong6BE() {
		ensureRead(6);
		byte[] bytes = Bytes;
		int readIndex = ReadIndex;
		ReadIndex = readIndex + 6;
		return ((long)(bytes[readIndex] & 0xff) << 40) +
				((long)(bytes[readIndex + 1] & 0xff) << 32) +
				((int)intBeHandler.get(bytes, readIndex + 2) & 0xffff_ffffL);
	}

	@Override
	public long ReadLong7BE() {
		ensureRead(7);
		byte[] bytes = Bytes;
		int readIndex = ReadIndex;
		ReadIndex = readIndex + 7;
		return ((long)(bytes[readIndex] & 0xff) << 48) +
				((long)(bytes[readIndex + 1] & 0xff) << 40) +
				((long)(bytes[readIndex + 2] & 0xff) << 32) +
				((int)intBeHandler.get(bytes, readIndex + 3) & 0xffff_ffffL);
	}

	@Override
	public long ReadLong8BE() {
		ensureRead(8);
		int readIndex = ReadIndex;
		ReadIndex = readIndex + 8;
		return (long)longBeHandler.get(Bytes, readIndex);
	}

	public void WriteInt(int v) {
		WriteLong(v);
	}

	public void WriteFloat(float v) {
		WriteInt4(Float.floatToRawIntBits(v));
	}

	public void WriteFloats(float [] buf, int offset, int length) {
		Objects.checkFromIndexSize(offset, length, buf.length);
		int n = Math.multiplyExact(length, Float.BYTES);
		EnsureWrite(n);
		int writeIndex = WriteIndex;
		WriteIndex = writeIndex + n;
		for (int i = 0; i < length; i++, writeIndex += 4)
			intLeHandler.set(Bytes, writeIndex, Float.floatToRawIntBits(buf[offset + i]));
	}

	@Override
	public float ReadFloat() {
		ensureRead(4);
		float v = ToFloat(Bytes, ReadIndex);
		ReadIndex += 4;
		return v;
	}

	@Override
	public void ReadFloats(float [] buf, int offset, int length) {
		Objects.checkFromIndexSize(offset, length, buf.length);
		int n = Math.multiplyExact(length, Float.BYTES);
		ensureRead(n);
		int readIndex = ReadIndex;
		ReadIndex = readIndex + n;
		for (int i = 0; i < length; i++, readIndex += 4)
			buf[offset + i] = ToFloat(Bytes, readIndex);
	}

	public void WriteDouble(double v) {
		WriteLong8(Double.doubleToRawLongBits(v));
	}

	public void WriteDoubles(double [] buf, int offset, int length) {
		Objects.checkFromIndexSize(offset, length, buf.length);
		int n = Math.multiplyExact(length, Double.BYTES);
		EnsureWrite(n);
		int writeIndex = WriteIndex;
		WriteIndex = writeIndex + n;
		for (int i = 0; i < length; i++, writeIndex += 8)
			longLeHandler.set(Bytes, writeIndex, Double.doubleToRawLongBits(buf[offset + i]));
	}

	@Override
	public double ReadDouble() {
		ensureRead(8);
		double v = ToDouble(Bytes, ReadIndex);
		ReadIndex += 8;
		return v;
	}

	@Override
	public void ReadDoubles(double [] buf, int offset, int length) {
		Objects.checkFromIndexSize(offset, length, buf.length);
		int n = Math.multiplyExact(length, Double.BYTES);
		ensureRead(n);
		int readIndex = ReadIndex;
		ReadIndex = readIndex + n;
		for (int i = 0; i < length; i++, readIndex += 8)
			buf[offset + i] = ToDouble(Bytes, readIndex);
	}

	public static int utf8Size(@Nullable String str) {
		if (str == null)
			return 0;
		long bn = 0; // UTF-8 长度可能超过 int 范围。
		for (int i = 0, cn = str.length(); i < cn; i++) {
			int c = str.charAt(i);
			if (c < 0x80)
				bn++;
			else if ((c & 0xfc00) == 0xd800 && i + 1 < cn && (str.charAt(i + 1) & 0xfc00) == 0xdc00) { // UTF-16 surrogate
				bn += 4;
				i++;
			} else
				bn += (c < 0x800 ? 2 : 3);
		}
		if (bn >= 1L << 31)
			throw new IllegalStateException("utf8Size overflow: " + bn + " (>= 2^31), string too large");
		return (int)bn;
	}

	public void WriteString(@Nullable String str) {
		if (str == null || str.isEmpty()) {
			WriteByte(0);
			return;
		}
		writeStringWithUtf8Size(str, utf8Size(str));
	}

	/** 精确预分配编码单个 boolean。 */
	public static ByteBuffer encodeBool(boolean b) {
		return Wrap(new byte[]{(byte)(b ? 1 : 0)});
	}

	/** 精确预分配编码单个 int（单次分支，避免 WriteLongSize + WriteLong 重复判断）。 */
	public static ByteBuffer encodeInt(int v) {
		return encodeLong(v);
	}

	/** 精确预分配编码单个 long（单次分支，避免 WriteLongSize + WriteLong 重复判断）。 */
	public static ByteBuffer encodeLong(long v) {
		if (v >= 0) {
			if (v < 0x40) // 00xx xxxx
				return Wrap(new byte[]{(byte)v});
			if (v < 0x2000) // 010x xxxx +1B
				return Wrap(new byte[]{(byte)((v >> 8) + 0x40), (byte)v});
			if (v < 0x10_0000) // 0110 xxxx +2B
				return Wrap(new byte[]{(byte)((v >> 16) + 0x60), (byte)(v >> 8), (byte)v});
			if (v < 0x800_0000) { // 0111 0xxx +3B
				byte[] bytes = new byte[4];
				intBeHandler.set(bytes, 0, (int)v + 0x7000_0000);
				return Wrap(bytes);
			}
			if (v < 0x4_0000_0000L) { // 0111 10xx +4B
				byte[] bytes = new byte[5];
				bytes[0] = (byte)((v >> 32) + 0x78);
				intBeHandler.set(bytes, 1, (int)v);
				return Wrap(bytes);
			}
			if (v < 0x200_0000_0000L) { // 0111 110x +5B
				byte[] bytes = new byte[6];
				bytes[0] = (byte)((v >> 40) + 0x7c);
				bytes[1] = (byte)(v >> 32);
				intBeHandler.set(bytes, 2, (int)v);
				return Wrap(bytes);
			}
			if (v < 0x1_0000_0000_0000L) { // 0111 1110 +6B
				byte[] bytes = new byte[7];
				bytes[0] = 0x7e;
				bytes[1] = (byte)(v >> 40);
				bytes[2] = (byte)(v >> 32);
				intBeHandler.set(bytes, 3, (int)v);
				return Wrap(bytes);
			}
			if (v < 0x80_0000_0000_0000L) { // 0111 1111 0 +7B
				byte[] bytes = new byte[8];
				longBeHandler.set(bytes, 0, v + 0x7f00_0000_0000_0000L);
				return Wrap(bytes);
			}
			// 0111 1111 1 +8B
			byte[] bytes = new byte[9];
			bytes[0] = 0x7f;
			longBeHandler.set(bytes, 1, v + 0x8000_0000_0000_0000L);
			return Wrap(bytes);
		}
		if (v >= -0x40) // 11xx xxxx
			return Wrap(new byte[]{(byte)v});
		if (v >= -0x2000) // 101x xxxx +1B
			return Wrap(new byte[]{(byte)((v >> 8) - 0x40), (byte)v});
		if (v >= -0x10_0000) // 1001 xxxx +2B
			return Wrap(new byte[]{(byte)((v >> 16) - 0x60), (byte)(v >> 8), (byte)v});
		if (v >= -0x800_0000) { // 1000 1xxx +3B
			byte[] bytes = new byte[4];
			intBeHandler.set(bytes, 0, (int)v - 0x7000_0000);
			return Wrap(bytes);
		}
		if (v >= -0x4_0000_0000L) { // 1000 01xx +4B
			byte[] bytes = new byte[5];
			bytes[0] = (byte)((v >> 32) - 0x78);
			intBeHandler.set(bytes, 1, (int)v);
			return Wrap(bytes);
		}
		if (v >= -0x200_0000_0000L) { // 1000 001x +5B
			byte[] bytes = new byte[6];
			bytes[0] = (byte)((v >> 40) - 0x7c);
			bytes[1] = (byte)(v >> 32);
			intBeHandler.set(bytes, 2, (int)v);
			return Wrap(bytes);
		}
		if (v >= -0x1_0000_0000_0000L) { // 1000 0001 +6B
			byte[] bytes = new byte[7];
			bytes[0] = (byte)0x81;
			bytes[1] = (byte)(v >> 40);
			bytes[2] = (byte)(v >> 32);
			intBeHandler.set(bytes, 3, (int)v);
			return Wrap(bytes);
		}
		if (v >= -0x80_0000_0000_0000L) { // 1000 0000 1 +7B
			byte[] bytes = new byte[8];
			longBeHandler.set(bytes, 0, v - 0x7f00_0000_0000_0000L);
			return Wrap(bytes);
		}
		// 1000 0000 0 +8B
		byte[] bytes = new byte[9];
		bytes[0] = (byte)0x80;
		longBeHandler.set(bytes, 1, v - 0x8000_0000_0000_0000L);
		return Wrap(bytes);
	}

	/** 精确预分配编码单个字符串，避免小缓冲区扩容拷贝。 */
	public static ByteBuffer encodeString(@Nullable String str) {
		if (str == null || str.isEmpty()) {
			ByteBuffer bb = Allocate(1);
			bb.WriteByte(0);
			return bb;
		}
		int bn = utf8Size(str);
		ByteBuffer bb = Allocate(Math.addExact(WriteUIntSize(bn), bn));
		bb.writeStringWithUtf8Size(str, bn);
		return bb;
	}

	private void writeStringWithUtf8Size(String str, int bn) {
		WriteUInt(bn);
		EnsureWrite(bn);
		byte[] buf = Bytes;
		int wi = WriteIndex;
		int cn = str.length();
		if (bn == cn) {
			for (int i = 0; i < cn; i++)
				buf[wi++] = (byte)str.charAt(i);
		} else {
			for (int i = 0; i < cn; i++) {
				int c = str.charAt(i);
				if (c < 0x80)
					buf[wi++] = (byte)c; // 0xxx xxxx
				else {
					if (c < 0x800)
						buf[wi++] = (byte)(0xc0 + (c >> 6)); // 110x xxxx  10xx xxxx
					else {
						if ((c & 0xfc00) == 0xd800 && i + 1 < cn && ((bn = str.charAt(i + 1)) & 0xfc00) == 0xdc00) { // UTF-16 surrogate
							i++;
							c = (c << 10) + bn + (0x10000 - (0xd800 << 10) - 0xdc00);
							buf[wi++] = (byte)(0xf0 + (c >> 18)); // 1111 0xxx  10xx xxxx  10xx xxxx  10xx xxxx
							buf[wi++] = (byte)(0x80 + ((c >> 12) & 0x3f));
						} else {
							if ((c & 0xf800) == 0xd800) // 孤立代理替换为 U+FFFD（3 字节，与 utf8Size 一致），保证输出合法 UTF-8
								c = 0xfffd;
							buf[wi++] = (byte)(0xe0 + (c >> 12)); // 1110 xxxx  10xx xxxx  10xx xxxx
						}
						buf[wi++] = (byte)(0x80 + ((c >> 6) & 0x3f));
					}
					buf[wi++] = (byte)(0x80 + (c & 0x3f));
				}
			}
		}
		WriteIndex = wi;
	}

	@Override
	public String ReadString() {
		int n = ReadUInt();
		if (n == 0)
			return "";
		if (n < 0) {
			throw new IllegalStateException("invalid length for ReadString: " + n
					+ " at " + ReadIndex + '/' + WriteIndex);
		}
		ensureRead(n);
		String v = new String(Bytes, ReadIndex, n, StandardCharsets.UTF_8);
		ReadIndex += n;
		return v;
	}

	public void WriteBytes(byte [] v) {
		WriteBytes(v, 0, v.length);
	}

	public void WriteBytes(byte [] v, int offset, int length) {
		WriteUInt(length);
		EnsureWrite(length);
		System.arraycopy(v, offset, Bytes, WriteIndex, length);
		WriteIndex += length;
	}

	public void WriteBinary(Binary binary) {
		binary.encode(this);
	}

	/** 精确预分配编码单个 Binary，避免小缓冲区扩容拷贝。 */
	public static ByteBuffer encodeBinary(Binary binary) {
		int n = binary.size();
		ByteBuffer bb = Allocate(Math.addExact(WriteUIntSize(n), n));
		binary.encode(bb);
		return bb;
	}

	@Override
	public byte [] ReadBytes() {
		int n = ReadUInt();
		if (n == 0)
			return Empty;
		if (n < 0) {
			throw new IllegalStateException("invalid length for ReadBytes: " + n
					+ " at " + ReadIndex + '/' + WriteIndex);
		}
		ensureRead(n);
		byte[] v = new byte[n];
		System.arraycopy(Bytes, ReadIndex, v, 0, n);
		ReadIndex += n;
		return v;
	}

	@Override
	public void Skip(int n) {
		ensureRead(n);
		ReadIndex += n;
	}

	/**
	 * 会推进ReadIndex，但是返回的ByteBuffer和原来的共享内存。
	 */
	@Override
	public ByteBuffer ReadByteBuffer() {
		int n = ReadUInt();
		if (n < 0) {
			throw new IllegalStateException("invalid length for ReadByteBuffer: " + n
					+ " at " + ReadIndex + '/' + WriteIndex);
		}
		ensureRead(n);
		int cur = ReadIndex;
		ReadIndex = cur + n;
		return Wrap(Bytes, cur, n);
	}

	public void WriteByteBuffer(ByteBuffer bb) {
		WriteBytes(bb.Bytes, bb.ReadIndex, bb.size());
	}

	/**
	 * 将 {@link Encodable} 以变长 {@link #WriteUInt(int)} 长度前缀直接编码到当前缓冲，返回实际载荷字节数。
	 * 编码前按 {@link Encodable#preAllocSize()} 预留前缀宽度，编码成功后回写实测尺寸，异常时自动回滚写入位置。
	 */
	public int WriteEncodable(Encodable sa) {
		int est = clampPreAllocSize(sa.preAllocSize());
		long token = BeginWriteWithSize(est);
		int size;
		try {
			sa.encode(this);
			size = EndWriteWithSize(token);
		} catch (Throwable t) {
			TryCancelWriteWithSize(token);
			throw t;
		}
		sa.preAllocSize(size);
		return size;
	}

	public void WriteJavaObject(java.io.Serializable obj) {
		try (var bs = new ByteArrayOutputStream();
			 var os = new ObjectOutputStream(bs)) {
			os.writeObject(obj);
			WriteBytes(bs.toByteArray());
		} catch (IOException e) {
			throw Task.forceThrow(e);
		}
	}

	@Override
	public String toString() {
		return BitConverter.toStringWithLimit(Bytes, ReadIndex, size(), 16, 4);
	}

	@Override
	public boolean equals(@Nullable Object other) {
		if (other instanceof ByteBuffer bb)
			return equals(bb);
		if (other instanceof NioByteBuffer nbb)
			return nbb.bb.equals(java.nio.ByteBuffer.wrap(Bytes, ReadIndex, size()));
		if (other instanceof Binary binary) {
			return Arrays.equals(Bytes, ReadIndex, WriteIndex,
					binary.bytesUnsafe(), binary.getOffset(), binary.getOffset() + binary.size());
		}
		return false;
	}

	/** 与裸字节数组按内容比较（equals 不接受 byte[] 以维持 equals/hashCode 契约）。 */
	public boolean contentEquals(byte [] other) {
		return Arrays.equals(Bytes, ReadIndex, WriteIndex, other, 0, other.length);
	}

	public boolean equals(@Nullable ByteBuffer other) {
		return this == other || other != null &&
				Arrays.equals(Bytes, ReadIndex, WriteIndex, other.Bytes, other.ReadIndex, other.WriteIndex);
	}

	public static int calc_hashnr(long value) {
		return (int)((value * 0x9E3779B97F4A7C15L) >> 32);
	}

	public static int calc_hashnr(String str) {
		int hash = 0;
		for (int i = 0, n = str.length(); i < n; i++)
			hash = (hash * 16777619) ^ str.charAt(i);
		return hash;
	}

	public static int calc_hashnr(byte [] keys) {
		return calc_hashnr(keys, 0, keys.length);
	}

	public static int calc_hashnr(byte [] keys, int offset, int len) {
		int hash = 0;
		for (int end = offset + len; offset < end; offset++)
			hash = (hash * 16777619) ^ keys[offset];
		return hash;
	}

	/** FNV 哈希统一入口：heap 缓冲走数组路径，direct 缓冲通过只读副本遍历。 */
	public static int calc_hashnr(java.nio.ByteBuffer bb) {
		if (bb.hasArray())
			return calc_hashnr(bb.array(), bb.arrayOffset() + bb.position(), bb.remaining());
		var dup = bb.duplicate();
		int hash = 0;
		while (dup.hasRemaining())
			hash = (hash * 16777619) ^ dup.get();
		return hash;
	}

	@Override
	public int hashCode() {
		return calc_hashnr(Bytes, ReadIndex, size());
	}

	public static void VerifyArrayIndex(byte [] bytes, int length) {
		int bytesLen = bytes.length;
		if ((length | (bytesLen - length)) < 0)
			throw new IllegalArgumentException(length + " > " + bytesLen);
	}

	public static void VerifyArrayIndex(byte [] bytes, int offset, int length) {
		int bytesLen = bytes.length, end;
		if ((offset | length | (end = offset + length) | (bytesLen - end)) < 0)
			throw new IllegalArgumentException(offset + " + " + length + " > " + bytesLen);
	}

	/**
	 * 单 int 轻量 Infinispan 风格自适应预分配水位：
	 * 低 31 位为容量（[MIN, MAX]），最高位为连续下降确认标志；
	 * 限幅 4 倍增长、连续两次 < 1/4 降半，稳态区间零写入。
	 */
	public static final class PreAllocSize {
		public static final int MIN = 16;
		public static final int MAX = 1 << 20;
		private static final int MASK = 0x7fff_ffff;
		private static final int DECREASE_PENDING = 0x8000_0000;

		private int state;

		public PreAllocSize() {
			this.state = MIN;
		}

		public PreAllocSize(int initialSize) {
			this.state = Math.clamp(initialSize, MIN, MAX);
		}

		public int get() {
			return state & MASK;
		}

		public int get(long knownBytes) {
			return clampPreAllocSize((state & MASK) + knownBytes);
		}

		public void record(int actualSize) {
			int cur = state;
			if (needUpdate(cur, actualSize))
				state = nextState(cur, actualSize);
		}

		public void record(int actualSize, long knownBytes) {
			long base = actualSize - knownBytes;
			int baseInt = base <= 0 ? 0 : (base >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int)base);
			record(baseInt);
		}

		/** 供单测/基准显式重置水位；业务编码路径请使用 {@link #record}。 */
		public void reset(int initialSize) {
			this.state = Math.clamp(initialSize, MIN, MAX);
		}

		int rawState() {
			return state;
		}

		static boolean needUpdate(int state, int actualSize) {
			return state < 0
					|| (actualSize > state && state < MAX)
					|| (state > 64 && actualSize < (state >>> 2));
		}

		static int nextState(int state, int actualSize) {
			int cur = state & MASK;
			if (cur < MIN)
				cur = MIN;
			if (actualSize > cur) {
				int limit = cur <= (MAX >>> 2) ? Math.max(cur << 2, 64) : MAX;
				return Math.min(actualSize, limit);
			}
			if (cur > 64 && actualSize < (cur >>> 2)) {
				if (state >= 0)
					return cur | DECREASE_PENDING;
				int next = Math.max(cur >>> 1, Math.max(actualSize, MIN));
				return Math.min(next, MAX);
			}
			return state < 0 ? cur : state;
		}
	}

	public static int clampPreAllocSize(long size) {
		if (size <= 0)
			return 0;
		return size >= 0x4000_0000 ? 0x4000_0000 : (int)size;
	}

	public static ByteBuffer encode(Serializable sa) {
		return encode((Encodable)sa);
	}

	public static ByteBuffer encode(Encodable sa) {
		ByteBuffer bb = Allocate(clampPreAllocSize(sa.preAllocSize()));
		sa.encode(bb);
		sa.preAllocSize(bb.WriteIndex);
		return bb;
	}

	/** 解码缺省的生成 Bean 或 BeanKey，解码器不得修改输入字节。 */
	public static <T extends Serializable> T decodeEmptyBean(T bean) {
		bean.decode(Wrap(EMPTY_BEAN_BODY));
		return bean;
	}

	/** 通过向工厂传入空 Bean 体读取缺省的 BeanKey。 */
	public static <T extends Encodable> T readEmptyBean(Function<IByteBuffer, T> reader) {
		return reader.apply(Wrap(EMPTY_BEAN_BODY));
	}

	public void encode(Collection<? extends Encodable> c) {
		WriteUInt(c.size());
		for (var s : c)
			s.encode(this);
	}

	public int WriteTag(int lastVarId, int varId, int type) {
		int deltaId = varId - lastVarId;
		if (deltaId <= 0) // deltaId 必须为正，避免回绕或落入控制字节区
			throw new IllegalStateException("WriteTag: varId " + varId + " <= lastVarId " + lastVarId);
		if (deltaId < 0xf)
			WriteByte((deltaId << TAG_SHIFT) + type);
		else {
			WriteByte(0xf0 + type);
			WriteUInt(deltaId - 0xf);
		}
		return varId;
	}

	public void WriteListType(int listSize, int elemType) {
		if (listSize < 0xf)
			WriteByte((listSize << TAG_SHIFT) + elemType);
		else {
			WriteByte(0xf0 + elemType);
			WriteUInt(listSize - 0xf);
		}
	}

	public void WriteMapType(int mapSize, int keyType, int valueType) {
		WriteByte((keyType << TAG_SHIFT) + valueType);
		WriteUInt(mapSize);
	}

	@Override
	public Vector2 ReadVector2() {
		ensureRead(8);
		int i = ReadIndex;
		float x = ToFloat(Bytes, i);
		float y = ToFloat(Bytes, i + 4);
		ReadIndex = i + 8;
		return new Vector2(x, y);
	}

	@Override
	public Vector3 ReadVector3() {
		ensureRead(12);
		int i = ReadIndex;
		float x = ToFloat(Bytes, i);
		float y = ToFloat(Bytes, i + 4);
		float z = ToFloat(Bytes, i + 8);
		ReadIndex = i + 12;
		return new Vector3(x, y, z);
	}

	@Override
	public Vector4 ReadVector4() {
		ensureRead(16);
		int i = ReadIndex;
		float x = ToFloat(Bytes, i);
		float y = ToFloat(Bytes, i + 4);
		float z = ToFloat(Bytes, i + 8);
		float w = ToFloat(Bytes, i + 12);
		ReadIndex = i + 16;
		return new Vector4(x, y, z, w);
	}

	@Override
	public Quaternion ReadQuaternion() {
		ensureRead(16);
		int i = ReadIndex;
		float x = ToFloat(Bytes, i);
		float y = ToFloat(Bytes, i + 4);
		float z = ToFloat(Bytes, i + 8);
		float w = ToFloat(Bytes, i + 12);
		ReadIndex = i + 16;
		return new Quaternion(x, y, z, w);
	}

	@Override
	public @Nullable ByteBuffer readUnknownField(int idx, int tag, @Nullable ByteBuffer unknown) {
		int beginIdx = ReadIndex;
		SkipUnknownField(tag);
		int size = ReadIndex - beginIdx;
		if (size > 0) {
			if (unknown == null)
				unknown = ByteBuffer.Allocate(ByteBuffer.WriteUIntSize(idx) + 1 + ByteBuffer.WriteUIntSize(size) + size);
			unknown.WriteUInt(idx);
			unknown.WriteByte(tag & TAG_MASK);
			unknown.WriteUInt(size);
			unknown.Append(Bytes, beginIdx, size);
			return unknown;
		}
		throw new UnsupportedOperationException("readUnknownField: unsupported for derived bean");
	}

	public int writeUnknownField(int lastIdx, long idx, ByteBuffer unknown) {
		int i = (int)idx;
		WriteTag(lastIdx, i, unknown.ReadByte());
		int size = unknown.ReadUInt();
		int readIndex = unknown.ReadIndex;
		Append(unknown.Bytes, readIndex, size);
		unknown.ReadIndex = readIndex + size;
		return i;
	}

	public void writeAllUnknownFields(int lastIdx, long idx, @Nullable ByteBuffer unknown) {
		if (idx == Long.MAX_VALUE)
			return;
		Objects.requireNonNull(unknown);
		do {
			lastIdx = writeUnknownField(lastIdx, idx, unknown);
			idx = unknown.readUnknownIndex();
		} while (idx != Long.MAX_VALUE);
	}

	public static <T> void BuildString(StringBuilder sb, @Nullable Iterable<T> c) {
		sb.append('[');
		int i = sb.length();
		if (c != null) {
			for (var e : c)
				sb.append(e).append(',');
		}
		int j = sb.length();
		if (i == j)
			sb.append(']');
		else
			sb.setCharAt(j - 1, ']');
	}

	public static <TK, TV> void BuildString(StringBuilder sb, @Nullable Map<TK, TV> map) {
		sb.append('{');
		if (map == null || map.isEmpty())
			sb.append('}');
		else {
			for (var e : map.entrySet())
				sb.append(e.getKey()).append(':').append(e.getValue()).append(',');
			sb.setCharAt(sb.length() - 1, '}');
		}
	}

	public static <TV> void BuildString(StringBuilder sb, @Nullable IntHashMap<TV> map) {
		sb.append('{');
		if (map == null || map.isEmpty())
			sb.append('}');
		else {
			for (var it = map.iterator(); it.moveToNext(); )
				sb.append(it.key()).append(':').append(it.value()).append(',');
			sb.setCharAt(sb.length() - 1, '}');
		}
	}

	public static <TV> void BuildString(StringBuilder sb, @Nullable LongHashMap<TV> map) {
		sb.append('{');
		if (map == null || map.isEmpty())
			sb.append('}');
		else {
			for (var it = map.iterator(); it.moveToNext(); )
				sb.append(it.key()).append(':').append(it.value()).append(',');
			sb.setCharAt(sb.length() - 1, '}');
		}
	}

	public static <TK> void BuildString(StringBuilder sb, @Nullable IdentityHashSet<TK> set) {
		sb.append('{');
		if (set == null || set.isEmpty())
			sb.append('}');
		else {
			for (var it = set.iterator(); it.moveToNext(); )
				sb.append(it.value()).append(',');
			sb.setCharAt(sb.length() - 1, '}');
		}
	}

	public static <T> void BuildSortedString(StringBuilder sb, @Nullable Iterable<T> c) {
		var strs = new ArrayList<String>();
		if (c != null) {
			for (var e : c)
				strs.add(e.toString());
		}
		Collections.sort(strs); // 排序，便于测试比较。

		sb.append('[');
		int i = sb.length();
		for (var e : strs)
			sb.append(e).append(',');
		int j = sb.length();
		if (i == j)
			sb.append(']');
		else
			sb.setCharAt(j - 1, ']');
	}

	public static <TK, TV extends @Nullable Object> void BuildSortedString(StringBuilder sb, @Nullable Map<TK, TV> map) {
		sb.append('{');
		if (map == null || map.isEmpty())
			sb.append('}');
		else {
			var strs = new ArrayList<String>();
			for (var e : map.entrySet())
				strs.add(e.getKey() + ":" + e.getValue());
			Collections.sort(strs); // 排序，便于测试比较。

			for (var str : strs)
				sb.append(str).append(',');
			sb.setCharAt(sb.length() - 1, '}');
		}
	}

	public static <TV> void BuildSortedString(StringBuilder sb, @Nullable IntHashMap<TV> map) {
		sb.append('{');
		if (map == null || map.isEmpty())
			sb.append('}');
		else {
			var strs = new ArrayList<String>();
			for (var it = map.iterator(); it.moveToNext(); )
				strs.add(it.key() + ":" + it.value());
			Collections.sort(strs); // 排序，便于测试比较。

			for (var str : strs)
				sb.append(str).append(',');
			sb.setCharAt(sb.length() - 1, '}');
		}
	}

	public static boolean Equals(byte @Nullable [] left, byte @Nullable [] right) {
		return Arrays.equals(left, right);
	}

	public static int Compare(byte @Nullable [] left, byte @Nullable [] right) {
		return Arrays.compareUnsigned(left, right);
	}

	public static byte[] Copy(byte [] src) {
		return src.clone();
	}

	public static byte[] Copy(byte [] src, int offset, int length) {
		return Arrays.copyOfRange(src, offset, offset + length);
	}

	@Override
	public int compareTo(ByteBuffer o) {
		return Arrays.compareUnsigned(Bytes, ReadIndex, WriteIndex, o.Bytes, o.ReadIndex, o.WriteIndex);
	}

	/** 从输入流中读取未知长度的数据,一直取到无法获取为止 */
	public ByteBuffer readStream(InputStream is) throws IOException {
		for (; ; ) {
			EnsureWrite(8192);
			byte[] buf = Bytes;
			int wi = WriteIndex;
			int n = is.read(buf, wi, buf.length - wi);
			if (n <= 0)
				break;
			WriteIndex = wi + n;
		}
		return this;
	}
}
