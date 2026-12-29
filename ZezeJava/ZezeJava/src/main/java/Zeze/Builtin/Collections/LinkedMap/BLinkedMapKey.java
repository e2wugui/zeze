// auto-generated @formatter:off
package Zeze.Builtin.Collections.LinkedMap;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"MethodMayBeStatic", "ConstantConditions", "ConstantValue", "PatternVariableCanBeUsed", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "UnusedAssignment"})
public final class BLinkedMapKey implements Zeze.Transaction.BeanKey, Comparable<BLinkedMapKey> {
    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.key(BLinkedMapKey.class)
            .field(1, "Name", "string")
            .field(2, "ValueId", "string")
            .build();

    private String _Name; // LinkedMap的Name
    private String _ValueId; // LinkedMap的Key转成字符串类型

    // for decode only
    public BLinkedMapKey() {
        _Name = "";
        _ValueId = "";
    }

    public BLinkedMapKey(String _Name_, String _ValueId_) {
        if (_Name_ == null)
            throw new IllegalArgumentException();
        if (_Name_.length() > 256)
            throw new IllegalArgumentException();
        this._Name = _Name_;
        if (_ValueId_ == null)
            throw new IllegalArgumentException();
        if (_ValueId_.length() > 256)
            throw new IllegalArgumentException();
        this._ValueId = _ValueId_;
    }

    public String getName() {
        return _Name;
    }

    public String getValueId() {
        return _ValueId;
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        _s_.append("Zeze.Builtin.Collections.LinkedMap.BLinkedMapKey: {\n");
        _s_.append(_i1_).append("Name=").append(_Name).append(",\n");
        _s_.append(_i1_).append("ValueId=").append(_ValueId).append('\n');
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
            String _x_ = _ValueId;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    public static BLinkedMapKey readFrom(IByteBuffer _o_) {
        return new BLinkedMapKey(_o_);
    }

    private BLinkedMapKey(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _Name = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Name = "";
        if (_i_ == 2) {
            _ValueId = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ValueId = "";
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BLinkedMapKey))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BLinkedMapKey)_o_;
        if (!_Name.equals(_b_._Name))
            return false;
        if (!_ValueId.equals(_b_._ValueId))
            return false;
        return true;
    }

    @Override
    public int hashCode() {
        final int _p_ = 31;
        int _h_ = 0;
        _h_ = _h_ * _p_ + _Name.hashCode();
        _h_ = _h_ * _p_ + _ValueId.hashCode();
        return _h_;
    }

    @Override
    public int compareTo(BLinkedMapKey _o_) {
        if (_o_ == this)
            return 0;
        if (_o_ != null) {
            int _c_;
            _c_ = _Name.compareTo(_o_._Name);
            if (_c_ != 0)
                return _c_;
            _c_ = _ValueId.compareTo(_o_._ValueId);
            if (_c_ != 0)
                return _c_;
            return _c_;
        }
        throw new NullPointerException("compareTo: another object is null");
    }

    public boolean negativeCheck() {
        return false;
    }

    public static BLinkedMapKey readFromResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        return new BLinkedMapKey(_p_, _r_);
    }

    private BLinkedMapKey(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _Name = _r_.getString(_pn_ + "Name");
        if (_Name == null)
            _Name = "";
        _ValueId = _r_.getString(_pn_ + "ValueId");
        if (_ValueId == null)
            _ValueId = "";
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "Name", _Name);
        _s_.appendString(_pn_ + "ValueId", _ValueId);
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var vars = new java.util.ArrayList<Zeze.Transaction.VariableMeta>();
        vars.add(new Zeze.Transaction.VariableMeta(1, "Name", "string", "", ""));
        vars.add(new Zeze.Transaction.VariableMeta(2, "ValueId", "string", "", ""));
        return vars;
    }
}
