// auto-generated rocks @formatter:off
package Zeze.Builtin.GlobalCoordinatorWithRaft;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "UnusedAssignment", "RedundantIfStatement", "SwitchStatementWithTooFewBranches", "RedundantSuppression", "SuspiciousNameCombination"})
public final class BSessionLease extends Zeze.Raft.RocksRaft.Bean {
    public static final long TYPEID = -5540936023289130222L;

    private long _PermissionEpoch;
    private long _InstanceId;
    private int _State; // 1=ACTIVE, 2=REVOKED, 3=CLOSED
    private boolean _GrantPending; // 仅新登录的空会话为 true，首次授权时与锁记录一同清除。

    public long getPermissionEpoch() {
        if (!isManaged())
            return _PermissionEpoch;
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        if (txn == null)
            return _PermissionEpoch;
        var log = txn.getLog(objectId() + 1);
        if (log == null)
            return _PermissionEpoch;
        return ((Zeze.Raft.RocksRaft.Log1.LogLong)log).value;
    }

    public void setPermissionEpoch(long value) {
        if (!isManaged()) {
            _PermissionEpoch = value;
            return;
        }
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        txn.putLog(new Zeze.Raft.RocksRaft.Log1.LogLong(this, 1, value));
    }

    public long getInstanceId() {
        if (!isManaged())
            return _InstanceId;
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        if (txn == null)
            return _InstanceId;
        var log = txn.getLog(objectId() + 2);
        if (log == null)
            return _InstanceId;
        return ((Zeze.Raft.RocksRaft.Log1.LogLong)log).value;
    }

    public void setInstanceId(long value) {
        if (!isManaged()) {
            _InstanceId = value;
            return;
        }
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        txn.putLog(new Zeze.Raft.RocksRaft.Log1.LogLong(this, 2, value));
    }

    public int getState() {
        if (!isManaged())
            return _State;
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        if (txn == null)
            return _State;
        var log = txn.getLog(objectId() + 3);
        if (log == null)
            return _State;
        return ((Zeze.Raft.RocksRaft.Log1.LogInt)log).value;
    }

    public void setState(int value) {
        if (!isManaged()) {
            _State = value;
            return;
        }
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        txn.putLog(new Zeze.Raft.RocksRaft.Log1.LogInt(this, 3, value));
    }

    public boolean isGrantPending() {
        if (!isManaged())
            return _GrantPending;
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        if (txn == null)
            return _GrantPending;
        var log = txn.getLog(objectId() + 4);
        if (log == null)
            return _GrantPending;
        return ((Zeze.Raft.RocksRaft.Log1.LogBool)log).value;
    }

    public void setGrantPending(boolean value) {
        if (!isManaged()) {
            _GrantPending = value;
            return;
        }
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        txn.putLog(new Zeze.Raft.RocksRaft.Log1.LogBool(this, 4, value));
    }

    public BSessionLease() {
    }

    public BSessionLease(long _PermissionEpoch_, long _InstanceId_, int _State_, boolean _GrantPending_) {
        _PermissionEpoch = _PermissionEpoch_;
        _InstanceId = _InstanceId_;
        _State = _State_;
        _GrantPending = _GrantPending_;
    }

    public void assign(BSessionLease other) {
        if (other == this)
            return;
        setPermissionEpoch(other.getPermissionEpoch());
        setInstanceId(other.getInstanceId());
        setState(other.getState());
        setGrantPending(other.isGrantPending());
    }

    public BSessionLease copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BSessionLease copy() {
        var copy = new BSessionLease();
        copy.assign(this);
        return copy;
    }

    public static void swap(BSessionLease a, BSessionLease b) {
        BSessionLease save = a.copy();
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
        _s_.append("Zeze.Builtin.GlobalCoordinatorWithRaft.BSessionLease: {\n");
        _s_.append(_i1_).append("PermissionEpoch=").append(getPermissionEpoch()).append(",\n");
        _s_.append(_i1_).append("InstanceId=").append(getInstanceId()).append(",\n");
        _s_.append(_i1_).append("State=").append(getState()).append(",\n");
        _s_.append(_i1_).append("GrantPending=").append(isGrantPending()).append('\n');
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
            long _x_ = getPermissionEpoch();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getInstanceId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getState();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            boolean _x_ = isGrantPending();
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteByte(1);
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _PermissionEpoch = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else {
            _PermissionEpoch = 0;
        }
        if (_i_ == 2) {
            _InstanceId = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else {
            _InstanceId = 0;
        }
        if (_i_ == 3) {
            _State = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else {
            _State = 0;
        }
        if (_i_ == 4) {
            _GrantPending = _o_.ReadBool(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else {
            _GrantPending = false;
        }
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Raft.RocksRaft.Record.@Nullable RootInfo root) {
    }

    @Override
    public void leaderApplyNoRecursive(Zeze.Raft.RocksRaft.Log vlog) {
        switch (vlog.getVariableId()) {
            case 1: _PermissionEpoch = ((Zeze.Raft.RocksRaft.Log1.LogLong)vlog).value; break;
            case 2: _InstanceId = ((Zeze.Raft.RocksRaft.Log1.LogLong)vlog).value; break;
            case 3: _State = ((Zeze.Raft.RocksRaft.Log1.LogInt)vlog).value; break;
            case 4: _GrantPending = ((Zeze.Raft.RocksRaft.Log1.LogBool)vlog).value; break;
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
                case 1: _PermissionEpoch = ((Zeze.Raft.RocksRaft.Log1.LogLong)vlog).value; break;
                case 2: _InstanceId = ((Zeze.Raft.RocksRaft.Log1.LogLong)vlog).value; break;
                case 3: _State = ((Zeze.Raft.RocksRaft.Log1.LogInt)vlog).value; break;
                case 4: _GrantPending = ((Zeze.Raft.RocksRaft.Log1.LogBool)vlog).value; break;
            }
        }
    }
}
