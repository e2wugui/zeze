// auto-generated @formatter:off
package ClientGame.Login;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BAccount extends Zeze.Transaction.Bean implements BAccountReadOnly {
    public static final long TYPEID = -3313986381974074771L;

    private final Zeze.Transaction.Collections.PSet1<Long> _Roles;
    private static final Zeze.Transaction.Collections.Set1Meta<Long> meta1_Roles
            = Zeze.Transaction.Collections.Set1Meta.get(Long.class);

    private long _LastLoginRoleId;

    private static final java.lang.invoke.VarHandle vh_LastLoginRoleId;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_LastLoginRoleId = _l_.findVarHandle(BAccount.class, "_LastLoginRoleId", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    public Zeze.Transaction.Collections.PSet1<Long> getRoles() {
        return _Roles;
    }

    @Override
    public Zeze.Transaction.Collections.PSet1ReadOnly<Long> getRolesReadOnly() {
        return new Zeze.Transaction.Collections.PSet1ReadOnly<>(_Roles);
    }

    @Override
    public long getLastLoginRoleId() {
        if (!isManaged())
            return _LastLoginRoleId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _LastLoginRoleId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _LastLoginRoleId;
    }

    public void setLastLoginRoleId(long _v_) {
        if (!isManaged()) {
            _LastLoginRoleId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 2, vh_LastLoginRoleId, _v_));
    }

    @SuppressWarnings("deprecation")
    public BAccount() {
        _Roles = new Zeze.Transaction.Collections.PSet1<>(meta1_Roles);
        _Roles.variableId(1);
    }

    @SuppressWarnings("deprecation")
    public BAccount(long _LastLoginRoleId_) {
        _Roles = new Zeze.Transaction.Collections.PSet1<>(meta1_Roles);
        _Roles.variableId(1);
        _LastLoginRoleId = _LastLoginRoleId_;
    }

    @Override
    public void reset() {
        _Roles.clear();
        setLastLoginRoleId(0);
        _unknown_ = null;
    }

    public void assign(BAccount _o_) {
        _Roles.assign(_o_._Roles);
        setLastLoginRoleId(_o_.getLastLoginRoleId());
        _unknown_ = _o_._unknown_;
    }

    public BAccount copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BAccount copy() {
        var _c_ = new BAccount();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BAccount _a_, BAccount _b_) {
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
        _s_.append("ClientGame.Login.BAccount: {\n");
        _s_.append(_i1_).append("Roles={");
        if (!_Roles.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _Roles) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Roles.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("LastLoginRoleId=").append(getLastLoginRoleId()).append('\n');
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
            var _x_ = _Roles;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.LIST);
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
            long _x_ = getLastLoginRoleId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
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
            var _x_ = _Roles;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadLong(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Roles.clear();
        if (_i_ == 2) {
            setLastLoginRoleId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setLastLoginRoleId(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BAccount))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BAccount)_o_;
        if (!_Roles.equals(_b_._Roles))
            return false;
        if (getLastLoginRoleId() != _b_.getLastLoginRoleId())
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Roles.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Roles.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        for (var _v_ : _Roles) {
            if (_v_ < 0)
                return true;
        }
        if (getLastLoginRoleId() < 0)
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
                case 1: _Roles.followerApply(_v_); break;
                case 2: _LastLoginRoleId = _v_.longValue(); break;
            }
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        Zeze.Serialize.Helper.decodeJsonSet(_Roles, Long.class, _r_.getString(_pn_ + "Roles"));
        setLastLoginRoleId(_r_.getLong(_pn_ + "LastLoginRoleId"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        _s_.appendString(_pn_ + "Roles", Zeze.Serialize.Helper.encodeJson(_Roles));
        _s_.appendLong(_pn_ + "LastLoginRoleId", getLastLoginRoleId());
    }

    public static void registerLogs(Zeze.Transaction.LogRegistration _r_) {
        if (!_r_.enter(BAccount.class))
            return;
        _r_.register(meta1_Roles);
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Roles", "set", "", "long"));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "LastLoginRoleId", "long", "", ""));
        return _v_;
    }
}
