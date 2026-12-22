using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Globalization;
using ConfCsDynamicLogs.Demo;
using Zeze.Serialize;
using Zeze.Transaction;
using Zeze.Util;

CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo("fr-FR");
var table = new Orders();
for (int i = 0; i < 44; i++)
{
    var old = table.Value;
    var detail = old?.Detail;
    var payload = detail?.Payload;
    var quantity = old?.Quantities.FirstOrDefault();
    var line = old?.Lines.LastOrDefault();
    var item = old?.Items.GetValueOrDefault(1);
    var bb = ByteBuffer.Wrap(File.ReadAllBytes(Path.Combine(args[0], i + ".bin")));
    ChangesRecord.Apply(bb, name => name == "orders" ? table : throw new Exception(name));
    Check(bb.Size == 0, "unread delta " + i);
    var current = table.Value;
    var snapshot = ByteBuffer.Wrap(File.ReadAllBytes(Path.Combine(args[0], i + ".snapshot")));
    if (i == 43)
    {
        Check(current == null && snapshot.Size == 0, "remove");
        break;
    }
    var expected = new Order();
    expected.Decode(snapshot);
    Check(snapshot.Size == 0, "unread snapshot " + i);
    Check(current != null && (i == 0 || ReferenceEquals(old, current)), "record identity " + i);
    Check(current.Numbers.SequenceEqual(expected.Numbers) && current.Labels.SetEquals(expected.Labels)
        && current.Prices.OrderBy(p => p.Key).SequenceEqual(expected.Prices.OrderBy(p => p.Key))
        && current.Sorted.SequenceEqual(expected.Sorted)
        && current.Lines.Select(q => q.Value).SequenceEqual(expected.Lines.Select(q => q.Value))
        && current.Items.Count == expected.Items.Count && current.Items.All(p => expected.Items[p.Key].Value == p.Value.Value)
        && current.Ordered.Count == expected.Ordered.Count && current.Ordered.All(p => expected.Ordered[p.Key].Value == p.Value.Value)
        && (current.Codes ?? Array.Empty<byte>()).SequenceEqual(expected.Codes ?? Array.Empty<byte>())
        && (current.Weights ?? Array.Empty<float>()).SequenceEqual(expected.Weights ?? Array.Empty<float>())
        && current.Total == expected.Total && current.Note == expected.Note
        && current.Detail.Revision == expected.Detail.Revision
        && Number(current.Detail.Payload) == Number(expected.Detail.Payload)
        && Number(current.DirectQuantity) == Number(expected.DirectQuantity)
        && current.Amounts.Count == 0 && current.Quantities.Select(Number).SequenceEqual(expected.Quantities.Select(Number))
        && current.QuantityMap.Count == expected.QuantityMap.Count
        && current.QuantityMap.All(p => Number(p.Value) == Number(expected.QuantityMap[p.Key]))
        && current.AmountSorted.Count == expected.AmountSorted.Count
        && current.AmountSorted.All(p => ((Amount)p.Value).Value == ((Amount)expected.AmountSorted[p.Key]).Value),
        "snapshot mismatch " + i);
    switch (i)
    {
        case 4: Check(ReferenceEquals(quantity, current.Quantities[0]), "dynamic edit identity"); break;
        case 5: Check(current.DirectQuantity == null, "dynamic reset"); break;
        case 6: Check(ReferenceEquals(detail, current.Detail), "nested edit identity"); break;
        case 7: Check(ReferenceEquals(payload, current.Detail.Payload), "nested dynamic identity"); break;
        case 8: Check(!ReferenceEquals(detail, current.Detail), "whole bean replacement"); break;
        case 9:
            Check(current.Enabled && current.ByteValue == 255 && current.ShortValue == -300
                && current.Units == 123456 && current.Serial == long.MinValue
                && current.Ratio == 0.25f && current.Weight == -0.125
                && current.DataBytes.Equals(expected.DataBytes) && current.ProductKey.Number == 91
                && current.Point.y == 2 && current.Position.z == 3 && current.Color.w == 4
                && current.Rotation.w == 4 && current.Cell.x == -1 && current.GridPoint.y == -2,
                "scalar, key and vector fields");
            break;
        case 10:
            Check(ReferenceEquals(line, current.Lines[0]) && ReferenceEquals(item, current.Items[1]),
                "final list index and map identity");
            Check(current.QuantityMap[3] == null && !ReferenceEquals(quantity, current.Quantities[0]),
                "dynamic collection replacement");
            break;
    }
}

static int? Number(ConfBean bean) => ((Quantity)bean)?.Value;

