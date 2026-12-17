using System.IO;
using Zeze.Gen.Types;

namespace Zeze.Gen.java
{
    public class FollowerApply : Visitor
    {
        readonly StreamWriter sw;
        readonly Variable var;
        readonly string prefix;

        public static void Make(Bean bean, StreamWriter sw, string prefix)
        {
            bool needApplyVars = false;
            foreach (var v in bean.Variables)
            {
                if (!v.Transient && !bean.Version.Equals(v.Name))
                    needApplyVars = true;
            }
            if (!needApplyVars)
                return;

            sw.WriteLine(prefix + "@Override");
            sw.WriteLine(prefix + "protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {");
            sw.WriteLine(prefix + "    switch (_i_) {");
            foreach (var v in bean.Variables)
            {
                if (v.Transient)
                    continue;
                if (bean.Version.Equals(v.Name))
                    continue; // 版本变量不参与增量复现。
                v.VariableType.Accept(new FollowerApply(v, sw, prefix + "    "));
            }
            sw.WriteLine(prefix + "    default: return super.applyDeltaField(_i_, _t_, _o_);");
            sw.WriteLine(prefix + "    }");
            sw.WriteLine(prefix + "}");
            sw.WriteLine();
        }

        public void Visit(TypeBool type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadBool(_t_); return true;");
        }

        public void Visit(TypeByte type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadByte(_t_); return true;");
        }

        public void Visit(TypeShort type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadShort(_t_); return true;");
        }

        public void Visit(TypeInt type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadInt(_t_); return true;");
        }

        public void Visit(TypeLong type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadLong(_t_); return true;");
        }

        public void Visit(TypeFloat type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadFloat(_t_); return true;");
        }

        public void Visit(TypeDouble type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadDouble(_t_); return true;");
        }

        public void Visit(TypeBinary type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadBinary(_t_); return true;");
        }

        public void Visit(TypeString type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadString(_t_); return true;");
        }

        public void Visit(TypeList type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate}.applyFramedDelta(_t_, _o_); return true;");
        }

        public void Visit(TypeSet type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate}.applyFramedDelta(_t_, _o_); return true;");
        }

        public void Visit(TypeMap type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate}.applyFramedDelta(_t_, _o_); return true;");
        }

        public void Visit(TypeSortedMap type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate}.applyFramedDelta(_t_, _o_); return true;");
        }

        public void Visit(Bean type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate}.applyFramedDelta(_t_, _o_); return true;");
        }

        public void Visit(BeanKey type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = {Decode.ReadBeanKey(TypeName.GetName(type), "_o_", "_t_")}; return true;");
        }

        public void Visit(TypeDynamic type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate}.applyFramedDelta(_t_, _o_); return true;");
        }

        public void Visit(TypeQuaternion type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadQuaternion(_t_); return true;");
        }

        public void Visit(TypeVector2 type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadVector2(_t_); return true;");
        }

        public void Visit(TypeVector2Int type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadVector2Int(_t_); return true;");
        }

        public void Visit(TypeVector3 type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadVector3(_t_); return true;");
        }

        public void Visit(TypeVector3Int type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadVector3Int(_t_); return true;");
        }

        public void Visit(TypeVector4 type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = _o_.ReadVector4(_t_); return true;");
        }

        public void Visit(TypeDecimal type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate} = new java.math.BigDecimal(_o_.ReadString(_t_)); return true;");
        }

        public void Visit(TypeGTable type)
        {
            sw.WriteLine(prefix + $"case {var.Id}: {var.NamePrivate}.getPMap2().applyFramedDelta(_t_, _o_); return true;");
        }

        public FollowerApply(Variable var, StreamWriter sw, string prefix)
        {
            this.var = var;
            this.sw = sw;
            this.prefix = prefix;
        }
    }
}
