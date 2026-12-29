// auto-generated @formatter:off
package demo;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

// 分页游标测试。故意让两层声明顺序都与字段 ID 顺序不同。
@SuppressWarnings({"MethodMayBeStatic", "ConstantConditions", "ConstantValue", "PatternVariableCanBeUsed", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "UnusedAssignment"})
public final class PagePosition implements Zeze.Transaction.BeanKey, Comparable<PagePosition> {
    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.key(PagePosition.class)
            .field(2, "b", "int")
            .field(1, "a", "int")
            .build();

    private int _b;
    private int _a;

    // for decode only
    public PagePosition() {
    }

    public PagePosition(int _b_, int _a_) {
        this._b = _b_;
        this._a = _a_;
    }

    public int getB() {
        return _b;
    }

    public int getA() {
        return _a;
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        _s_.append("demo.PagePosition: {\n");
        _s_.append(_i1_).append("b=").append(_b).append(",\n");
        _s_.append(_i1_).append("a=").append(_a).append('\n');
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
            int _x_ = _a;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = _b;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    public static PagePosition readFrom(IByteBuffer _o_) {
        return new PagePosition(_o_);
    }

    private PagePosition(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _a = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _a = 0;
        if (_i_ == 2) {
            _b = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _b = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof PagePosition))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (PagePosition)_o_;
        if (_b != _b_._b)
            return false;
        if (_a != _b_._a)
            return false;
        return true;
    }

    @Override
    public int hashCode() {
        final int _p_ = 31;
        int _h_ = 0;
        _h_ = _h_ * _p_ + Integer.hashCode(_a);
        _h_ = _h_ * _p_ + Integer.hashCode(_b);
        return _h_;
    }

    @Override
    public int compareTo(PagePosition _o_) {
        if (_o_ == this)
            return 0;
        if (_o_ != null) {
            int _c_;
            _c_ = Integer.compare(_a, _o_._a);
            if (_c_ != 0)
                return _c_;
            _c_ = Integer.compare(_b, _o_._b);
            if (_c_ != 0)
                return _c_;
            return _c_;
        }
        throw new NullPointerException("compareTo: another object is null");
    }

    public boolean negativeCheck() {
        if (getB() < 0)
            return true;
        if (getA() < 0)
            return true;
        return false;
    }

    public static PagePosition readFromResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        return new PagePosition(_p_, _r_);
    }

    private PagePosition(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _b = _r_.getInt(_pn_ + "b");
        _a = _r_.getInt(_pn_ + "a");
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "a", _a);
        _s_.appendInt(_pn_ + "b", _b);
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var vars = new java.util.ArrayList<Zeze.Transaction.VariableMeta>();
        vars.add(new Zeze.Transaction.VariableMeta(1, "a", "int", "", ""));
        vars.add(new Zeze.Transaction.VariableMeta(2, "b", "int", "", ""));
        return vars;
    }
}
