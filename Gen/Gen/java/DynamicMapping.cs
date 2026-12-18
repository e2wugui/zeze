using System.IO;
using Zeze.Gen.Types;

namespace Zeze.Gen.java
{
    internal static class DynamicMapping
    {
        internal static TypeDynamic GetType(Type type, bool isData = false)
        {
            // Data 不生成 GTable 单元格的动态包装类。
            return type switch
            {
                TypeMap map => map.ValueType as TypeDynamic,
                TypeSortedMap sorted => sorted.ValueType as TypeDynamic,
                TypeCollection coll => coll.ValueType as TypeDynamic,
                TypeGTable grid when !isData => grid.ValueType as TypeDynamic,
                _ => type as TypeDynamic
            };
        }

        internal static void Write(StreamWriter sw, string prefix, TypeDynamic type, bool isData)
        {
            var kind = isData ? "Data" : "Bean";
            var arg = isData ? "_d_" : "_b_";
            var id = isData ? "_typeId_" : "_t_";
            var empty = isData ? "Zeze.Transaction.EmptyBean.Data" : "Zeze.Transaction.EmptyBean";
            var getId = type.DynamicParams.GetSpecialTypeIdFromBean;
            sw.WriteLine($"{prefix}@Override");
            sw.WriteLine($"{prefix}public long toTypeId(Zeze.Transaction.{kind} {arg}) {{");
            if (string.IsNullOrEmpty(getId))
            {
                sw.WriteLine($"{prefix}    var {id} = {arg}.typeId();");
                sw.WriteLine($"{prefix}    if ({id} == {empty}.TYPEID)");
                sw.WriteLine($"{prefix}        return {empty}.TYPEID;");
                foreach (var real in type.RealBeans)
                {
                    sw.WriteLine($"{prefix}    if ({id} == {real.Value.TypeId}L)");
                    sw.WriteLine($"{prefix}        return {real.Key}L; // {real.Value.FullName}");
                }
                var field = type.Variable;
                sw.WriteLine($"{prefix}    throw new UnsupportedOperationException(\"Unknown Bean! dynamic@{((Bean)field.Bean).FullName}:{field.Name}:\" + {id});");
            }
            else
                sw.WriteLine($"{prefix}    return {getId.Replace("::", ".")}({arg});");
            sw.WriteLine($"{prefix}}}");
            sw.WriteLine();

            var factory = isData ? type.DynamicParams.CreateDataFromSpecialTypeId
                                 : type.DynamicParams.CreateBeanFromSpecialTypeId;
            // 只有配置生成的工厂对未知编号返回 null。
            var nullable = string.IsNullOrEmpty(factory) ? "@Nullable " : "";
            sw.WriteLine($"{prefix}@Override");
            sw.WriteLine($"{prefix}public Zeze.Transaction.{nullable}{kind} to{kind}(long _t_) {{");
            if (string.IsNullOrEmpty(factory))
            {
                foreach (var real in type.RealBeans)
                {
                    var suffix = isData && !real.Value.OnlyData ? ".Data" : "";
                    sw.WriteLine($"{prefix}    if (_t_ == {real.Key}L)");
                    sw.WriteLine($"{prefix}        return new {real.Value.FullName}{suffix}();");
                }
                var emptyValue = isData ? $"{empty}.instance" : $"new {empty}()";
                sw.WriteLine($"{prefix}    if (_t_ == {empty}.TYPEID)");
                sw.WriteLine($"{prefix}        return {emptyValue};");
                sw.WriteLine($"{prefix}    return null;");
            }
            else
                sw.WriteLine($"{prefix}    return {factory.Replace("::", ".")}(_t_);");
            sw.WriteLine($"{prefix}}}");
        }
    }
}
