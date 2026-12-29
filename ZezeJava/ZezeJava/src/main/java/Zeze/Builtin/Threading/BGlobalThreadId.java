// auto-generated @formatter:off
package Zeze.Builtin.Threading;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"MethodMayBeStatic", "ConstantConditions", "ConstantValue", "PatternVariableCanBeUsed", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "UnusedAssignment"})
public final class BGlobalThreadId implements Zeze.Transaction.BeanKey, Comparable<BGlobalThreadId> {
    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.key(BGlobalThreadId.class)
            .field(1, "ServerId", "int")
            .field(2, "ThreadId", "long")
            .build();

    private int _ServerId;
    private long _ThreadId;

    // for decode only
    public BGlobalThreadId() {
    }

    public BGlobalThreadId(int _ServerId_, long _ThreadId_) {
        this._ServerId = _ServerId_;
        this._ThreadId = _ThreadId_;
    }

    public int getServerId() {
        return _ServerId;
    }

    public long getThreadId() {
        return _ThreadId;
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        _s_.append("Zeze.Builtin.Threading.BGlobalThreadId: {\n");
        _s_.append(_i1_).append("ServerId=").append(_ServerId).append(",\n");
        _s_.append(_i1_).append("ThreadId=").append(_ThreadId).append('\n');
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
            long _x_ = _ThreadId;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    public static BGlobalThreadId readFrom(IByteBuffer _o_) {
        return new BGlobalThreadId(_o_);
    }

    private BGlobalThreadId(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _ServerId = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ServerId = 0;
        if (_i_ == 2) {
            _ThreadId = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ThreadId = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BGlobalThreadId))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BGlobalThreadId)_o_;
        if (_ServerId != _b_._ServerId)
            return false;
        if (_ThreadId != _b_._ThreadId)
            return false;
        return true;
    }

    @Override
    public int hashCode() {
        final int _p_ = 31;
        int _h_ = 0;
        _h_ = _h_ * _p_ + Integer.hashCode(_ServerId);
        _h_ = _h_ * _p_ + Long.hashCode(_ThreadId);
        return _h_;
    }

    @Override
    public int compareTo(BGlobalThreadId _o_) {
        if (_o_ == this)
            return 0;
        if (_o_ != null) {
            int _c_;
            _c_ = Integer.compare(_ServerId, _o_._ServerId);
            if (_c_ != 0)
                return _c_;
            _c_ = Long.compare(_ThreadId, _o_._ThreadId);
            if (_c_ != 0)
                return _c_;
            return _c_;
        }
        throw new NullPointerException("compareTo: another object is null");
    }

    public boolean negativeCheck() {
        if (getServerId() < 0)
            return true;
        if (getThreadId() < 0)
            return true;
        return false;
    }

    public static BGlobalThreadId readFromResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        return new BGlobalThreadId(_p_, _r_);
    }

    private BGlobalThreadId(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _ServerId = _r_.getInt(_pn_ + "ServerId");
        _ThreadId = _r_.getLong(_pn_ + "ThreadId");
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "ServerId", _ServerId);
        _s_.appendLong(_pn_ + "ThreadId", _ThreadId);
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var vars = new java.util.ArrayList<Zeze.Transaction.VariableMeta>();
        vars.add(new Zeze.Transaction.VariableMeta(1, "ServerId", "int", "", ""));
        vars.add(new Zeze.Transaction.VariableMeta(2, "ThreadId", "long", "", ""));
        return vars;
    }
}
