// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BMigrationStatus extends Zeze.Transaction.Bean implements BMigrationStatusReadOnly {
    public static final long TYPEID = 3399860243943570338L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BMigrationStatus.class, TYPEID, BMigrationStatus::new).data(Data.class, Data::new)
            .field(1, "Status", "int")
            .field(2, "Plan", BMigrationPlan.class)
            .build();

    private int _Status;
    private final Zeze.Transaction.Collections.CollOne<Zeze.Builtin.Dbh2.Master.BMigrationPlan> _Plan;

    private static final java.lang.invoke.VarHandle vh_Status;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_Status = _l_.findVarHandle(BMigrationStatus.class, "_Status", int.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getStatus() {
        if (!isManaged())
            return _Status;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Status;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _Status;
    }

    public void setStatus(int _v_) {
        if (!isManaged()) {
            _Status = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_Status, _v_));
    }

    public Zeze.Builtin.Dbh2.Master.BMigrationPlan getPlan() {
        return _Plan.getValue();
    }

    public void setPlan(Zeze.Builtin.Dbh2.Master.BMigrationPlan _v_) {
        _Plan.setValue(_v_);
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BMigrationPlanReadOnly getPlanReadOnly() {
        return _Plan.getValue();
    }

    public BMigrationStatus() {
        _Plan = new Zeze.Transaction.Collections.CollOne<>(2, new Zeze.Builtin.Dbh2.Master.BMigrationPlan(), Zeze.Builtin.Dbh2.Master.BMigrationPlan::new);
    }

    public BMigrationStatus(int _Status_) {
        _Status = _Status_;
        _Plan = new Zeze.Transaction.Collections.CollOne<>(2, new Zeze.Builtin.Dbh2.Master.BMigrationPlan(), Zeze.Builtin.Dbh2.Master.BMigrationPlan::new);
    }

    @Override
    public void reset() {
        setStatus(0);
        _Plan.reset();
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BMigrationStatus.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.Master.BMigrationStatus.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.Master.BMigrationStatus.Data)_o_);
    }

    public void assign(BMigrationStatus.Data _o_) {
        setStatus(_o_._Status);
        var _d__Plan = new Zeze.Builtin.Dbh2.Master.BMigrationPlan();
        _d__Plan.assign(_o_._Plan);
        _Plan.setValue(_d__Plan);
        _unknown_ = null;
    }

    public void assign(BMigrationStatus _o_) {
        if (_o_ == this)
            return;
        setStatus(_o_.getStatus());
        _Plan.assign(_o_._Plan);
        _unknown_ = _o_._unknown_;
    }

    private BMigrationStatus(BMigrationStatus _o_) {
        setStatus(_o_.getStatus());
        _Plan = new Zeze.Transaction.Collections.CollOne<>(2, _o_._Plan.getValue().copy(), Zeze.Builtin.Dbh2.Master.BMigrationPlan::new);
        _unknown_ = _o_._unknown_;
    }

    public BMigrationStatus copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BMigrationStatus copy() {
        return new BMigrationStatus(this);
    }

    public static void swap(BMigrationStatus _a_, BMigrationStatus _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.Master.BMigrationStatus: {\n");
        _s_.append(_i1_).append("Status=").append(getStatus()).append(",\n");
        _s_.append(_i1_).append("Plan=");
        _Plan.buildString(_s_, _l_ + 8);
        _s_.append('\n');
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
            int _x_ = getStatus();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _a_ = _o_.WriteIndex;
            int _j_ = _o_.WriteTag(_i_, 2, ByteBuffer.BEAN);
            int _b_ = _o_.WriteIndex;
            _Plan.encode(_o_);
            if (_b_ + 1 == _o_.WriteIndex)
                _o_.WriteIndex = _a_;
            else
                _i_ = _j_;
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
            setStatus(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setStatus(0);
        if (_i_ == 2) {
            _o_.ReadBean(_Plan, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            ByteBuffer.decodeEmptyBean(getPlan());
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BMigrationStatus))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BMigrationStatus)_o_;
        if (getStatus() != _b_.getStatus())
            return false;
        if (!_Plan.equals(_b_._Plan))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Plan.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Plan.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getStatus() < 0)
            return true;
        if (_Plan.negativeCheck())
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Status = _o_.ReadInt(_t_); return true;
        case 2: _Plan.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setStatus(_r_.getInt(_pn_ + "Status"));
        _p_.add("Plan");
        _Plan.decodeResultSet(_p_, _r_);
        _p_.removeLast();
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "Status", getStatus());
        _p_.add("Plan");
        _Plan.encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Status", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Plan", "Zeze.Builtin.Dbh2.Master.BMigrationPlan", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 3399860243943570338L;

    private int _Status;
    private Zeze.Builtin.Dbh2.Master.BMigrationPlan.Data _Plan;

    public int getStatus() {
        return _Status;
    }

    public void setStatus(int _v_) {
        _Status = _v_;
    }

    public Zeze.Builtin.Dbh2.Master.BMigrationPlan.Data getPlan() {
        return _Plan;
    }

    public void setPlan(Zeze.Builtin.Dbh2.Master.BMigrationPlan.Data _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Plan = _v_;
    }

    public Data() {
        _Plan = new Zeze.Builtin.Dbh2.Master.BMigrationPlan.Data();
    }

    public Data(int _Status_, Zeze.Builtin.Dbh2.Master.BMigrationPlan.@Nullable Data _Plan_) {
        _Status = _Status_;
        if (_Plan_ == null)
            _Plan_ = new Zeze.Builtin.Dbh2.Master.BMigrationPlan.Data();
        _Plan = _Plan_;
    }

    @Override
    public void reset() {
        _Status = 0;
        _Plan.reset();
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BMigrationStatus toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.Master.BMigrationStatus();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BMigrationStatus)_o_);
    }

    public void assign(BMigrationStatus _o_) {
        _Status = _o_.getStatus();
        _Plan.assign(_o_._Plan.getValue());
    }

    public void assign(BMigrationStatus.Data _o_) {
        if (_o_ == this)
            return;
        _Status = _o_._Status;
        _Plan.assign(_o_._Plan);
    }

    @Override
    public BMigrationStatus.Data copy() {
        var _c_ = new BMigrationStatus.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BMigrationStatus.Data _a_, BMigrationStatus.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BMigrationStatus.Data clone() {
        return (BMigrationStatus.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.Master.BMigrationStatus: {\n");
        _s_.append(_i1_).append("Status=").append(_Status).append(",\n");
        _s_.append(_i1_).append("Plan=");
        _Plan.buildString(_s_, _l_ + 8);
        _s_.append('\n');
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
            int _x_ = _Status;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _a_ = _o_.WriteIndex;
            int _j_ = _o_.WriteTag(_i_, 2, ByteBuffer.BEAN);
            int _b_ = _o_.WriteIndex;
            _Plan.encode(_o_);
            if (_b_ + 1 == _o_.WriteIndex)
                _o_.WriteIndex = _a_;
            else
                _i_ = _j_;
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _Status = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Status = 0;
        if (_i_ == 2) {
            _o_.ReadBean(_Plan, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            ByteBuffer.decodeEmptyBean(_Plan);
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BMigrationStatus.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BMigrationStatus.Data)_o_;
        if (_Status != _b_._Status)
            return false;
        if (!_Plan.equals(_b_._Plan))
            return false;
        return true;
    }
}
}
