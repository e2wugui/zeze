using System;
using System.Collections.Generic;
using Zeze.Serialize;

namespace Zeze.Transaction.Collections
{
    public static class ListDeltaCodec
    {
        public static T[] ApplyArray<T>(ByteBuffer bb, int tag, T[] array, int type,
            Func<ByteBuffer, T> read, Func<T, ByteBuffer, T> edit = null)
        {
            var list = array != null ? new List<T>(array) : new List<T>();
            Apply(bb, tag, list, type, read, edit);
            if (array == null || list.Count != array.Length)
                return list.ToArray();
            list.CopyTo(array);
            return array;
        }

        public static void Apply<T>(ByteBuffer bb, int tag, List<T> list, int type,
            Func<ByteBuffer, T> read, Func<T, ByteBuffer, T> edit = null)
        {
            Delta.CheckType(tag, ByteBuffer.BEAN);
            int field = 0;
            while ((tag = bb.ReadByte()) != 0)
            {
                switch (field = Delta.Field(field, tag))
                {
                    case 1:
                        Delta.CheckType(tag, ByteBuffer.INTEGER);
                        long clear = bb.ReadLong();
                        if (clear == 1)
                            list.Clear();
                        else if (clear != 0)
                            throw new InvalidOperationException("Invalid list clear flag");
                        break;
                    case 2:
                        for (int n = Delta.ListSize(bb, tag, ByteBuffer.BEAN); n > 0; n--)
                            ApplyOperation(bb, list, type, read);
                        break;
                    case 3 when edit != null:
                        // 原位编辑使用所有结构操作完成后的下标。
                        for (int n = Delta.MapSize(bb, tag, ByteBuffer.INTEGER, ByteBuffer.BEAN); n > 0; n--)
                        {
                            int index = ReadIndex(bb);
                            T old = list[index];
                            T value = edit(old, bb);
                            if (!ReferenceEquals(old, value))
                                list[index] = value;
                        }
                        break;
                    default: throw new InvalidOperationException("Unexpected list delta field " + field);
                }
            }
        }

        private static int ReadIndex(ByteBuffer bb)
        {
            long index = bb.ReadLong();
            if (index < 0 || index > int.MaxValue)
                throw new InvalidOperationException("Invalid list index or count " + index);
            return (int)index;
        }

        private static void ApplyOperation<T>(ByteBuffer bb, List<T> list, int type, Func<ByteBuffer, T> read)
        {
            const int add = 1, modify = 2, remove = 3, value = 4, values = 5, count = 6;
            int tag = bb.ReadByte();
            int op = Delta.Field(0, tag);
            if (op != add && op != modify && op != remove)
                throw new InvalidOperationException("Invalid list operation " + op);
            Delta.CheckType(tag, ByteBuffer.INTEGER);
            int index = ReadIndex(bb);
            tag = bb.ReadByte();
            int size = 1;
            if (op == remove)
            {
                if (tag != 0)
                {
                    if (Delta.Field(op, tag) != count)
                        throw new InvalidOperationException("Expected list remove count");
                    Delta.CheckType(tag, ByteBuffer.INTEGER);
                    size = ReadIndex(bb);
                    Delta.RequireEnd(bb);
                }
                if (size == 0 || index > list.Count - size)
                    throw new InvalidOperationException("Invalid list remove range");
                list.RemoveRange(index, size);
                return;
            }

            switch (Delta.Field(op, tag))
            {
                case value:
                    Delta.CheckType(tag, type);
                    break;
                case values:
                    size = Delta.ListSize(bb, tag, type);
                    break;
                default: throw new InvalidOperationException("Expected list value or values");
            }
            if (size == 0 || (op == add ? index > list.Count || size > int.MaxValue - list.Count
                                         : index > list.Count - size))
                throw new InvalidOperationException("Invalid list delta range");
            if (op == add && size > 1 && index < list.Count)
            {
                // 批量插入只移动一次尾部，按实际读取量扩容。
                var items = new List<T>();
                for (int i = 0; i < size; i++)
                    items.Add(read(bb));
                list.InsertRange(index, items);
            }
            else
            {
                for (int i = 0; i < size; i++)
                {
                    if (op == add)
                        list.Insert(index + i, read(bb));
                    else
                        list[index + i] = read(bb);
                }
            }
            Delta.RequireEnd(bb);
        }
    }
}
