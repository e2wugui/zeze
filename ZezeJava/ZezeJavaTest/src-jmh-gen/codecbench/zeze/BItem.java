// auto-generated @formatter:off
package codecbench.zeze;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BItem extends Zeze.Transaction.Bean implements BItemReadOnly {
    public static final long TYPEID = 6775335958846869096L;

    private long _id;
    private int _templateId;
    private int _count;
    private final Zeze.Transaction.Collections.PList2<codecbench.zeze.BAttribute> _attributes;
    private static final Zeze.Transaction.Collections.List2Meta<codecbench.zeze.BAttribute> meta1_attributes
            = Zeze.Transaction.Collections.List2Meta.get(codecbench.zeze.BAttribute.class);

    private static final java.lang.invoke.VarHandle vh_id;
    private static final java.lang.invoke.VarHandle vh_templateId;
    private static final java.lang.invoke.VarHandle vh_count;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_id = _l_.findVarHandle(BItem.class, "_id", long.class);
            vh_templateId = _l_.findVarHandle(BItem.class, "_templateId", int.class);
            vh_count = _l_.findVarHandle(BItem.class, "_count", int.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public long getId() {
        if (!isManaged())
            return _id;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _id;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _id;
    }

    public void setId(long _v_) {
        if (!isManaged()) {
            _id = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 1, vh_id, _v_));
    }

    @Override
    public int getTemplateId() {
        if (!isManaged())
            return _templateId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _templateId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _templateId;
    }

    public void setTemplateId(int _v_) {
        if (!isManaged()) {
            _templateId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_templateId, _v_));
    }

    @Override
    public int getCount() {
        if (!isManaged())
            return _count;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _count;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _count;
    }

    public void setCount(int _v_) {
        if (!isManaged()) {
            _count = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_count, _v_));
    }

    public Zeze.Transaction.Collections.PList2<codecbench.zeze.BAttribute> getAttributes() {
        return _attributes;
    }

    @Override
    public Zeze.Transaction.Collections.PList2ReadOnly<codecbench.zeze.BAttribute, codecbench.zeze.BAttributeReadOnly> getAttributesReadOnly() {
        return new Zeze.Transaction.Collections.PList2ReadOnly<>(_attributes);
    }

    @SuppressWarnings("deprecation")
    public BItem() {
        _attributes = new Zeze.Transaction.Collections.PList2<>(meta1_attributes);
        _attributes.variableId(4);
    }

    @SuppressWarnings("deprecation")
    public BItem(long _id_, int _templateId_, int _count_) {
        _id = _id_;
        _templateId = _templateId_;
        _count = _count_;
        _attributes = new Zeze.Transaction.Collections.PList2<>(meta1_attributes);
        _attributes.variableId(4);
    }

    @Override
    public void reset() {
        setId(0);
        setTemplateId(0);
        setCount(0);
        _attributes.clear();
        _unknown_ = null;
    }

    @Override
    public codecbench.zeze.BItem.Data toData() {
        var _d_ = new codecbench.zeze.BItem.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((codecbench.zeze.BItem.Data)_o_);
    }

    public void assign(BItem.Data _o_) {
        setId(_o_._id);
        setTemplateId(_o_._templateId);
        setCount(_o_._count);
        _attributes.clear();
        for (var _e_ : _o_._attributes) {
            var _v_ = new codecbench.zeze.BAttribute();
            _v_.assign(_e_);
            _attributes.add(_v_);
        }
        _unknown_ = null;
    }

    public void assign(BItem _o_) {
        setId(_o_.getId());
        setTemplateId(_o_.getTemplateId());
        setCount(_o_.getCount());
        _attributes.clear();
        for (var _e_ : _o_._attributes)
            _attributes.add(_e_.copy());
        _unknown_ = _o_._unknown_;
    }

    public BItem copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BItem copy() {
        var _c_ = new BItem();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BItem _a_, BItem _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    @Override
    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        var _i2_ = Zeze.Util.Str.indent(_l_ + 8);
        _s_.append("codecbench.zeze.BItem: {\n");
        _s_.append(_i1_).append("id=").append(getId()).append(",\n");
        _s_.append(_i1_).append("templateId=").append(getTemplateId()).append(",\n");
        _s_.append(_i1_).append("count=").append(getCount()).append(",\n");
        _s_.append(_i1_).append("attributes=[");
        if (!_attributes.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _attributes) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_attributes.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("]\n");
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_.get();
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_.record(_s_);
    }

    private byte @Nullable [] _unknown_;

    public byte @Nullable [] unknown() {
        return _unknown_;
    }

    public void clearUnknown() {
        _unknown_ = null;
    }

    @Override
    public void encode(ByteBuffer _o_) {
        ByteBuffer _u_ = null;
        var _ua_ = _unknown_;
        var _ui_ = _ua_ != null ? (_u_ = ByteBuffer.Wrap(_ua_)).readUnknownIndex() : Long.MAX_VALUE;
        int _i_ = 0;
        {
            long _x_ = getId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getTemplateId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getCount();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            var _x_ = _attributes.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BEAN);
                if (_x_ instanceof java.util.RandomAccess) {
                    for (int _j_ = 0; _j_ < _n_; _j_++) {
                        var _v_ = _x_.get(_j_);
                        _v_.encode(_o_);
                    }
                } else {
                    for (var _v_ : _x_) {
                        _v_.encode(_o_);
                    }
                }
            }
        }
        _o_.writeAllUnknownFields(_i_, _ui_, _u_);
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        ByteBuffer _u_ = null;
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            setId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setId(0);
        if (_i_ == 2) {
            setTemplateId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTemplateId(0);
        if (_i_ == 3) {
            setCount(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setCount(0);
        if (_i_ == 4) {
            var _x_ = _attributes;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new codecbench.zeze.BAttribute(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _attributes.clear();
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BItem))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BItem)_o_;
        if (getId() != _b_.getId())
            return false;
        if (getTemplateId() != _b_.getTemplateId())
            return false;
        if (getCount() != _b_.getCount())
            return false;
        if (!_attributes.equals(_b_._attributes))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _attributes.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _attributes.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getId() < 0)
            return true;
        if (getTemplateId() < 0)
            return true;
        if (getCount() < 0)
            return true;
        for (var _v_ : _attributes) {
            if (_v_.negativeCheck())
                return true;
        }
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _id = _o_.ReadLong(_t_); return true;
        case 2: _templateId = _o_.ReadInt(_t_); return true;
        case 3: _count = _o_.ReadInt(_t_); return true;
        case 4: _attributes.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        setId(_r_.getLong(_pn_ + "id"));
        setTemplateId(_r_.getInt(_pn_ + "templateId"));
        setCount(_r_.getInt(_pn_ + "count"));
        Zeze.Serialize.Helper.decodeJsonList(_attributes, codecbench.zeze.BAttribute.class, _r_.getString(_pn_ + "attributes"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        _s_.appendLong(_pn_ + "id", getId());
        _s_.appendInt(_pn_ + "templateId", getTemplateId());
        _s_.appendInt(_pn_ + "count", getCount());
        _s_.appendString(_pn_ + "attributes", Zeze.Serialize.Helper.encodeJson(_attributes));
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "id", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "templateId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "count", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "attributes", "list", "", "codecbench.zeze.BAttribute"));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 6775335958846869096L;

    private long _id;
    private int _templateId;
    private int _count;
    private java.util.ArrayList<codecbench.zeze.BAttribute.Data> _attributes;

    public long getId() {
        return _id;
    }

    public void setId(long _v_) {
        _id = _v_;
    }

    public int getTemplateId() {
        return _templateId;
    }

    public void setTemplateId(int _v_) {
        _templateId = _v_;
    }

    public int getCount() {
        return _count;
    }

    public void setCount(int _v_) {
        _count = _v_;
    }

    public java.util.ArrayList<codecbench.zeze.BAttribute.Data> getAttributes() {
        return _attributes;
    }

    public void setAttributes(java.util.ArrayList<codecbench.zeze.BAttribute.Data> _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _attributes = _v_;
    }

    @SuppressWarnings("deprecation")
    public Data() {
        _attributes = new java.util.ArrayList<>();
    }

    @SuppressWarnings("deprecation")
    public Data(long _id_, int _templateId_, int _count_, java.util.@Nullable ArrayList<codecbench.zeze.BAttribute.Data> _attributes_) {
        _id = _id_;
        _templateId = _templateId_;
        _count = _count_;
        if (_attributes_ == null)
            _attributes_ = new java.util.ArrayList<>();
        _attributes = _attributes_;
    }

    @Override
    public void reset() {
        _id = 0;
        _templateId = 0;
        _count = 0;
        _attributes.clear();
    }

    @Override
    public codecbench.zeze.BItem toBean() {
        var _b_ = new codecbench.zeze.BItem();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BItem)_o_);
    }

    public void assign(BItem _o_) {
        _id = _o_.getId();
        _templateId = _o_.getTemplateId();
        _count = _o_.getCount();
        _attributes.clear();
        for (var _e_ : _o_._attributes) {
            var _v_ = new codecbench.zeze.BAttribute.Data();
            _v_.assign(_e_);
            _attributes.add(_v_);
        }
    }

    public void assign(BItem.Data _o_) {
        _id = _o_._id;
        _templateId = _o_._templateId;
        _count = _o_._count;
        _attributes.clear();
        for (var _e_ : _o_._attributes)
            _attributes.add(_e_.copy());
    }

    @Override
    public BItem.Data copy() {
        var _c_ = new BItem.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BItem.Data _a_, BItem.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BItem.Data clone() {
        return (BItem.Data)super.clone();
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    @Override
    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        var _i2_ = Zeze.Util.Str.indent(_l_ + 8);
        _s_.append("codecbench.zeze.BItem: {\n");
        _s_.append(_i1_).append("id=").append(_id).append(",\n");
        _s_.append(_i1_).append("templateId=").append(_templateId).append(",\n");
        _s_.append(_i1_).append("count=").append(_count).append(",\n");
        _s_.append(_i1_).append("attributes=[");
        if (!_attributes.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _attributes) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_attributes.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("]\n");
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_.get();
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_.record(_s_);
    }

    @Override
    public void encode(ByteBuffer _o_) {
        int _i_ = 0;
        {
            long _x_ = _id;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = _templateId;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = _count;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            var _x_ = _attributes;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BEAN);
                for (int _j_ = 0, _c_ = _x_.size(); _j_ < _c_; _j_++) {
                    var _v_ = _x_.get(_j_);
                    _v_.encode(_o_);
                    _n_--;
                }
                if (_n_ != 0)
                    throw new java.util.ConcurrentModificationException(String.valueOf(_n_));
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _id = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _id = 0;
        if (_i_ == 2) {
            _templateId = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _templateId = 0;
        if (_i_ == 3) {
            _count = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _count = 0;
        if (_i_ == 4) {
            var _x_ = _attributes;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new codecbench.zeze.BAttribute.Data(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _attributes.clear();
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BItem.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BItem.Data)_o_;
        if (_id != _b_._id)
            return false;
        if (_templateId != _b_._templateId)
            return false;
        if (_count != _b_._count)
            return false;
        if (!_attributes.equals(_b_._attributes))
            return false;
        return true;
    }
}
}
