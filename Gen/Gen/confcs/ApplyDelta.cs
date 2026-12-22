using System;
using System.IO;
using System.Linq;
using Zeze.Gen.Types;
using Type = Zeze.Gen.Types.Type;

namespace Zeze.Gen.confcs
{
    internal static class ApplyDelta
    {
        const string Collections = "Zeze.Transaction.Collections.";

        public static void Make(Bean bean, StreamWriter sw, string prefix)
        {
            var fields = bean.Variables.Where(v => !v.Transient && v.Name != bean.Version).ToList();
            if (fields.Count == 0)
                return;

            sw.WriteLine(prefix + "protected override bool ApplyDeltaField(int _i_, int _t_, ByteBuffer _o_)");
            sw.WriteLine(prefix + "{");
            sw.WriteLine(prefix + "    switch (_i_)");
            sw.WriteLine(prefix + "    {");
            foreach (var v in fields)
            {
                sw.WriteLine($"{prefix}    case {v.Id}:");
                sw.WriteLine($"{prefix}        {Statement(v)};");
                sw.WriteLine(prefix + "        return true;");
            }
            sw.WriteLine(prefix + "    default: return base.ApplyDeltaField(_i_, _t_, _o_);");
            sw.WriteLine(prefix + "    }");
            sw.WriteLine(prefix + "}");
            sw.WriteLine();
        }

        static string Statement(Variable v)
        {
            var field = v.NameUpper1;
            var args = $"_o_, _t_, {field}";
            var mapping = $"GetSpecialTypeIdFromBean_{v.Id}, CreateBeanFromSpecialTypeId_{v.Id}";

            string Reader(Type type)
            {
                var tag = cs.TypeTagName.GetName(type);
                var read = type is TypeDynamic
                    ? $"_b_.ReadDynamicValue({tag}, CreateBeanFromSpecialTypeId_{v.Id})"
                    : cs.Decode.ReadElement(type, tag, "_b_");
                return $"{tag}, _b_ => {read}";
            }

            string Value(Type type) => Reader(type) + (type switch
            {
                TypeDynamic => $", (_v_, _b_) => {Collections}Delta.EditDynamic(_v_, _b_, {mapping})",
                Bean => $", {Collections}Delta.EditBean",
                _ => ""
            });

            return v.VariableType switch
            {
                TypeList list when list is TypeArray || list.FixSize >= 0 =>
                    $"{field} = {Collections}ListDeltaCodec.ApplyArray({args}, {Value(list.ValueType)})",
                TypeList list => $"{Collections}ListDeltaCodec.Apply({args}, {Value(list.ValueType)})",
                TypeSet set => $"{Collections}SetDeltaCodec.Apply({args}, {Reader(set.ValueType)})",
                TypeMap map => $"{Collections}MapDeltaCodec.Apply({args}, {Reader(map.KeyType)}, {Value(map.ValueType)})",
                TypeSortedMap map => $"{Collections}MapDeltaCodec.Apply({args}, {Reader(map.KeyType)}, {Value(map.ValueType)})",
                TypeDynamic => $"{field} = {Collections}Delta.ApplyDynamic({args}, {mapping})",
                Bean bean => $"{field} = {Collections}Delta.ApplyOne({args}, () => new {bean.FullName}())",
                TypeGTable => throw new NotSupportedException($"confcs delta does not support GTable: {v.Name}"),
                _ => $"{field} = {cs.Decode.ReadElement(v.VariableType, "_t_", "_o_")}"
            };
        }
    }
}
