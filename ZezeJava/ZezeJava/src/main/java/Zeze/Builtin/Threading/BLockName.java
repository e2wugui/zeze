// auto-generated @formatter:off
package Zeze.Builtin.Threading;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"MethodMayBeStatic", "ConstantConditions", "ConstantValue", "PatternVariableCanBeUsed", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "UnusedAssignment"})
public final class BLockName implements Zeze.Transaction.BeanKey, Comparable<BLockName> {
    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.key(BLockName.class)
            .field(1, "GlobalThreadId", BGlobalThreadId.class)
            .field(2, "Name", "string")
            .build();

    private Zeze.Builtin.Threading.BGlobalThreadId _GlobalThreadId;
    private String _Name;

    // for decode only
    public BLockName() {
        _GlobalThreadId = new Zeze.Builtin.Threading.BGlobalThreadId();
        _Name = "";
    }

    public BLockName(Zeze.Builtin.Threading.BGlobalThreadId _GlobalThreadId_, String _Name_) {
        if (_GlobalThreadId_ == null)
            throw new IllegalArgumentException();
        this._GlobalThreadId = _GlobalThreadId_;
        if (_Name_ == null)
            throw new IllegalArgumentException();
        if (_Name_.length() > 256)
            throw new IllegalArgumentException();
        this._Name = _Name_;
    }

    public Zeze.Builtin.Threading.BGlobalThreadId getGlobalThreadId() {
        return _GlobalThreadId;
    }

    public String getName() {
        return _Name;
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        _s_.append("Zeze.Builtin.Threading.BLockName: {\n");
        _s_.append(_i1_).append("GlobalThreadId=");
        _GlobalThreadId.buildString(_s_, _l_ + 8);
        _s_.append(",\n");
        _s_.append(_i1_).append("Name=").append(_Name).append('\n');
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
            int _a_ = _o_.WriteIndex;
            int _j_ = _o_.WriteTag(_i_, 1, ByteBuffer.BEAN);
            int _b_ = _o_.WriteIndex;
            _GlobalThreadId.encode(_o_);
            if (_b_ + 1 == _o_.WriteIndex)
                _o_.WriteIndex = _a_;
            else
                _i_ = _j_;
        }
        {
            String _x_ = _Name;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    public static BLockName readFrom(IByteBuffer _o_) {
        return new BLockName(_o_);
    }

    private BLockName(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _GlobalThreadId = _o_.ReadBeanKey(_t_, Zeze.Builtin.Threading.BGlobalThreadId.class, Zeze.Builtin.Threading.BGlobalThreadId::readFrom, Zeze.Builtin.Threading.BGlobalThreadId::new);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _GlobalThreadId = ByteBuffer.readEmptyBean(Zeze.Builtin.Threading.BGlobalThreadId::readFrom);
        if (_i_ == 2) {
            _Name = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Name = "";
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BLockName))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BLockName)_o_;
        if (!_GlobalThreadId.equals(_b_._GlobalThreadId))
            return false;
        if (!_Name.equals(_b_._Name))
            return false;
        return true;
    }

    @Override
    public int hashCode() {
        final int _p_ = 31;
        int _h_ = 0;
        _h_ = _h_ * _p_ + _GlobalThreadId.hashCode();
        _h_ = _h_ * _p_ + _Name.hashCode();
        return _h_;
    }

    @Override
    public int compareTo(BLockName _o_) {
        if (_o_ == this)
            return 0;
        if (_o_ != null) {
            int _c_;
            _c_ = _GlobalThreadId.compareTo(_o_._GlobalThreadId);
            if (_c_ != 0)
                return _c_;
            _c_ = _Name.compareTo(_o_._Name);
            if (_c_ != 0)
                return _c_;
            return _c_;
        }
        throw new NullPointerException("compareTo: another object is null");
    }

    public boolean negativeCheck() {
        if (getGlobalThreadId().negativeCheck())
            return true;
        return false;
    }

    public static BLockName readFromResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        return new BLockName(_p_, _r_);
    }

    private BLockName(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        _p_.add("GlobalThreadId");
        try {
            _GlobalThreadId = Zeze.Builtin.Threading.BGlobalThreadId.readFromResultSet(_p_, _r_);
        } finally {
            _p_.removeLast();
        }
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _Name = _r_.getString(_pn_ + "Name");
        if (_Name == null)
            _Name = "";
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        _p_.add("GlobalThreadId");
        _GlobalThreadId.encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "Name", _Name);
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var vars = new java.util.ArrayList<Zeze.Transaction.VariableMeta>();
        vars.add(new Zeze.Transaction.VariableMeta(1, "GlobalThreadId", "Zeze.Builtin.Threading.BGlobalThreadId", "", ""));
        vars.add(new Zeze.Transaction.VariableMeta(2, "Name", "string", "", ""));
        return vars;
    }
}
