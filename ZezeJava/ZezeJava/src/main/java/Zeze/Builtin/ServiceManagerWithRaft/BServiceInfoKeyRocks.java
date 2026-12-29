// auto-generated @formatter:off
package Zeze.Builtin.ServiceManagerWithRaft;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"MethodMayBeStatic", "ConstantConditions", "ConstantValue", "PatternVariableCanBeUsed", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "UnusedAssignment"})
public final class BServiceInfoKeyRocks implements Zeze.Transaction.BeanKey, Comparable<BServiceInfoKeyRocks> {
    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.key(BServiceInfoKeyRocks.class)
            .field(1, "ServiceName", "string")
            .field(2, "ServiceIdentity", "string")
            .build();

    private String _ServiceName;
    private String _ServiceIdentity;

    // for decode only
    public BServiceInfoKeyRocks() {
        _ServiceName = "";
        _ServiceIdentity = "";
    }

    public BServiceInfoKeyRocks(String _ServiceName_, String _ServiceIdentity_) {
        if (_ServiceName_ == null)
            throw new IllegalArgumentException();
        if (_ServiceName_.length() > 256)
            throw new IllegalArgumentException();
        this._ServiceName = _ServiceName_;
        if (_ServiceIdentity_ == null)
            throw new IllegalArgumentException();
        if (_ServiceIdentity_.length() > 256)
            throw new IllegalArgumentException();
        this._ServiceIdentity = _ServiceIdentity_;
    }

    public String getServiceName() {
        return _ServiceName;
    }

    public String getServiceIdentity() {
        return _ServiceIdentity;
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        _s_.append("Zeze.Builtin.ServiceManagerWithRaft.BServiceInfoKeyRocks: {\n");
        _s_.append(_i1_).append("ServiceName=").append(_ServiceName).append(",\n");
        _s_.append(_i1_).append("ServiceIdentity=").append(_ServiceIdentity).append('\n');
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

    @Override
    public void encode(ByteBuffer _o_) {
        int _i_ = 0;
        {
            String _x_ = _ServiceName;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = _ServiceIdentity;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    public static BServiceInfoKeyRocks readFrom(IByteBuffer _o_) {
        return new BServiceInfoKeyRocks(_o_);
    }

    private BServiceInfoKeyRocks(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _ServiceName = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ServiceName = "";
        if (_i_ == 2) {
            _ServiceIdentity = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ServiceIdentity = "";
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BServiceInfoKeyRocks))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BServiceInfoKeyRocks)_o_;
        if (!_ServiceName.equals(_b_._ServiceName))
            return false;
        if (!_ServiceIdentity.equals(_b_._ServiceIdentity))
            return false;
        return true;
    }

    @Override
    public int hashCode() {
        final int _p_ = 31;
        int _h_ = 0;
        _h_ = _h_ * _p_ + _ServiceName.hashCode();
        _h_ = _h_ * _p_ + _ServiceIdentity.hashCode();
        return _h_;
    }

    @Override
    public int compareTo(BServiceInfoKeyRocks _o_) {
        if (_o_ == this)
            return 0;
        if (_o_ != null) {
            int _c_;
            _c_ = _ServiceName.compareTo(_o_._ServiceName);
            if (_c_ != 0)
                return _c_;
            _c_ = _ServiceIdentity.compareTo(_o_._ServiceIdentity);
            if (_c_ != 0)
                return _c_;
            return _c_;
        }
        throw new NullPointerException("compareTo: another object is null");
    }

    public boolean negativeCheck() {
        return false;
    }

    public static BServiceInfoKeyRocks readFromResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        return new BServiceInfoKeyRocks(_p_, _r_);
    }

    private BServiceInfoKeyRocks(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _ServiceName = _r_.getString(_pn_ + "ServiceName");
        if (_ServiceName == null)
            _ServiceName = "";
        _ServiceIdentity = _r_.getString(_pn_ + "ServiceIdentity");
        if (_ServiceIdentity == null)
            _ServiceIdentity = "";
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "ServiceName", _ServiceName);
        _s_.appendString(_pn_ + "ServiceIdentity", _ServiceIdentity);
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var vars = new java.util.ArrayList<Zeze.Transaction.VariableMeta>();
        vars.add(new Zeze.Transaction.VariableMeta(1, "ServiceName", "string", "", ""));
        vars.add(new Zeze.Transaction.VariableMeta(2, "ServiceIdentity", "string", "", ""));
        return vars;
    }
}