var derived = new DerivedOrder();
var mixed = ByteBuffer.Allocate();
mixed.WriteTag(0, 10, ByteBuffer.BEAN);
mixed.WriteTag(0, 2, ByteBuffer.BEAN);
mixed.WriteTag(0, 2, ByteBuffer.INTEGER);
mixed.WriteInt(5);
mixed.WriteByte(0);
mixed.WriteByte(0);
mixed.WriteTag(10, 11, ByteBuffer.INTEGER);
mixed.WriteInt(7);
mixed.WriteByte(0);
derived.ApplyDelta(mixed);
Check(mixed.Size == 0 && derived.Detail.Revision == 5 && derived.LocalRevision == 7, "inherited fields");
derived.ClearParameters();
Check(derived.Detail.Revision == 0 && derived.LocalRevision == 0, "clear inherited and local fields");

var reusable = new Order { DirectQuantity = new Quantity { Value = 9 } };
reusable.ApplyDelta(ByteBuffer.Wrap(new byte[] { 0x76, 0x17, 0, 0, 0, 0 }));
Check(reusable.DirectQuantity == null, "dynamic reset before reuse");
reusable.ClearParameters();
reusable.DirectQuantity = new Quantity { Value = 7 };
reusable.ClearParameters();
Check(reusable.DirectQuantity == null, "clear populated dynamic field");

var stream = ByteBuffer.Wrap(new byte[] { 2, 0, 2, 0x36, 0x17, 7, 0x10, 9, 0, 0, 0, 0 });
Check(ReferenceEquals(derived, ChangesRecord.Apply(derived, stream, () => new DerivedOrder())), "empty edit");
derived = ChangesRecord.Apply(derived, stream, () => new DerivedOrder());
Check(ChangesRecord.Apply(derived, stream, () => new DerivedOrder()) == null && stream.Size == 0,
    "unknown nested field and consecutive records");

var wrapper = new WrappedQuantity();
wrapper.ApplyDelta(ByteBuffer.Wrap(new byte[] { 0x17, 7, 0x10, 9, 0, 0 }));
var wrapped = wrapper.Bean;
wrapper.ApplyDelta(ByteBuffer.Wrap(new byte[] { 0x27, 7, 0x10, 8, 0, 0 }));
Check(ReferenceEquals(wrapped, wrapper.Bean) && Number(wrapped) == 8, "wrapped dynamic edit");
Reject(() => wrapper.ApplyDelta(ByteBuffer.Wrap(new byte[] { 0x27, 6, 0, 0 })));
Reject(() => ChangesRecord.Apply<Order>(null, ByteBuffer.Wrap(new byte[] { 2, 0 }), () => new Order()));
Reject(() => ChangesRecord.Apply(new Order(), ByteBuffer.Wrap(new byte[] { 3 }), () => new Order()));
Reject(() => new Order().ApplyDelta(ByteBuffer.Wrap(new byte[] { 0x76, 0x17, 8, 0, 0, 0 })));
Reject(() => new Order().ApplyDelta(ByteBuffer.Wrap(new byte[] { 0x70, 1, 0 })));
Reject(() => new Order().ApplyDelta(ByteBuffer.Wrap(new byte[] { 0x16, 0x46, 0, 0, 0 })));
Reject(() => new Order().ApplyDelta(ByteBuffer.Wrap(new byte[] { 0x86, 0x35, 6, 1, 4, 0, 0, 0 })));
Reject(() => new Order().ApplyDelta(ByteBuffer.Wrap(new byte[] { 0x03, 0, 0 })));
Reject(() => new Order().ApplyDelta(ByteBuffer.Wrap(new byte[] { 0xf0, 0xf0, 0xff, 0xff, 0xff, 0xff })));
Reject(() => new Order().ApplyDelta(ByteBuffer.Wrap(new byte[] { 0x76, 0x17, 7 })));
Console.WriteLine("44 Java changes, snapshots and C# delta boundary checks passed");

static void Reject(Action action)
{
    try { action(); }
    catch (InvalidOperationException) { return; }
    catch (Exception e) when (e.Message.StartsWith("EnsureRead ")) { return; }
    throw new Exception("Expected invalid delta to fail");
}

static void Check(bool condition, string message)
{
    if (!condition)
        throw new Exception(message);
}

sealed class Orders : ChangesTable
{
    public DerivedOrder Value { get; private set; }

    public object DecodeKey(ByteBuffer bb)
    {
        var key = bb.ReadLong();
        if (key != 1 || bb.Size != 0)
            throw new Exception("invalid key");
        return key;
    }

    public ConfBean NewValueBean() => new DerivedOrder();
    public ConfBean Get(object key) => Value;
    public void Put(object key, ConfBean value) => Value = (DerivedOrder)value;
    public void Remove(object key) => Value = null;
}

sealed class WrappedQuantity : ConfDynamicBean
{
    public WrappedQuantity() : base(1, _ => 7, _ => new Quantity())
    {
    }
}
