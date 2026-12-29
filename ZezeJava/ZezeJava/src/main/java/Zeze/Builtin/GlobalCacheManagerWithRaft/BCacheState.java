// auto-generated rocks @formatter:off
package Zeze.Builtin.GlobalCacheManagerWithRaft;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

// table
@SuppressWarnings({"ConstantConditions", "ConstantValue", "UnusedAssignment", "RedundantIfStatement", "SwitchStatementWithTooFewBranches", "RedundantSuppression", "SuspiciousNameCombination"})
public final class BCacheState extends Zeze.Raft.RocksRaft.Bean {
    public static final long TYPEID = 2494905368101749954L;

    private int _AcquireStatePending;
    private long _Modify; // PermissionEpoch, 0 means none.
    private final Zeze.Raft.RocksRaft.CollMap1<Long, Long> _Share; // PermissionEpoch to latest grant request id.
    private long _ModifyRequestId;

    public int getAcquireStatePending() {
        return _AcquireStatePending;
    }

    public void setAcquireStatePending(int value) {
        _AcquireStatePending = value;
    }

    public long getModify() {
        if (!isManaged())
            return _Modify;
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        if (txn == null)
            return _Modify;
        var log = txn.getLog(objectId() + 2);
        if (log == null)
            return _Modify;
        return ((Zeze.Raft.RocksRaft.Log1.LogLong)log).value;
    }

    public void setModify(long value) {
        if (!isManaged()) {
            _Modify = value;
            return;
        }
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        txn.putLog(new Zeze.Raft.RocksRaft.Log1.LogLong(this, 2, value));
    }

    public Zeze.Raft.RocksRaft.CollMap1<Long, Long> getShare() {
        return _Share;
    }

    public long getModifyRequestId() {
        if (!isManaged())
            return _ModifyRequestId;
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        if (txn == null)
            return _ModifyRequestId;
        var log = txn.getLog(objectId() + 4);
        if (log == null)
            return _ModifyRequestId;
        return ((Zeze.Raft.RocksRaft.Log1.LogLong)log).value;
    }

    public void setModifyRequestId(long value) {
        if (!isManaged()) {
            _ModifyRequestId = value;
            return;
        }
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        txn.putLog(new Zeze.Raft.RocksRaft.Log1.LogLong(this, 4, value));
    }

    public BCacheState() {
        _Share = new Zeze.Raft.RocksRaft.CollMap1<>(3, Long.class, Long.class);
    }

    public BCacheState(int _AcquireStatePending_, long _Modify_, long _ModifyRequestId_) {
        _AcquireStatePending = _AcquireStatePending_;
        _Modify = _Modify_;
        _Share = new Zeze.Raft.RocksRaft.CollMap1<>(3, Long.class, Long.class);
        _ModifyRequestId = _ModifyRequestId_;
    }

    public void assign(BCacheState other) {
        if (other == this)
            return;
        setAcquireStatePending(other.getAcquireStatePending());
        setModify(other.getModify());
        _Share.assign(other._Share);
        setModifyRequestId(other.getModifyRequestId());
    }

    public BCacheState copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BCacheState copy() {
        var copy = new BCacheState();
        copy.assign(this);
        return copy;
    }

    public static void swap(BCacheState a, BCacheState b) {
        BCacheState save = a.copy();
        a.assign(b);
        b.assign(save);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    @Override
    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        var _i2_ = Zeze.Util.Str.indent(_l_ + 8);
        _s_.append("Zeze.Builtin.GlobalCacheManagerWithRaft.BCacheState: {\n");
        _s_.append(_i1_).append("AcquireStatePending=").append(getAcquireStatePending()).append(",\n");
        _s_.append(_i1_).append("Modify=").append(getModify()).append(",\n");
        _s_.append(_i1_).append("Share=[\n");
        for (var _kv_ : getShare().entrySet()) {
            _s_.append(_i2_).append("Key=").append(_kv_.getKey()).append(",\n");
            _s_.append(_i2_).append("Value=").append(_kv_.getValue()).append(",\n");
        }
        _s_.append(_i1_).append("],\n");
        _s_.append(_i1_).append("ModifyRequestId=").append(getModifyRequestId()).append('\n');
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
            long _x_ = getModify();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            var _x_ = getShare().getMap();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.INTEGER, ByteBuffer.INTEGER);
                _x_.forEach((_k_, _v_) -> {
                    _o_.WriteLong(_k_);
                    _o_.WriteLong(_v_);
                });
            }
        }
        {
            long _x_ = getModifyRequestId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        while (_t_ != 0 && _i_ < 2) {
            _o_.SkipUnknownField(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
        if (_i_ == 2) {
            _Modify = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else {
            _Modify = 0;
        }
        if (_i_ == 3) {
            var _x_ = getShare();
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUInt(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadLong(_s_);
                    var _v_ = _o_.ReadLong(_t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else {
            _Share.clear();
        }
        if (_i_ == 4) {
            _ModifyRequestId = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else {
            _ModifyRequestId = 0;
        }
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Raft.RocksRaft.Record.@Nullable RootInfo root) {
        _Share.initRootInfo(root, this);
    }

    @Override
    public void leaderApplyNoRecursive(Zeze.Raft.RocksRaft.Log vlog) {
        switch (vlog.getVariableId()) {
            case 2: _Modify = ((Zeze.Raft.RocksRaft.Log1.LogLong)vlog).value; break;
            case 3: _Share.leaderApplyNoRecursive(vlog); break;
            case 4: _ModifyRequestId = ((Zeze.Raft.RocksRaft.Log1.LogLong)vlog).value; break;
        }
    }

    @Override
    public void followerApply(Zeze.Raft.RocksRaft.Log log) {
        var vars = ((Zeze.Raft.RocksRaft.LogBean)log).getVariables();
        if (vars == null)
            return;
        for (var it = vars.iterator(); it.moveToNext(); ) {
            var vlog = it.value();
            switch (vlog.getVariableId()) {
                case 2: _Modify = ((Zeze.Raft.RocksRaft.Log1.LogLong)vlog).value; break;
                case 3: _Share.followerApply(vlog); break;
                case 4: _ModifyRequestId = ((Zeze.Raft.RocksRaft.Log1.LogLong)vlog).value; break;
            }
        }
    }
}
