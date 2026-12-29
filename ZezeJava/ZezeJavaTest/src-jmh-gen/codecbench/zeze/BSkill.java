// auto-generated @formatter:off
package codecbench.zeze;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BSkill extends Zeze.Transaction.Bean implements BSkillReadOnly {
    public static final long TYPEID = 1982810323346352788L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BSkill.class, TYPEID, BSkill::new).data(Data.class, Data::new)
            .field(1, "id", "int")
            .field(2, "level", "int")
            .field(3, "cooldownEnd", "long")
            .build();

    private int _id;
    private int _level;
    private long _cooldownEnd;

    private static final java.lang.invoke.VarHandle vh_id;
    private static final java.lang.invoke.VarHandle vh_level;
    private static final java.lang.invoke.VarHandle vh_cooldownEnd;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_id = _l_.findVarHandle(BSkill.class, "_id", int.class);
            vh_level = _l_.findVarHandle(BSkill.class, "_level", int.class);
            vh_cooldownEnd = _l_.findVarHandle(BSkill.class, "_cooldownEnd", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getId() {
        if (!isManaged())
            return _id;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _id;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _id;
    }

    public void setId(int _v_) {
        if (!isManaged()) {
            _id = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_id, _v_));
    }

    @Override
    public int getLevel() {
        if (!isManaged())
            return _level;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _level;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _level;
    }

    public void setLevel(int _v_) {
        if (!isManaged()) {
            _level = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_level, _v_));
    }

    @Override
    public long getCooldownEnd() {
        if (!isManaged())
            return _cooldownEnd;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _cooldownEnd;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _cooldownEnd;
    }

    public void setCooldownEnd(long _v_) {
        if (!isManaged()) {
            _cooldownEnd = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 3, vh_cooldownEnd, _v_));
    }

    public BSkill() {
    }

    public BSkill(int _id_, int _level_, long _cooldownEnd_) {
        _id = _id_;
        _level = _level_;
        _cooldownEnd = _cooldownEnd_;
    }

    @Override
    public void reset() {
        setId(0);
        setLevel(0);
        setCooldownEnd(0);
        _unknown_ = null;
    }

    @Override
    public codecbench.zeze.BSkill.Data toData() {
        var _d_ = new codecbench.zeze.BSkill.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((codecbench.zeze.BSkill.Data)_o_);
    }

    public void assign(BSkill.Data _o_) {
        setId(_o_._id);
        setLevel(_o_._level);
        setCooldownEnd(_o_._cooldownEnd);
        _unknown_ = null;
    }

    public void assign(BSkill _o_) {
        if (_o_ == this)
            return;
        setId(_o_.getId());
        setLevel(_o_.getLevel());
        setCooldownEnd(_o_.getCooldownEnd());
        _unknown_ = _o_._unknown_;
    }

    public BSkill copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BSkill copy() {
        var _c_ = new BSkill();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BSkill _a_, BSkill _b_) {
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
        _s_.append("codecbench.zeze.BSkill: {\n");
        _s_.append(_i1_).append("id=").append(getId()).append(",\n");
        _s_.append(_i1_).append("level=").append(getLevel()).append(",\n");
        _s_.append(_i1_).append("cooldownEnd=").append(getCooldownEnd()).append('\n');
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
            int _x_ = getId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getLevel();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getCooldownEnd();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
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
            setId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setId(0);
        if (_i_ == 2) {
            setLevel(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setLevel(0);
        if (_i_ == 3) {
            setCooldownEnd(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setCooldownEnd(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BSkill))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BSkill)_o_;
        if (getId() != _b_.getId())
            return false;
        if (getLevel() != _b_.getLevel())
            return false;
        if (getCooldownEnd() != _b_.getCooldownEnd())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getId() < 0)
            return true;
        if (getLevel() < 0)
            return true;
        if (getCooldownEnd() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _id = _o_.ReadInt(_t_); return true;
        case 2: _level = _o_.ReadInt(_t_); return true;
        case 3: _cooldownEnd = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setId(_r_.getInt(_pn_ + "id"));
        setLevel(_r_.getInt(_pn_ + "level"));
        setCooldownEnd(_r_.getLong(_pn_ + "cooldownEnd"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "id", getId());
        _s_.appendInt(_pn_ + "level", getLevel());
        _s_.appendLong(_pn_ + "cooldownEnd", getCooldownEnd());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "id", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "level", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "cooldownEnd", "long", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 1982810323346352788L;

    private int _id;
    private int _level;
    private long _cooldownEnd;

    public int getId() {
        return _id;
    }

    public void setId(int _v_) {
        _id = _v_;
    }

    public int getLevel() {
        return _level;
    }

    public void setLevel(int _v_) {
        _level = _v_;
    }

    public long getCooldownEnd() {
        return _cooldownEnd;
    }

    public void setCooldownEnd(long _v_) {
        _cooldownEnd = _v_;
    }

    public Data() {
    }

    public Data(int _id_, int _level_, long _cooldownEnd_) {
        _id = _id_;
        _level = _level_;
        _cooldownEnd = _cooldownEnd_;
    }

    @Override
    public void reset() {
        _id = 0;
        _level = 0;
        _cooldownEnd = 0;
    }

    @Override
    public codecbench.zeze.BSkill toBean() {
        var _b_ = new codecbench.zeze.BSkill();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BSkill)_o_);
    }

    public void assign(BSkill _o_) {
        _id = _o_.getId();
        _level = _o_.getLevel();
        _cooldownEnd = _o_.getCooldownEnd();
    }

    public void assign(BSkill.Data _o_) {
        if (_o_ == this)
            return;
        _id = _o_._id;
        _level = _o_._level;
        _cooldownEnd = _o_._cooldownEnd;
    }

    @Override
    public BSkill.Data copy() {
        var _c_ = new BSkill.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BSkill.Data _a_, BSkill.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BSkill.Data clone() {
        return (BSkill.Data)super.clone();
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
        _s_.append("codecbench.zeze.BSkill: {\n");
        _s_.append(_i1_).append("id=").append(_id).append(",\n");
        _s_.append(_i1_).append("level=").append(_level).append(",\n");
        _s_.append(_i1_).append("cooldownEnd=").append(_cooldownEnd).append('\n');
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
            int _x_ = _id;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = _level;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = _cooldownEnd;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _id = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _id = 0;
        if (_i_ == 2) {
            _level = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _level = 0;
        if (_i_ == 3) {
            _cooldownEnd = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _cooldownEnd = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BSkill.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BSkill.Data)_o_;
        if (_id != _b_._id)
            return false;
        if (_level != _b_._level)
            return false;
        if (_cooldownEnd != _b_._cooldownEnd)
            return false;
        return true;
    }
}
}
