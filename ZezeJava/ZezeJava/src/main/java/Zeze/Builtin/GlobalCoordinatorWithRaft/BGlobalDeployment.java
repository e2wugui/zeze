// auto-generated rocks @formatter:off
package Zeze.Builtin.GlobalCoordinatorWithRaft;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

// 单条集群记录（key=0），在首次授权前由 Raft 共识固定。
@SuppressWarnings({"ConstantConditions", "ConstantValue", "UnusedAssignment", "RedundantIfStatement", "SwitchStatementWithTooFewBranches", "RedundantSuppression", "SuspiciousNameCombination"})
public final class BGlobalDeployment extends Zeze.Raft.RocksRaft.Bean {
    public static final long TYPEID = 1825739288236141678L;

    private String _DeploymentId;
    private int _ShardIndex;
    private int _ShardCount;

    public String getDeploymentId() {
        if (!isManaged())
            return _DeploymentId;
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        if (txn == null)
            return _DeploymentId;
        var log = txn.getLog(objectId() + 1);
        if (log == null)
            return _DeploymentId;
        return ((Zeze.Raft.RocksRaft.Log1.LogString)log).value;
    }

    public void setDeploymentId(String value) {
        if (value == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _DeploymentId = value;
            return;
        }
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        txn.putLog(new Zeze.Raft.RocksRaft.Log1.LogString(this, 1, value));
    }

    public int getShardIndex() {
        if (!isManaged())
            return _ShardIndex;
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        if (txn == null)
            return _ShardIndex;
        var log = txn.getLog(objectId() + 2);
        if (log == null)
            return _ShardIndex;
        return ((Zeze.Raft.RocksRaft.Log1.LogInt)log).value;
    }

    public void setShardIndex(int value) {
        if (!isManaged()) {
            _ShardIndex = value;
            return;
        }
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        txn.putLog(new Zeze.Raft.RocksRaft.Log1.LogInt(this, 2, value));
    }

    public int getShardCount() {
        if (!isManaged())
            return _ShardCount;
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        if (txn == null)
            return _ShardCount;
        var log = txn.getLog(objectId() + 3);
        if (log == null)
            return _ShardCount;
        return ((Zeze.Raft.RocksRaft.Log1.LogInt)log).value;
    }

    public void setShardCount(int value) {
        if (!isManaged()) {
            _ShardCount = value;
            return;
        }
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        txn.putLog(new Zeze.Raft.RocksRaft.Log1.LogInt(this, 3, value));
    }

    public BGlobalDeployment() {
        _DeploymentId = "";
    }

    public BGlobalDeployment(String _DeploymentId_, int _ShardIndex_, int _ShardCount_) {
        if (_DeploymentId_ == null)
            throw new IllegalArgumentException();
        _DeploymentId = _DeploymentId_;
        _ShardIndex = _ShardIndex_;
        _ShardCount = _ShardCount_;
    }

    public void assign(BGlobalDeployment other) {
        if (other == this)
            return;
        setDeploymentId(other.getDeploymentId());
        setShardIndex(other.getShardIndex());
        setShardCount(other.getShardCount());
    }

    public BGlobalDeployment copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BGlobalDeployment copy() {
        var copy = new BGlobalDeployment();
        copy.assign(this);
        return copy;
    }

    public static void swap(BGlobalDeployment a, BGlobalDeployment b) {
        BGlobalDeployment save = a.copy();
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
        _s_.append("Zeze.Builtin.GlobalCoordinatorWithRaft.BGlobalDeployment: {\n");
        _s_.append(_i1_).append("DeploymentId=").append(getDeploymentId()).append(",\n");
        _s_.append(_i1_).append("ShardIndex=").append(getShardIndex()).append(",\n");
        _s_.append(_i1_).append("ShardCount=").append(getShardCount()).append('\n');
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
            String _x_ = getDeploymentId();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            int _x_ = getShardIndex();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getShardCount();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _DeploymentId = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else {
            _DeploymentId = "";
        }
        if (_i_ == 2) {
            _ShardIndex = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else {
            _ShardIndex = 0;
        }
        if (_i_ == 3) {
            _ShardCount = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else {
            _ShardCount = 0;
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
            case 1: _DeploymentId = ((Zeze.Raft.RocksRaft.Log1.LogString)vlog).value; break;
            case 2: _ShardIndex = ((Zeze.Raft.RocksRaft.Log1.LogInt)vlog).value; break;
            case 3: _ShardCount = ((Zeze.Raft.RocksRaft.Log1.LogInt)vlog).value; break;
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
                case 1: _DeploymentId = ((Zeze.Raft.RocksRaft.Log1.LogString)vlog).value; break;
                case 2: _ShardIndex = ((Zeze.Raft.RocksRaft.Log1.LogInt)vlog).value; break;
                case 3: _ShardCount = ((Zeze.Raft.RocksRaft.Log1.LogInt)vlog).value; break;
            }
        }
    }
}
