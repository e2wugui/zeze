using System;
using Zeze.Serialize;
using Zeze.Util;

namespace Zeze.Transaction
{
    /// <summary>读取 Java Changes.Record。Edit 原位回放，失败后须丢弃副本并重新同步。</summary>
    public static class ChangesRecord
    {
        public const int Remove = 0;
        public const int Put = 1;
        public const int Edit = 2;

        public static void Apply(ByteBuffer bb, Func<string, ChangesTable> getTable)
        {
            var table = getTable(bb.ReadString());
            var keyBytes = bb.ReadByteBuffer();
            var key = table.DecodeKey(keyBytes);
            if (keyBytes.Size != 0)
                throw new InvalidOperationException("Unconsumed record key bytes");
            Apply(table, key, bb);
        }

        public static void Apply(ChangesTable table, object key, ByteBuffer bb)
        {
            int state = bb.ReadByte();
            var result = ApplyValue(state, state == Edit ? table.Get(key) : null, bb, table.NewValueBean);
            if (state == Put)
                table.Put(key, result);
            else if (state == Remove)
                table.Remove(key);
        }

        public static T Apply<T>(T previous, ByteBuffer bb, Func<T> newValue) where T : ConfBean
            => ApplyValue(bb.ReadByte(), previous, bb, newValue);

        private static T ApplyValue<T>(int state, T previous, ByteBuffer bb, Func<T> newValue) where T : ConfBean
        {
            switch (state)
            {
                case Remove:
                    return null;
                case Put:
                    var value = newValue();
                    value.Decode(bb);
                    return value;
                case Edit:
                    if (previous == null)
                        throw new InvalidOperationException("Cannot edit a missing record");
                    previous.ApplyDelta(bb);
                    return previous;
                default:
                    throw new InvalidOperationException("Unknown record change state " + state);
            }
        }
    }

    public interface ChangesTable
    {
        object DecodeKey(ByteBuffer bb);
        ConfBean NewValueBean();
        ConfBean Get(object key);
        void Put(object key, ConfBean value);
        void Remove(object key);
    }
}
