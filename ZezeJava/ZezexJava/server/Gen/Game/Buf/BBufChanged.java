// auto-generated @formatter:off
package Game.Buf;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BBufChanged extends Zeze.Transaction.Bean implements BBufChangedReadOnly {
    public static final long TYPEID = 8288333028989651451L;

    public static final int ChangeTagNormalChanged = 0; // 普通增量修改。
    public static final int ChangeTagRecordIsRemoved = 1; // 整个记录删除了。
    public static final int ChangeTagRecordChanged = 2; // 整个记录发生了变更，需要先清除本地数据，再替换进去。

    private final Zeze.Transaction.Collections.PMap2<Integer, Game.Buf.BBuf> _Replace; // key is bufId
    private static final Zeze.Transaction.Collections.Map2Meta<Integer, Game.Buf.BBuf> meta2_Replace
            = Zeze.Transaction.Collections.Map2Meta.get(Integer.class, Game.Buf.BBuf.class);

    private final Zeze.Transaction.Collections.PSet1<Integer> _Remove; // key is bufId
    private static final Zeze.Transaction.Collections.Set1Meta<Integer> meta1_Remove
            = Zeze.Transaction.Collections.Set1Meta.get(Integer.class);

    private int _ChangeTag;

    private static final java.lang.invoke.VarHandle vh_ChangeTag;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_ChangeTag = _l_.findVarHandle(BBufChanged.class, "_ChangeTag", int.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    public Zeze.Transaction.Collections.PMap2<Integer, Game.Buf.BBuf> getReplace() {
        return _Replace;
    }

    @Override
    public Zeze.Transaction.Collections.PMap2ReadOnly<Integer, Game.Buf.BBuf, Game.Buf.BBufReadOnly> getReplaceReadOnly() {
        return new Zeze.Transaction.Collections.PMap2ReadOnly<>(_Replace);
    }

    public Zeze.Transaction.Collections.PSet1<Integer> getRemove() {
        return _Remove;
    }

    @Override
    public Zeze.Transaction.Collections.PSet1ReadOnly<Integer> getRemoveReadOnly() {
        return new Zeze.Transaction.Collections.PSet1ReadOnly<>(_Remove);
    }

    @Override
    public int getChangeTag() {
        if (!isManaged())
            return _ChangeTag;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ChangeTag;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _ChangeTag;
    }

    public void setChangeTag(int _v_) {
        if (!isManaged()) {
            _ChangeTag = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_ChangeTag, _v_));
    }

    @SuppressWarnings("deprecation")
    public BBufChanged() {
        _Replace = new Zeze.Transaction.Collections.PMap2<>(meta2_Replace);
        _Replace.variableId(1);
        _Remove = new Zeze.Transaction.Collections.PSet1<>(meta1_Remove);
        _Remove.variableId(2);
    }

    @SuppressWarnings("deprecation")
    public BBufChanged(int _ChangeTag_) {
        _Replace = new Zeze.Transaction.Collections.PMap2<>(meta2_Replace);
        _Replace.variableId(1);
        _Remove = new Zeze.Transaction.Collections.PSet1<>(meta1_Remove);
        _Remove.variableId(2);
        _ChangeTag = _ChangeTag_;
    }

    @Override
    public void reset() {
        _Replace.clear();
        _Remove.clear();
        setChangeTag(0);
        _unknown_ = null;
    }

    public void assign(BBufChanged _o_) {
        _Replace.clear();
        for (var _e_ : _o_._Replace.entrySet())
            _Replace.put(_e_.getKey(), _e_.getValue().copy());
        _Remove.assign(_o_._Remove);
        setChangeTag(_o_.getChangeTag());
        _unknown_ = _o_._unknown_;
    }

    public BBufChanged copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BBufChanged copy() {
        var _c_ = new BBufChanged();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BBufChanged _a_, BBufChanged _b_) {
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
        _s_.append("Game.Buf.BBufChanged: {\n");
        _s_.append(_i1_).append("Replace={");
        if (!_Replace.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _Replace.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Replace.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Key=").append(_e_.getKey()).append(",\n");
                _s_.append(_i2_).append("Value=");
                _e_.getValue().buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("Remove={");
        if (!_Remove.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _Remove) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Remove.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("ChangeTag=").append(getChangeTag()).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    private static int _PRE_ALLOC_SIZE_ = 16;

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_;
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_ = _s_;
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
            var _x_ = _Replace;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.INTEGER, ByteBuffer.BEAN);
                for (var _e_ : _x_.entrySet()) {
                    _o_.WriteLong(_e_.getKey());
                    _e_.getValue().encode(_o_);
                    _n_--;
                }
                if (_n_ != 0)
                    throw new java.util.ConcurrentModificationException(String.valueOf(_n_));
            }
        }
        {
            var _x_ = _Remove;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.INTEGER);
                for (var _v_ : _x_) {
                    _o_.WriteLong(_v_);
                    _n_--;
                }
                if (_n_ != 0)
                    throw new java.util.ConcurrentModificationException(String.valueOf(_n_));
            }
        }
        {
            int _x_ = getChangeTag();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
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
            var _x_ = _Replace;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadInt(_s_);
                    var _v_ = _o_.ReadBean(new Game.Buf.BBuf(), _t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Replace.clear();
        if (_i_ == 2) {
            var _x_ = _Remove;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadInt(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Remove.clear();
        if (_i_ == 3) {
            setChangeTag(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setChangeTag(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BBufChanged))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BBufChanged)_o_;
        if (!_Replace.equals(_b_._Replace))
            return false;
        if (!_Remove.equals(_b_._Remove))
            return false;
        if (getChangeTag() != _b_.getChangeTag())
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Replace.initRootInfo(_r_, this);
        _Remove.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Replace.initRootInfoWithRedo(_r_, this);
        _Remove.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        for (var _v_ : _Replace.values()) {
            if (_v_.negativeCheck())
                return true;
        }
        for (var _v_ : _Remove) {
            if (_v_ < 0)
                return true;
        }
        if (getChangeTag() < 0)
            return true;
        return false;
    }

    @SuppressWarnings("unchecked")
    @Override
    public void followerApply(Zeze.Transaction.Log _l_) {
        var _vs_ = ((Zeze.Transaction.Collections.LogBean)_l_).getVariables();
        if (_vs_ == null)
            return;
        for (var _i_ = _vs_.iterator(); _i_.moveToNext(); ) {
            var _v_ = _i_.value();
            switch (_v_.getVariableId()) {
                case 1: _Replace.followerApply(_v_); break;
                case 2: _Remove.followerApply(_v_); break;
                case 3: _ChangeTag = _v_.intValue(); break;
            }
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        Zeze.Serialize.Helper.decodeJsonMap(this, "Replace", _Replace, _r_.getString(_pn_ + "Replace"));
        Zeze.Serialize.Helper.decodeJsonSet(_Remove, Integer.class, _r_.getString(_pn_ + "Remove"));
        setChangeTag(_r_.getInt(_pn_ + "ChangeTag"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        _s_.appendString(_pn_ + "Replace", Zeze.Serialize.Helper.encodeJson(_Replace));
        _s_.appendString(_pn_ + "Remove", Zeze.Serialize.Helper.encodeJson(_Remove));
        _s_.appendInt(_pn_ + "ChangeTag", getChangeTag());
    }

    public static void registerLogs(Zeze.Transaction.LogRegistration _r_) {
        if (!_r_.enter(BBufChanged.class))
            return;
        _r_.register(meta2_Replace);
        _r_.register(meta1_Remove);
        Game.Buf.BBuf.registerLogs(_r_);
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Replace", "map", "int", "Game.Buf.BBuf"));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Remove", "set", "", "int"));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "ChangeTag", "int", "", ""));
        return _v_;
    }
}
