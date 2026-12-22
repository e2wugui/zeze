using System;
using System.Collections.Generic;
using Zeze.Serialize;

namespace Zeze.Transaction.Collections
{
    public static class MapDeltaCodec
    {
        public static void Apply<K, V>(ByteBuffer bb, int tag, IDictionary<K, V> map,
            int keyType, Func<ByteBuffer, K> readKey, int valueType, Func<ByteBuffer, V> readValue,
            Func<V, ByteBuffer, V> edit = null)
        {
            Delta.CheckType(tag, ByteBuffer.BEAN);
            int field = 0;
            while ((tag = bb.ReadByte()) != 0)
            {
                switch (field = Delta.Field(field, tag))
                {
                    case 1: // removed
                        for (int n = Delta.ListSize(bb, tag, keyType); n > 0; n--)
                            map.Remove(readKey(bb));
                        break;
                    case 2: // replaced
                        for (int n = Delta.MapSize(bb, tag, keyType, valueType); n > 0; n--)
                            map[readKey(bb)] = readValue(bb);
                        break;
                    case 3 when edit != null:
                        for (int n = Delta.MapSize(bb, tag, keyType, ByteBuffer.BEAN); n > 0; n--)
                        {
                            K key = readKey(bb);
                            if (!map.TryGetValue(key, out V old))
                                throw new InvalidOperationException("Missing map delta key " + key);
                            V value = edit(old, bb);
                            if (!ReferenceEquals(value, old))
                                map[key] = value;
                        }
                        break;
                    default: throw new InvalidOperationException("Unexpected map delta field " + field);
                }
            }
        }
    }
}
