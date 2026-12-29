// auto-generated @formatter:off
package rocksdynamic.Fixture;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"MethodMayBeStatic", "ConstantConditions", "ConstantValue", "PatternVariableCanBeUsed", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "UnusedAssignment"})
public final class LegacyDecodeKey implements Zeze.Transaction.BeanKey, Comparable<LegacyDecodeKey> {
    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.key(LegacyDecodeKey.class)
            .field(1, "Number", "int")
            .build();

    private int _Number;

    // for decode only
    public LegacyDecodeKey() {
        _Number = 3;
    }

    public LegacyDecodeKey(int _Number_) {
        this._Number = _Number_;
    }

    public int getNumber() {
        return _Number;
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        _s_.append("rocksdynamic.Fixture.LegacyDecodeKey: {\n");
        _s_.append(_i1_).append("Number=").append(_Number).append('\n');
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
            int _x_ = _Number;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    public static LegacyDecodeKey readFrom(IByteBuffer _o_) {
        return new LegacyDecodeKey(_o_);
    }

    public static LegacyDecodeKey readFromInitialized(IByteBuffer input, int _Number_) {
        return new LegacyDecodeKey(input, _Number_);
    }

    private LegacyDecodeKey(IByteBuffer input, int _Number_) {
        this(_Number_);
        readFields(input);
    }

    private LegacyDecodeKey(IByteBuffer _o_) {
        this();
        readFields(_o_);
    }

    private void readFields(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _Number = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Number = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof LegacyDecodeKey))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (LegacyDecodeKey)_o_;
        if (_Number != _b_._Number)
            return false;
        return true;
    }

    @Override
    public int hashCode() {
        final int _p_ = 31;
        int _h_ = 0;
        _h_ = _h_ * _p_ + Integer.hashCode(_Number);
        return _h_;
    }

    @Override
    public int compareTo(LegacyDecodeKey _o_) {
        if (_o_ == this)
            return 0;
        if (_o_ != null) {
            int _c_;
            _c_ = Integer.compare(_Number, _o_._Number);
            if (_c_ != 0)
                return _c_;
            return _c_;
        }
        throw new NullPointerException("compareTo: another object is null");
    }

    public boolean negativeCheck() {
        if (getNumber() < 0)
            return true;
        return false;
    }

    public static LegacyDecodeKey readFromResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        return new LegacyDecodeKey(_p_, _r_);
    }

    public static LegacyDecodeKey readFromResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_, int _Number_) throws java.sql.SQLException {
        return new LegacyDecodeKey(_p_, _r_, _Number_);
    }

    private LegacyDecodeKey(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_, int _Number_) throws java.sql.SQLException {
        this(_Number_);
        readSqlFields(_p_, _r_);
    }

    private LegacyDecodeKey(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        this();
        readSqlFields(_p_, _r_);
    }

    private void readSqlFields(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _Number = _r_.getInt(_pn_ + "Number");
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "Number", _Number);
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var vars = new java.util.ArrayList<Zeze.Transaction.VariableMeta>();
        vars.add(new Zeze.Transaction.VariableMeta(1, "Number", "int", "", ""));
        return vars;
    }
}
