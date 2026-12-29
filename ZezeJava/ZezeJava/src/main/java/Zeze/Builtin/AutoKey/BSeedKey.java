// auto-generated @formatter:off
package Zeze.Builtin.AutoKey;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"MethodMayBeStatic", "ConstantConditions", "ConstantValue", "PatternVariableCanBeUsed", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "UnusedAssignment"})
public final class BSeedKey implements Zeze.Transaction.BeanKey, Comparable<BSeedKey> {
    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.key(BSeedKey.class)
            .field(1, "ServerId", "int")
            .field(2, "KeyName", "string")
            .build();

    private int _ServerId;
    private String _KeyName;

    // for decode only
    public BSeedKey() {
        _KeyName = "";
    }

    public BSeedKey(int _ServerId_, String _KeyName_) {
        this._ServerId = _ServerId_;
        if (_KeyName_ == null)
            throw new IllegalArgumentException();
        if (_KeyName_.length() > 256)
            throw new IllegalArgumentException();
        this._KeyName = _KeyName_;
    }

    public int getServerId() {
        return _ServerId;
    }

    public String getKeyName() {
        return _KeyName;
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        _s_.append("Zeze.Builtin.AutoKey.BSeedKey: {\n");
        _s_.append(_i1_).append("ServerId=").append(_ServerId).append(",\n");
        _s_.append(_i1_).append("KeyName=").append(_KeyName).append('\n');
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
            int _x_ = _ServerId;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            String _x_ = _KeyName;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    public static BSeedKey readFrom(IByteBuffer _o_) {
        return new BSeedKey(_o_);
    }

    private BSeedKey(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _ServerId = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ServerId = 0;
        if (_i_ == 2) {
            _KeyName = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _KeyName = "";
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BSeedKey))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BSeedKey)_o_;
        if (_ServerId != _b_._ServerId)
            return false;
        if (!_KeyName.equals(_b_._KeyName))
            return false;
        return true;
    }

    @Override
    public int hashCode() {
        final int _p_ = 31;
        int _h_ = 0;
        _h_ = _h_ * _p_ + Integer.hashCode(_ServerId);
        _h_ = _h_ * _p_ + _KeyName.hashCode();
        return _h_;
    }

    @Override
    public int compareTo(BSeedKey _o_) {
        if (_o_ == this)
            return 0;
        if (_o_ != null) {
            int _c_;
            _c_ = Integer.compare(_ServerId, _o_._ServerId);
            if (_c_ != 0)
                return _c_;
            _c_ = _KeyName.compareTo(_o_._KeyName);
            if (_c_ != 0)
                return _c_;
            return _c_;
        }
        throw new NullPointerException("compareTo: another object is null");
    }

    public boolean negativeCheck() {
        if (getServerId() < 0)
            return true;
        return false;
    }

    public static BSeedKey readFromResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        return new BSeedKey(_p_, _r_);
    }

    private BSeedKey(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _ServerId = _r_.getInt(_pn_ + "ServerId");
        _KeyName = _r_.getString(_pn_ + "KeyName");
        if (_KeyName == null)
            _KeyName = "";
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "ServerId", _ServerId);
        _s_.appendString(_pn_ + "KeyName", _KeyName);
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var vars = new java.util.ArrayList<Zeze.Transaction.VariableMeta>();
        vars.add(new Zeze.Transaction.VariableMeta(1, "ServerId", "int", "", ""));
        vars.add(new Zeze.Transaction.VariableMeta(2, "KeyName", "string", "", ""));
        return vars;
    }
}
