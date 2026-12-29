// auto-generated @formatter:off
package Zeze.Builtin.Collections.BoolList;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"MethodMayBeStatic", "ConstantConditions", "ConstantValue", "PatternVariableCanBeUsed", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "UnusedAssignment"})
public final class BKey implements Zeze.Transaction.BeanKey, Comparable<BKey> {
    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.key(BKey.class)
            .field(1, "Name", "string")
            .field(2, "Index", "int")
            .build();

    private String _Name;
    private int _Index;

    // for decode only
    public BKey() {
        _Name = "";
    }

    public BKey(String _Name_, int _Index_) {
        if (_Name_ == null)
            throw new IllegalArgumentException();
        if (_Name_.length() > 256)
            throw new IllegalArgumentException();
        this._Name = _Name_;
        this._Index = _Index_;
    }

    public String getName() {
        return _Name;
    }

    public int getIndex() {
        return _Index;
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        _s_.append("Zeze.Builtin.Collections.BoolList.BKey: {\n");
        _s_.append(_i1_).append("Name=").append(_Name).append(",\n");
        _s_.append(_i1_).append("Index=").append(_Index).append('\n');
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
            String _x_ = _Name;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            int _x_ = _Index;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    public static BKey readFrom(IByteBuffer _o_) {
        return new BKey(_o_);
    }

    private BKey(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _Name = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Name = "";
        if (_i_ == 2) {
            _Index = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Index = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BKey))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BKey)_o_;
        if (!_Name.equals(_b_._Name))
            return false;
        if (_Index != _b_._Index)
            return false;
        return true;
    }

    @Override
    public int hashCode() {
        final int _p_ = 31;
        int _h_ = 0;
        _h_ = _h_ * _p_ + _Name.hashCode();
        _h_ = _h_ * _p_ + Integer.hashCode(_Index);
        return _h_;
    }

    @Override
    public int compareTo(BKey _o_) {
        if (_o_ == this)
            return 0;
        if (_o_ != null) {
            int _c_;
            _c_ = _Name.compareTo(_o_._Name);
            if (_c_ != 0)
                return _c_;
            _c_ = Integer.compare(_Index, _o_._Index);
            if (_c_ != 0)
                return _c_;
            return _c_;
        }
        throw new NullPointerException("compareTo: another object is null");
    }

    public boolean negativeCheck() {
        if (getIndex() < 0)
            return true;
        return false;
    }

    public static BKey readFromResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        return new BKey(_p_, _r_);
    }

    private BKey(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _Name = _r_.getString(_pn_ + "Name");
        if (_Name == null)
            _Name = "";
        _Index = _r_.getInt(_pn_ + "Index");
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "Name", _Name);
        _s_.appendInt(_pn_ + "Index", _Index);
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var vars = new java.util.ArrayList<Zeze.Transaction.VariableMeta>();
        vars.add(new Zeze.Transaction.VariableMeta(1, "Name", "string", "", ""));
        vars.add(new Zeze.Transaction.VariableMeta(2, "Index", "int", "", ""));
        return vars;
    }
}
