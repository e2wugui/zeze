using System;
using System.Collections.Generic;
using Zeze.Serialize;

namespace Zeze.Transaction.Collections
{
    public static class SetDeltaCodec
    {
        public static void Apply<T>(ByteBuffer bb, int tag, ISet<T> set, int type, Func<ByteBuffer, T> read)
        {
            Delta.CheckType(tag, ByteBuffer.BEAN);
            int field = 0;
            while ((tag = bb.ReadByte()) != 0)
            {
                field = Delta.Field(field, tag);
                if (field > 2)
                    throw new InvalidOperationException("Unexpected set delta field " + field);
                for (int n = Delta.ListSize(bb, tag, type); n > 0; n--)
                {
                    if (field == 1)
                        set.Add(read(bb));
                    else
                        set.Remove(read(bb));
                }
            }
        }
    }
}
