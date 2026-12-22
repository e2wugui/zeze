using System;
using System.Text;
using Zeze.Serialize;
using Zeze.Transaction.Collections;

namespace Zeze.Util
{
    public abstract class ConfBean : Serializable
    {
        public readonly int VariableId; // reserve
        public const int ObjectIdStep = 4096; // 自增长步长。低位保留给Variable.Id。也就是，Variable.Id 最大只能是4095.
        public const int MaxVariableId = ObjectIdStep - 1;

        protected ConfBean()
        {
        }

        protected ConfBean(int varId)
        {
            VariableId = varId;
        }

        public abstract long TypeId { get; }

        public virtual void Encode(ByteBuffer bb)
        {
            throw new NotImplementedException();
        }

        public abstract void Decode(ByteBuffer bb);

        public virtual ConfBean Copy()
        {
            throw new NotImplementedException();
        }

        public virtual bool NegativeCheck()
        {
            return false;
        }

        public virtual void BuildString(StringBuilder sb, int level)
        {
            sb.Append(new string(' ', level)).Append("{}").Append(Environment.NewLine);
        }

        /// <summary>原位回放一条增量。失败时可能已部分修改，须丢弃副本并重新同步。</summary>
        public void ApplyDelta(ByteBuffer bb) => ApplyDeltaImpl(bb);

        public void ApplyDelta(int tag, ByteBuffer bb)
        {
            if ((tag & ByteBuffer.TAG_MASK) != ByteBuffer.BEAN)
                throw new InvalidOperationException("Expected BEAN delta");
            ApplyDelta(bb);
        }

        protected virtual void ApplyDeltaImpl(ByteBuffer bb)
        {
            int id = 0;
            for (int tag; (tag = bb.ReadByte()) != 0;)
            {
                int delta = bb.ReadTagSize(tag);
                if (delta <= 0 || delta > int.MaxValue - id)
                    throw new InvalidOperationException("Invalid delta field after " + id);
                id += delta;
                if (!ApplyDeltaField(id, tag, bb))
                    bb.SkipUnknownField(tag);
            }
        }

        protected virtual bool ApplyDeltaField(int id, int tag, ByteBuffer bb) => false;

        public virtual void ClearParameters()
        {
            throw new NotImplementedException();
        }
    }

    public class ConfEmptyBean : ConfBean
    {
        public const long TYPEID = 0; // 用0，而不是Bean.Hash("")，可能0更好吧。
        public static readonly ConfEmptyBean Instance = new ConfEmptyBean();

        public override long TypeId => TYPEID;

        public override void Decode(ByteBuffer bb)
        {
            bb.SkipUnknownField(ByteBuffer.BEAN);
        }

        public override void Encode(ByteBuffer bb)
        {
            bb.WriteByte(0);
        }

        public override ConfBean Copy()
        {
            return Instance;
        }

        public override string ToString()
        {
            return "()";
        }

        public override void ClearParameters()
        {
        }
    }

    public class ConfDynamicBean : ConfBean
    {
        private ConfBean _Bean;

        public readonly Func<ConfBean, long> GetSpecialTypeIdFromBean;
        public readonly Func<long, ConfBean> CreateBeanFromSpecialTypeId;

        public ConfDynamicBean(int variableId, Func<ConfBean, long> get, Func<long, ConfBean> create) : base(variableId)
        {
            _Bean = ConfEmptyBean.Instance;

            GetSpecialTypeIdFromBean = get;
            CreateBeanFromSpecialTypeId = create;
        }

        public override long TypeId => IsEmpty() ? 0 : SpecialTypeId(_Bean);

        public ConfBean Bean
        {
            get => _Bean;
            set
            {
                if (value == null)
                    throw new ArgumentNullException(nameof(value));

                if (!(value is ConfEmptyBean))
                    SpecialTypeId(value);
                _Bean = value;
            }
        }

        public bool IsEmpty()
        {
            return _Bean is ConfEmptyBean;
        }

        public void Assign(ConfDynamicBean other)
        {
            Bean = other.Bean.Copy();
        }

        private long SpecialTypeId(ConfBean bean)
        {
            long id = GetSpecialTypeIdFromBean(bean);
            return id != 0 ? id : throw new InvalidOperationException("Dynamic type 0 is reserved");
        }

        public override void Encode(ByteBuffer bb) => bb.WriteDynamicValue(_Bean, SpecialTypeId);

        public override void Decode(ByteBuffer bb)
        {
            _Bean = bb.ReadDynamicValue(ByteBuffer.DYNAMIC, CreateBeanFromSpecialTypeId) ?? ConfEmptyBean.Instance;
        }

        public override ConfBean Copy()
        {
            return new ConfDynamicBean(VariableId, GetSpecialTypeIdFromBean, CreateBeanFromSpecialTypeId)
            {
                _Bean = Bean.Copy()
            };
        }

        public override bool NegativeCheck()
        {
            return Bean.NegativeCheck();
        }

        protected override void ApplyDeltaImpl(ByteBuffer bb)
        {
            _Bean = Delta.EditDynamic(IsEmpty() ? null : _Bean, bb, SpecialTypeId,
                CreateBeanFromSpecialTypeId) ?? ConfEmptyBean.Instance;
        }

        public override void ClearParameters()
        {
            Bean.ClearParameters();
        }
    }
}
