// auto-generated
using ByteBuffer = Zeze.Serialize.ByteBuffer;
using Environment = System.Environment;

// ReSharper disable ConvertConstructorToMemberInitializers EmptyConstructor PossibleNullReferenceException RedundantAssignment RedundantNameQualifier
// ReSharper disable once CheckNamespace
namespace Zeze.Builtin.Collections.LinkedMap
{
    [System.Serializable]
    public sealed class BLinkedMapNodeValue : Zeze.Util.ConfBean
    {
        public string Id; // LinkedMap的Key转成字符串类型
        public Zeze.Util.ConfBean Value;

        public static long GetSpecialTypeIdFromBean_2(Zeze.Util.ConfBean bean)
        {
            return Zeze.Collections.LinkedMap.GetSpecialTypeIdFromBean(bean);
        }

        public static Zeze.Util.ConfBean CreateBeanFromSpecialTypeId_2(long typeId)
        {
            return Zeze.Collections.LinkedMap.CreateBeanFromSpecialTypeId(typeId);
        }

        public BLinkedMapNodeValue()
        {
            Id = "";
        }

        public const long TYPEID = -6110801358414370128;
        public override long TypeId => -6110801358414370128;

        public override string ToString()
        {
            var sb = new System.Text.StringBuilder();
            BuildString(sb, 0);
            sb.Append(Environment.NewLine);
            return sb.ToString();
        }

        public override void BuildString(System.Text.StringBuilder sb, int level)
        {
            sb.Append(Zeze.Util.Str.Indent(level)).Append("Zeze.Builtin.Collections.LinkedMap.BLinkedMapNodeValue: {").Append(Environment.NewLine);
            level += 4;
            sb.Append(Zeze.Util.Str.Indent(level)).Append("Id").Append('=').Append(Id).Append(',').Append(Environment.NewLine);
            sb.Append(Zeze.Util.Str.Indent(level)).Append("Value").Append('=').Append(Environment.NewLine);
            Value?.BuildString(sb, level + 4);
            sb.Append(Environment.NewLine);
            level -= 4;
            sb.Append(Zeze.Util.Str.Indent(level)).Append('}');
        }

        public override void Encode(ByteBuffer _o_)
        {
            int _i_ = 0;
            {
                string _x_ = Id;
                if (_x_ != null && _x_.Length != 0)
                {
                    _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                    _o_.WriteString(_x_);
                }
            }
            {
                var _x_ = Value;
                if (_x_ != null)
                {
                    _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.DYNAMIC);
                    _o_.WriteDynamicValue(_x_, GetSpecialTypeIdFromBean_2);
                }
            }
            _o_.WriteByte(0);
        }

        public override void Decode(ByteBuffer _o_)
        {
            int _t_ = _o_.ReadByte();
            int _i_ = _o_.ReadTagSize(_t_);
            if (_i_ == 1)
            {
                Id = _o_.ReadString(_t_);
                _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
            }
            if (_i_ == 2)
            {
                Value = _o_.ReadDynamicValue(_t_, CreateBeanFromSpecialTypeId_2);
                _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
            }
            while (_t_ != 0)
            {
                _o_.SkipUnknownField(_t_);
                _o_.ReadTagSize(_t_ = _o_.ReadByte());
            }
        }

        protected override bool ApplyDeltaField(int _i_, int _t_, ByteBuffer _o_)
        {
            switch (_i_)
            {
            case 1:
                Id = _o_.ReadString(_t_);
                return true;
            case 2:
                Value = Zeze.Transaction.Collections.Delta.ApplyDynamic(_o_, _t_, Value, GetSpecialTypeIdFromBean_2, CreateBeanFromSpecialTypeId_2);
                return true;
            default: return base.ApplyDeltaField(_i_, _t_, _o_);
            }
        }

        public override void ClearParameters()
        {
            Id = "";
            Value = null;
        }
    }
}
