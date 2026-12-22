using System;
using Zeze.Serialize;
using Zeze.Util;

namespace Zeze.Transaction.Collections
{
    public static class Delta
    {
        internal static int Field(int last, int tag)
        {
            int delta = tag >> ByteBuffer.TAG_SHIFT;
            if (delta == 0)
                throw new InvalidOperationException("Invalid delta tag " + tag);
            return last + delta;
        }

        internal static void CheckType(int tag, int type)
        {
            if ((tag & ByteBuffer.TAG_MASK) != type)
                throw new InvalidOperationException($"Expected delta type {type}, got tag {tag}");
        }

        internal static int ListSize(ByteBuffer bb, int tag, int type)
        {
            CheckType(tag, ByteBuffer.LIST);
            int header = bb.ReadByte();
            CheckType(header, type);
            return bb.ReadTagSize(header);
        }

        internal static int MapSize(ByteBuffer bb, int tag, int keyType, int valueType)
        {
            CheckType(tag, ByteBuffer.MAP);
            if (bb.ReadByte() != ((keyType << ByteBuffer.TAG_SHIFT) | valueType))
                throw new InvalidOperationException("Unexpected delta map types");
            return bb.ReadUIntPositive();
        }

        public static T EditBean<T>(T value, ByteBuffer bb) where T : ConfBean
        {
            if (value == null)
                throw new InvalidOperationException("Missing bean for delta edit");
            value.ApplyDelta(bb);
            return value;
        }

        public static T ApplyOne<T>(ByteBuffer bb, int tag, T value, Func<T> create) where T : ConfBean
        {
            CheckType(tag, ByteBuffer.BEAN);
            switch (bb.ReadByte())
            {
                case 0: return value;
                case (1 << ByteBuffer.TAG_SHIFT) | ByteBuffer.BEAN:
                    value = create();
                    value.Decode(bb);
                    break;
                case (2 << ByteBuffer.TAG_SHIFT) | ByteBuffer.BEAN:
                    EditBean(value, bb);
                    break;
                default: throw new InvalidOperationException("Unknown bean delta operation");
            }
            RequireEnd(bb);
            return value;
        }

        public static T ApplyDynamic<T>(ByteBuffer bb, int tag, T value,
            Func<T, long> getId, Func<long, T> create) where T : ConfBean
        {
            CheckType(tag, ByteBuffer.BEAN);
            return EditDynamic(value, bb, getId, create);
        }

        // 动态集合直接保存业务对象。替换时须将新引用写回容器。
        public static T EditDynamic<T>(T value, ByteBuffer bb,
            Func<T, long> getId, Func<long, T> create) where T : ConfBean
        {
            switch (bb.ReadByte())
            {
                case 0: return value;
                case (1 << ByteBuffer.TAG_SHIFT) | ByteBuffer.DYNAMIC:
                    value = bb.ReadDynamicValue(ByteBuffer.DYNAMIC, create);
                    break;
                case (2 << ByteBuffer.TAG_SHIFT) | ByteBuffer.DYNAMIC:
                    long expected = bb.ReadLong();
                    if (value == null ? expected != 0 : expected == 0 || getId(value) != expected)
                        throw new InvalidOperationException("Dynamic edit type mismatch: " + expected);
                    (value ?? (ConfBean)ConfEmptyBean.Instance).ApplyDelta(bb);
                    break;
                default: throw new InvalidOperationException("Unknown dynamic delta operation");
            }
            RequireEnd(bb);
            return value;
        }

        internal static void RequireEnd(ByteBuffer bb)
        {
            if (bb.ReadByte() != 0)
                throw new InvalidOperationException("Expected end of delta operation");
        }
    }
}
