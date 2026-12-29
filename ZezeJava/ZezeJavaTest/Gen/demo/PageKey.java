// auto-generated @formatter:off
package demo;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"MethodMayBeStatic", "ConstantConditions", "ConstantValue", "PatternVariableCanBeUsed", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "UnusedAssignment"})
public final class PageKey implements Zeze.Transaction.BeanKey, Comparable<PageKey> {
    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.key(PageKey.class)
            .field(3, "suffix", "string")
            .field(2, "position", PagePosition.class)
            .field(1, "tenant", "string")
            .build();

    private String _suffix;
    private demo.PagePosition _position;
    private String _tenant;

    // for decode only
    public PageKey() {
        _suffix = "";
        _position = new demo.PagePosition();
        _tenant = "";
    }

    public PageKey(String _suffix_, demo.PagePosition _position_, String _tenant_) {
        if (_suffix_ == null)
            throw new IllegalArgumentException();
        if (_suffix_.length() > 256)
            throw new IllegalArgumentException();
        this._suffix = _suffix_;
        if (_position_ == null)
            throw new IllegalArgumentException();
        this._position = _position_;
        if (_tenant_ == null)
            throw new IllegalArgumentException();
        if (_tenant_.length() > 256)
            throw new IllegalArgumentException();
        this._tenant = _tenant_;
    }

    public String getSuffix() {
        return _suffix;
    }

    public demo.PagePosition getPosition() {
        return _position;
    }

    public String getTenant() {
        return _tenant;
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        _s_.append("demo.PageKey: {\n");
        _s_.append(_i1_).append("suffix=").append(_suffix).append(",\n");
        _s_.append(_i1_).append("position=");
        _position.buildString(_s_, _l_ + 8);
        _s_.append(",\n");
        _s_.append(_i1_).append("tenant=").append(_tenant).append('\n');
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
            String _x_ = _tenant;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            int _a_ = _o_.WriteIndex;
            int _j_ = _o_.WriteTag(_i_, 2, ByteBuffer.BEAN);
            int _b_ = _o_.WriteIndex;
            _position.encode(_o_);
            if (_b_ + 1 == _o_.WriteIndex)
                _o_.WriteIndex = _a_;
            else
                _i_ = _j_;
        }
        {
            String _x_ = _suffix;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    public static PageKey readFrom(IByteBuffer _o_) {
        return new PageKey(_o_);
    }

    private PageKey(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _tenant = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _tenant = "";
        if (_i_ == 2) {
            _position = _o_.ReadBeanKey(_t_, demo.PagePosition.class, demo.PagePosition::readFrom, demo.PagePosition::new);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _position = ByteBuffer.readEmptyBean(demo.PagePosition::readFrom);
        if (_i_ == 3) {
            _suffix = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _suffix = "";
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof PageKey))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (PageKey)_o_;
        if (!_suffix.equals(_b_._suffix))
            return false;
        if (!_position.equals(_b_._position))
            return false;
        if (!_tenant.equals(_b_._tenant))
            return false;
        return true;
    }

    @Override
    public int hashCode() {
        final int _p_ = 31;
        int _h_ = 0;
        _h_ = _h_ * _p_ + _tenant.hashCode();
        _h_ = _h_ * _p_ + _position.hashCode();
        _h_ = _h_ * _p_ + _suffix.hashCode();
        return _h_;
    }

    @Override
    public int compareTo(PageKey _o_) {
        if (_o_ == this)
            return 0;
        if (_o_ != null) {
            int _c_;
            _c_ = _tenant.compareTo(_o_._tenant);
            if (_c_ != 0)
                return _c_;
            _c_ = _position.compareTo(_o_._position);
            if (_c_ != 0)
                return _c_;
            _c_ = _suffix.compareTo(_o_._suffix);
            if (_c_ != 0)
                return _c_;
            return _c_;
        }
        throw new NullPointerException("compareTo: another object is null");
    }

    public boolean negativeCheck() {
        if (getPosition().negativeCheck())
            return true;
        return false;
    }

    public static PageKey readFromResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        return new PageKey(_p_, _r_);
    }

    private PageKey(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _suffix = _r_.getString(_pn_ + "suffix");
        if (_suffix == null)
            _suffix = "";
        _p_.add("position");
        try {
            _position = demo.PagePosition.readFromResultSet(_p_, _r_);
        } finally {
            _p_.removeLast();
        }
        _tenant = _r_.getString(_pn_ + "tenant");
        if (_tenant == null)
            _tenant = "";
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "tenant", _tenant);
        _p_.add("position");
        _position.encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
        _s_.appendString(_pn_ + "suffix", _suffix);
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var vars = new java.util.ArrayList<Zeze.Transaction.VariableMeta>();
        vars.add(new Zeze.Transaction.VariableMeta(1, "tenant", "string", "", ""));
        vars.add(new Zeze.Transaction.VariableMeta(2, "position", "demo.PagePosition", "", ""));
        vars.add(new Zeze.Transaction.VariableMeta(3, "suffix", "string", "", ""));
        return vars;
    }
}
