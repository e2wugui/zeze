// auto-generated @formatter:off
package Zeze.Builtin.Game.Online;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"MethodMayBeStatic", "ConstantConditions", "ConstantValue", "PatternVariableCanBeUsed", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "UnusedAssignment"})
public final class BLink implements Zeze.Transaction.BeanKey, Comparable<BLink> {
    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.key(BLink.class)
            .field(1, "LinkName", "string")
            .field(2, "LinkSid", "long")
            .field(3, "State", "int")
            .build();

    private String _LinkName; // link名, 一般为"地址_端口"
    private long _LinkSid; // link上的sessionId
    private int _State; // 登录状态, 见上面e开头的枚举定义

    // for decode only
    public BLink() {
        _LinkName = "";
    }

    public BLink(String _LinkName_, long _LinkSid_, int _State_) {
        if (_LinkName_ == null)
            throw new IllegalArgumentException();
        if (_LinkName_.length() > 256)
            throw new IllegalArgumentException();
        this._LinkName = _LinkName_;
        this._LinkSid = _LinkSid_;
        this._State = _State_;
    }

    public String getLinkName() {
        return _LinkName;
    }

    public long getLinkSid() {
        return _LinkSid;
    }

    public int getState() {
        return _State;
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        _s_.append("Zeze.Builtin.Game.Online.BLink: {\n");
        _s_.append(_i1_).append("LinkName=").append(_LinkName).append(",\n");
        _s_.append(_i1_).append("LinkSid=").append(_LinkSid).append(",\n");
        _s_.append(_i1_).append("State=").append(_State).append('\n');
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
            String _x_ = _LinkName;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            long _x_ = _LinkSid;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = _State;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    public static BLink readFrom(IByteBuffer _o_) {
        return new BLink(_o_);
    }

    private BLink(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _LinkName = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _LinkName = "";
        if (_i_ == 2) {
            _LinkSid = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _LinkSid = 0;
        if (_i_ == 3) {
            _State = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _State = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BLink))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BLink)_o_;
        if (!_LinkName.equals(_b_._LinkName))
            return false;
        if (_LinkSid != _b_._LinkSid)
            return false;
        if (_State != _b_._State)
            return false;
        return true;
    }

    @Override
    public int hashCode() {
        final int _p_ = 31;
        int _h_ = 0;
        _h_ = _h_ * _p_ + _LinkName.hashCode();
        _h_ = _h_ * _p_ + Long.hashCode(_LinkSid);
        _h_ = _h_ * _p_ + Integer.hashCode(_State);
        return _h_;
    }

    @Override
    public int compareTo(BLink _o_) {
        if (_o_ == this)
            return 0;
        if (_o_ != null) {
            int _c_;
            _c_ = _LinkName.compareTo(_o_._LinkName);
            if (_c_ != 0)
                return _c_;
            _c_ = Long.compare(_LinkSid, _o_._LinkSid);
            if (_c_ != 0)
                return _c_;
            _c_ = Integer.compare(_State, _o_._State);
            if (_c_ != 0)
                return _c_;
            return _c_;
        }
        throw new NullPointerException("compareTo: another object is null");
    }

    public boolean negativeCheck() {
        if (getLinkSid() < 0)
            return true;
        if (getState() < 0)
            return true;
        return false;
    }

    public static BLink readFromResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        return new BLink(_p_, _r_);
    }

    private BLink(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _LinkName = _r_.getString(_pn_ + "LinkName");
        if (_LinkName == null)
            _LinkName = "";
        _LinkSid = _r_.getLong(_pn_ + "LinkSid");
        _State = _r_.getInt(_pn_ + "State");
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "LinkName", _LinkName);
        _s_.appendLong(_pn_ + "LinkSid", _LinkSid);
        _s_.appendInt(_pn_ + "State", _State);
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var vars = new java.util.ArrayList<Zeze.Transaction.VariableMeta>();
        vars.add(new Zeze.Transaction.VariableMeta(1, "LinkName", "string", "", ""));
        vars.add(new Zeze.Transaction.VariableMeta(2, "LinkSid", "long", "", ""));
        vars.add(new Zeze.Transaction.VariableMeta(3, "State", "int", "", ""));
        return vars;
    }
}
