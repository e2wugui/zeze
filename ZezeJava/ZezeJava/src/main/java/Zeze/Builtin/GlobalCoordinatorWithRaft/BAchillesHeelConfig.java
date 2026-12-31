// auto-generated @formatter:off
package Zeze.Builtin.GlobalCoordinatorWithRaft;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BAchillesHeelConfig extends Zeze.Transaction.Bean implements BAchillesHeelConfigReadOnly {
    public static final long TYPEID = -6381785336565889905L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BAchillesHeelConfig.class, TYPEID, BAchillesHeelConfig::new)
            .field(1, "MaxNetPing", "int")
            .field(2, "ServerProcessTime", "int")
            .field(3, "ServerReleaseTimeout", "int")
            .field(4, "LeaseEnabled", "bool")
            .field(5, "PermissionEpoch", "long")
            .field(6, "LeaseDurationMs", "int")
            .field(7, "FenceSlotCount", "int")
            .field(8, "DeploymentId", "string")
            .field(9, "ShardIndex", "int")
            .field(10, "ShardCount", "int")
            .build();

    private int _MaxNetPing;
    private int _ServerProcessTime;
    private int _ServerReleaseTimeout;
    private boolean _LeaseEnabled;
    private long _PermissionEpoch;
    private int _LeaseDurationMs;
    private int _FenceSlotCount;
    private String _DeploymentId;
    private int _ShardIndex;
    private int _ShardCount;

    private static final java.lang.invoke.VarHandle vh_MaxNetPing;
    private static final java.lang.invoke.VarHandle vh_ServerProcessTime;
    private static final java.lang.invoke.VarHandle vh_ServerReleaseTimeout;
    private static final java.lang.invoke.VarHandle vh_LeaseEnabled;
    private static final java.lang.invoke.VarHandle vh_PermissionEpoch;
    private static final java.lang.invoke.VarHandle vh_LeaseDurationMs;
    private static final java.lang.invoke.VarHandle vh_FenceSlotCount;
    private static final java.lang.invoke.VarHandle vh_DeploymentId;
    private static final java.lang.invoke.VarHandle vh_ShardIndex;
    private static final java.lang.invoke.VarHandle vh_ShardCount;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_MaxNetPing = _l_.findVarHandle(BAchillesHeelConfig.class, "_MaxNetPing", int.class);
            vh_ServerProcessTime = _l_.findVarHandle(BAchillesHeelConfig.class, "_ServerProcessTime", int.class);
            vh_ServerReleaseTimeout = _l_.findVarHandle(BAchillesHeelConfig.class, "_ServerReleaseTimeout", int.class);
            vh_LeaseEnabled = _l_.findVarHandle(BAchillesHeelConfig.class, "_LeaseEnabled", boolean.class);
            vh_PermissionEpoch = _l_.findVarHandle(BAchillesHeelConfig.class, "_PermissionEpoch", long.class);
            vh_LeaseDurationMs = _l_.findVarHandle(BAchillesHeelConfig.class, "_LeaseDurationMs", int.class);
            vh_FenceSlotCount = _l_.findVarHandle(BAchillesHeelConfig.class, "_FenceSlotCount", int.class);
            vh_DeploymentId = _l_.findVarHandle(BAchillesHeelConfig.class, "_DeploymentId", String.class);
            vh_ShardIndex = _l_.findVarHandle(BAchillesHeelConfig.class, "_ShardIndex", int.class);
            vh_ShardCount = _l_.findVarHandle(BAchillesHeelConfig.class, "_ShardCount", int.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getMaxNetPing() {
        if (!isManaged())
            return _MaxNetPing;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _MaxNetPing;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _MaxNetPing;
    }

    public void setMaxNetPing(int _v_) {
        if (!isManaged()) {
            _MaxNetPing = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_MaxNetPing, _v_));
    }

    @Override
    public int getServerProcessTime() {
        if (!isManaged())
            return _ServerProcessTime;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ServerProcessTime;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _ServerProcessTime;
    }

    public void setServerProcessTime(int _v_) {
        if (!isManaged()) {
            _ServerProcessTime = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_ServerProcessTime, _v_));
    }

    @Override
    public int getServerReleaseTimeout() {
        if (!isManaged())
            return _ServerReleaseTimeout;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ServerReleaseTimeout;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _ServerReleaseTimeout;
    }

    public void setServerReleaseTimeout(int _v_) {
        if (!isManaged()) {
            _ServerReleaseTimeout = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_ServerReleaseTimeout, _v_));
    }

    @Override
    public boolean isLeaseEnabled() {
        if (!isManaged())
            return _LeaseEnabled;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _LeaseEnabled;
        var log = (Zeze.Transaction.Logs.LogBool)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _LeaseEnabled;
    }

    public void setLeaseEnabled(boolean _v_) {
        if (!isManaged()) {
            _LeaseEnabled = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBool(this, 4, vh_LeaseEnabled, _v_));
    }

    @Override
    public long getPermissionEpoch() {
        if (!isManaged())
            return _PermissionEpoch;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _PermissionEpoch;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _PermissionEpoch;
    }

    public void setPermissionEpoch(long _v_) {
        if (!isManaged()) {
            _PermissionEpoch = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 5, vh_PermissionEpoch, _v_));
    }

    @Override
    public int getLeaseDurationMs() {
        if (!isManaged())
            return _LeaseDurationMs;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _LeaseDurationMs;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 6);
        return log != null ? log.value : _LeaseDurationMs;
    }

    public void setLeaseDurationMs(int _v_) {
        if (!isManaged()) {
            _LeaseDurationMs = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 6, vh_LeaseDurationMs, _v_));
    }

    @Override
    public int getFenceSlotCount() {
        if (!isManaged())
            return _FenceSlotCount;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _FenceSlotCount;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 7);
        return log != null ? log.value : _FenceSlotCount;
    }

    public void setFenceSlotCount(int _v_) {
        if (!isManaged()) {
            _FenceSlotCount = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 7, vh_FenceSlotCount, _v_));
    }

    @Override
    public String getDeploymentId() {
        if (!isManaged())
            return _DeploymentId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _DeploymentId;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 8);
        return log != null ? log.stringValue() : _DeploymentId;
    }

    public void setDeploymentId(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _DeploymentId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 8, vh_DeploymentId, _v_));
    }

    @Override
    public int getShardIndex() {
        if (!isManaged())
            return _ShardIndex;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ShardIndex;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 9);
        return log != null ? log.value : _ShardIndex;
    }

    public void setShardIndex(int _v_) {
        if (!isManaged()) {
            _ShardIndex = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 9, vh_ShardIndex, _v_));
    }

    @Override
    public int getShardCount() {
        if (!isManaged())
            return _ShardCount;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ShardCount;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 10);
        return log != null ? log.value : _ShardCount;
    }

    public void setShardCount(int _v_) {
        if (!isManaged()) {
            _ShardCount = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 10, vh_ShardCount, _v_));
    }

    public BAchillesHeelConfig() {
        _DeploymentId = "";
    }

    public BAchillesHeelConfig(int _MaxNetPing_, int _ServerProcessTime_, int _ServerReleaseTimeout_, boolean _LeaseEnabled_, long _PermissionEpoch_, int _LeaseDurationMs_, int _FenceSlotCount_, @Nullable String _DeploymentId_, int _ShardIndex_, int _ShardCount_) {
        _MaxNetPing = _MaxNetPing_;
        _ServerProcessTime = _ServerProcessTime_;
        _ServerReleaseTimeout = _ServerReleaseTimeout_;
        _LeaseEnabled = _LeaseEnabled_;
        _PermissionEpoch = _PermissionEpoch_;
        _LeaseDurationMs = _LeaseDurationMs_;
        _FenceSlotCount = _FenceSlotCount_;
        if (_DeploymentId_ == null)
            _DeploymentId_ = "";
        _DeploymentId = _DeploymentId_;
        _ShardIndex = _ShardIndex_;
        _ShardCount = _ShardCount_;
    }

    @Override
    public void reset() {
        setMaxNetPing(0);
        setServerProcessTime(0);
        setServerReleaseTimeout(0);
        setLeaseEnabled(false);
        setPermissionEpoch(0);
        setLeaseDurationMs(0);
        setFenceSlotCount(0);
        setDeploymentId("");
        setShardIndex(0);
        setShardCount(0);
        _unknown_ = null;
    }

    public void assign(BAchillesHeelConfig _o_) {
        if (_o_ == this)
            return;
        setMaxNetPing(_o_.getMaxNetPing());
        setServerProcessTime(_o_.getServerProcessTime());
        setServerReleaseTimeout(_o_.getServerReleaseTimeout());
        setLeaseEnabled(_o_.isLeaseEnabled());
        setPermissionEpoch(_o_.getPermissionEpoch());
        setLeaseDurationMs(_o_.getLeaseDurationMs());
        setFenceSlotCount(_o_.getFenceSlotCount());
        setDeploymentId(_o_.getDeploymentId());
        setShardIndex(_o_.getShardIndex());
        setShardCount(_o_.getShardCount());
        _unknown_ = _o_._unknown_;
    }

    public BAchillesHeelConfig copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BAchillesHeelConfig copy() {
        var _c_ = new BAchillesHeelConfig();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BAchillesHeelConfig _a_, BAchillesHeelConfig _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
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
        _s_.append("Zeze.Builtin.GlobalCoordinatorWithRaft.BAchillesHeelConfig: {\n");
        _s_.append(_i1_).append("MaxNetPing=").append(getMaxNetPing()).append(",\n");
        _s_.append(_i1_).append("ServerProcessTime=").append(getServerProcessTime()).append(",\n");
        _s_.append(_i1_).append("ServerReleaseTimeout=").append(getServerReleaseTimeout()).append(",\n");
        _s_.append(_i1_).append("LeaseEnabled=").append(isLeaseEnabled()).append(",\n");
        _s_.append(_i1_).append("PermissionEpoch=").append(getPermissionEpoch()).append(",\n");
        _s_.append(_i1_).append("LeaseDurationMs=").append(getLeaseDurationMs()).append(",\n");
        _s_.append(_i1_).append("FenceSlotCount=").append(getFenceSlotCount()).append(",\n");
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

    private byte @Nullable [] _unknown_;

    public byte @Nullable [] unknown() {
        return _unknown_;
    }

    public void clearUnknown() {
        _unknown_ = null;
    }

    @Override
    public void encode(ByteBuffer _o_) {
        ByteBuffer _u_ = null;
        var _ua_ = _unknown_;
        var _ui_ = _ua_ != null ? (_u_ = ByteBuffer.Wrap(_ua_)).readUnknownIndex() : Long.MAX_VALUE;
        int _i_ = 0;
        {
            int _x_ = getMaxNetPing();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getServerProcessTime();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getServerReleaseTimeout();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            boolean _x_ = isLeaseEnabled();
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteByte(1);
            }
        }
        {
            long _x_ = getPermissionEpoch();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getLeaseDurationMs();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getFenceSlotCount();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            String _x_ = getDeploymentId();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 8, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            int _x_ = getShardIndex();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 9, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getShardCount();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 10, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        _o_.writeAllUnknownFields(_i_, _ui_, _u_);
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        ByteBuffer _u_ = null;
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            setMaxNetPing(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setMaxNetPing(0);
        if (_i_ == 2) {
            setServerProcessTime(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setServerProcessTime(0);
        if (_i_ == 3) {
            setServerReleaseTimeout(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setServerReleaseTimeout(0);
        if (_i_ == 4) {
            setLeaseEnabled(_o_.ReadBool(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setLeaseEnabled(false);
        if (_i_ == 5) {
            setPermissionEpoch(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setPermissionEpoch(0);
        if (_i_ == 6) {
            setLeaseDurationMs(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setLeaseDurationMs(0);
        if (_i_ == 7) {
            setFenceSlotCount(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setFenceSlotCount(0);
        if (_i_ == 8) {
            setDeploymentId(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDeploymentId("");
        if (_i_ == 9) {
            setShardIndex(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setShardIndex(0);
        if (_i_ == 10) {
            setShardCount(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setShardCount(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BAchillesHeelConfig))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BAchillesHeelConfig)_o_;
        if (getMaxNetPing() != _b_.getMaxNetPing())
            return false;
        if (getServerProcessTime() != _b_.getServerProcessTime())
            return false;
        if (getServerReleaseTimeout() != _b_.getServerReleaseTimeout())
            return false;
        if (isLeaseEnabled() != _b_.isLeaseEnabled())
            return false;
        if (getPermissionEpoch() != _b_.getPermissionEpoch())
            return false;
        if (getLeaseDurationMs() != _b_.getLeaseDurationMs())
            return false;
        if (getFenceSlotCount() != _b_.getFenceSlotCount())
            return false;
        if (!getDeploymentId().equals(_b_.getDeploymentId()))
            return false;
        if (getShardIndex() != _b_.getShardIndex())
            return false;
        if (getShardCount() != _b_.getShardCount())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getMaxNetPing() < 0)
            return true;
        if (getServerProcessTime() < 0)
            return true;
        if (getServerReleaseTimeout() < 0)
            return true;
        if (getPermissionEpoch() < 0)
            return true;
        if (getLeaseDurationMs() < 0)
            return true;
        if (getFenceSlotCount() < 0)
            return true;
        if (getShardIndex() < 0)
            return true;
        if (getShardCount() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _MaxNetPing = _o_.ReadInt(_t_); return true;
        case 2: _ServerProcessTime = _o_.ReadInt(_t_); return true;
        case 3: _ServerReleaseTimeout = _o_.ReadInt(_t_); return true;
        case 4: _LeaseEnabled = _o_.ReadBool(_t_); return true;
        case 5: _PermissionEpoch = _o_.ReadLong(_t_); return true;
        case 6: _LeaseDurationMs = _o_.ReadInt(_t_); return true;
        case 7: _FenceSlotCount = _o_.ReadInt(_t_); return true;
        case 8: _DeploymentId = _o_.ReadString(_t_); return true;
        case 9: _ShardIndex = _o_.ReadInt(_t_); return true;
        case 10: _ShardCount = _o_.ReadInt(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setMaxNetPing(_r_.getInt(_pn_ + "MaxNetPing"));
        setServerProcessTime(_r_.getInt(_pn_ + "ServerProcessTime"));
        setServerReleaseTimeout(_r_.getInt(_pn_ + "ServerReleaseTimeout"));
        setLeaseEnabled(_r_.getBoolean(_pn_ + "LeaseEnabled"));
        setPermissionEpoch(_r_.getLong(_pn_ + "PermissionEpoch"));
        setLeaseDurationMs(_r_.getInt(_pn_ + "LeaseDurationMs"));
        setFenceSlotCount(_r_.getInt(_pn_ + "FenceSlotCount"));
        setDeploymentId(_r_.getString(_pn_ + "DeploymentId"));
        if (getDeploymentId() == null)
            setDeploymentId("");
        setShardIndex(_r_.getInt(_pn_ + "ShardIndex"));
        setShardCount(_r_.getInt(_pn_ + "ShardCount"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "MaxNetPing", getMaxNetPing());
        _s_.appendInt(_pn_ + "ServerProcessTime", getServerProcessTime());
        _s_.appendInt(_pn_ + "ServerReleaseTimeout", getServerReleaseTimeout());
        _s_.appendBoolean(_pn_ + "LeaseEnabled", isLeaseEnabled());
        _s_.appendLong(_pn_ + "PermissionEpoch", getPermissionEpoch());
        _s_.appendInt(_pn_ + "LeaseDurationMs", getLeaseDurationMs());
        _s_.appendInt(_pn_ + "FenceSlotCount", getFenceSlotCount());
        _s_.appendString(_pn_ + "DeploymentId", getDeploymentId());
        _s_.appendInt(_pn_ + "ShardIndex", getShardIndex());
        _s_.appendInt(_pn_ + "ShardCount", getShardCount());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "MaxNetPing", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "ServerProcessTime", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "ServerReleaseTimeout", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "LeaseEnabled", "bool", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "PermissionEpoch", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "LeaseDurationMs", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(7, "FenceSlotCount", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(8, "DeploymentId", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(9, "ShardIndex", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(10, "ShardCount", "int", "", ""));
        return _v_;
    }
}
