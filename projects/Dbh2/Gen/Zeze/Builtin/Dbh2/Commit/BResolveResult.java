// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Commit;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BResolveResult extends Zeze.Transaction.Bean implements BResolveResultReadOnly {
    public static final long TYPEID = -4647643652487453730L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BResolveResult.class, TYPEID, BResolveResult::new).data(Data.class, Data::new)
            .field(1, "Decision", "int")
            .build();

    private int _Decision;

    private static final java.lang.invoke.VarHandle vh_Decision;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_Decision = _l_.findVarHandle(BResolveResult.class, "_Decision", int.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getDecision() {
        if (!isManaged())
            return _Decision;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Decision;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _Decision;
    }

    public void setDecision(int _v_) {
        if (!isManaged()) {
            _Decision = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_Decision, _v_));
    }

    public BResolveResult() {
    }

    public BResolveResult(int _Decision_) {
        _Decision = _Decision_;
    }

    @Override
    public void reset() {
        setDecision(0);
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.Commit.BResolveResult.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.Commit.BResolveResult.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.Commit.BResolveResult.Data)_o_);
    }

    public void assign(BResolveResult.Data _o_) {
        setDecision(_o_._Decision);
        _unknown_ = null;
    }

    public void assign(BResolveResult _o_) {
        if (_o_ == this)
            return;
        setDecision(_o_.getDecision());
        _unknown_ = _o_._unknown_;
    }

    public BResolveResult copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BResolveResult copy() {
        var _c_ = new BResolveResult();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BResolveResult _a_, BResolveResult _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.Commit.BResolveResult: {\n");
        _s_.append(_i1_).append("Decision=").append(getDecision()).append('\n');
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
            int _x_ = getDecision();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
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
            setDecision(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDecision(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BResolveResult))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BResolveResult)_o_;
        if (getDecision() != _b_.getDecision())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getDecision() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Decision = _o_.ReadInt(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setDecision(_r_.getInt(_pn_ + "Decision"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "Decision", getDecision());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Decision", "int", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = -4647643652487453730L;

    private int _Decision;

    public int getDecision() {
        return _Decision;
    }

    public void setDecision(int _v_) {
        _Decision = _v_;
    }

    public Data() {
    }

    public Data(int _Decision_) {
        _Decision = _Decision_;
    }

    @Override
    public void reset() {
        _Decision = 0;
    }

    @Override
    public Zeze.Builtin.Dbh2.Commit.BResolveResult toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.Commit.BResolveResult();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BResolveResult)_o_);
    }

    public void assign(BResolveResult _o_) {
        _Decision = _o_.getDecision();
    }

    public void assign(BResolveResult.Data _o_) {
        if (_o_ == this)
            return;
        _Decision = _o_._Decision;
    }

    @Override
    public BResolveResult.Data copy() {
        var _c_ = new BResolveResult.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BResolveResult.Data _a_, BResolveResult.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BResolveResult.Data clone() {
        return (BResolveResult.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.Commit.BResolveResult: {\n");
        _s_.append(_i1_).append("Decision=").append(_Decision).append('\n');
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
            int _x_ = _Decision;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _Decision = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Decision = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BResolveResult.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BResolveResult.Data)_o_;
        if (_Decision != _b_._Decision)
            return false;
        return true;
    }
}
}
