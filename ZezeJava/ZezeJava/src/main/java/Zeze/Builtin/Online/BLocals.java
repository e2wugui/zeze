// auto-generated @formatter:off
package Zeze.Builtin.Online;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BLocals extends Zeze.Transaction.Bean implements BLocalsReadOnly {
    public static final long TYPEID = -3801167864121993305L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BLocals.class, TYPEID, BLocals::new)
            .map(1, "Logins", "string", BLocal.class)
            .map(2, "LogoutDeadlines", "string", "long")
            .build();

    private final Zeze.Transaction.Collections.PMap2<String, Zeze.Builtin.Online.BLocal> _Logins; // key is ClientId
    private static final Zeze.Transaction.Collections.Map2Meta<String, Zeze.Builtin.Online.BLocal> meta2_Logins
            = Zeze.Transaction.Collections.Map2Meta.get(String.class, Zeze.Builtin.Online.BLocal.class);

    private final Zeze.Transaction.Collections.PMap1<String, Long> _LogoutDeadlines; // 本地登录代际首次断链的登出截止时间，键为 ClientId
    private static final Zeze.Transaction.Collections.Map1Meta<String, Long> meta2_LogoutDeadlines
            = Zeze.Transaction.Collections.Map1Meta.get(String.class, Long.class);

    public Zeze.Transaction.Collections.PMap2<String, Zeze.Builtin.Online.BLocal> getLogins() {
        return _Logins;
    }

    @Override
    public Zeze.Transaction.Collections.PMap2ReadOnly<String, Zeze.Builtin.Online.BLocal, Zeze.Builtin.Online.BLocalReadOnly> getLoginsReadOnly() {
        return new Zeze.Transaction.Collections.PMap2ReadOnly<>(_Logins);
    }

    public Zeze.Transaction.Collections.PMap1<String, Long> getLogoutDeadlines() {
        return _LogoutDeadlines;
    }

    @Override
    public Zeze.Transaction.Collections.PMap1ReadOnly<String, Long> getLogoutDeadlinesReadOnly() {
        return new Zeze.Transaction.Collections.PMap1ReadOnly<>(_LogoutDeadlines);
    }

    public BLocals() {
        _Logins = new Zeze.Transaction.Collections.PMap2<>(1, meta2_Logins);
        _LogoutDeadlines = new Zeze.Transaction.Collections.PMap1<>(2, meta2_LogoutDeadlines);
    }

    @Override
    public void reset() {
        _Logins.clear();
        _LogoutDeadlines.clear();
        _unknown_ = null;
    }

    public void assign(BLocals _o_) {
        if (_o_ == this)
            return;
        _Logins.assign(_o_._Logins);
        _LogoutDeadlines.assign(_o_._LogoutDeadlines);
        _unknown_ = _o_._unknown_;
    }

    public BLocals copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BLocals copy() {
        var _c_ = new BLocals();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BLocals _a_, BLocals _b_) {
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
        _s_.append("Zeze.Builtin.Online.BLocals: {\n");
        _s_.append(_i1_).append("Logins={");
        if (!_Logins.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _Logins.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Logins.size()).append("]\n");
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
        _s_.append(_i1_).append("LogoutDeadlines={");
        if (!_LogoutDeadlines.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _LogoutDeadlines.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_LogoutDeadlines.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Key=").append(_e_.getKey()).append(",\n");
                _s_.append(_i2_).append("Value=").append(_e_.getValue()).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("}\n");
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
            var _x_ = _Logins.getMap();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.BYTES, ByteBuffer.BEAN);
                _x_.forEach((_k_, _v_) -> {
                    _o_.WriteString(_k_);
                    _v_.encode(_o_);
                });
            }
        }
        {
            var _x_ = _LogoutDeadlines.getMap();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.BYTES, ByteBuffer.INTEGER);
                _x_.forEach((_k_, _v_) -> {
                    _o_.WriteString(_k_);
                    _o_.WriteLong(_v_);
                });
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
            var _x_ = _Logins;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadString(_s_);
                    var _v_ = _o_.ReadBean(new Zeze.Builtin.Online.BLocal(), _t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Logins.clear();
        if (_i_ == 2) {
            var _x_ = _LogoutDeadlines;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadString(_s_);
                    var _v_ = _o_.ReadLong(_t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _LogoutDeadlines.clear();
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BLocals))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BLocals)_o_;
        if (!_Logins.equals(_b_._Logins))
            return false;
        if (!_LogoutDeadlines.equals(_b_._LogoutDeadlines))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Logins.initRootInfo(_r_, this);
        _LogoutDeadlines.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Logins.initRootInfoWithRedo(_r_, this);
        _LogoutDeadlines.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        for (var _v_ : _Logins.values()) {
            if (_v_.negativeCheck())
                return true;
        }
        for (var _v_ : _LogoutDeadlines.values()) {
            if (_v_ < 0)
                return true;
        }
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Logins.applyDelta(_t_, _o_); return true;
        case 2: _LogoutDeadlines.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        Zeze.Serialize.Helper.decodeJsonMap(this, "Logins", _Logins, _r_.getString(_pn_ + "Logins"));
        Zeze.Serialize.Helper.decodeJsonMap(this, "LogoutDeadlines", _LogoutDeadlines, _r_.getString(_pn_ + "LogoutDeadlines"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "Logins", Zeze.Serialize.Helper.encodeJson(_Logins));
        _s_.appendString(_pn_ + "LogoutDeadlines", Zeze.Serialize.Helper.encodeJson(_LogoutDeadlines));
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Logins", "map", "string", "Zeze.Builtin.Online.BLocal"));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "LogoutDeadlines", "map", "string", "long"));
        return _v_;
    }
}
