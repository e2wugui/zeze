// auto-generated @formatter:off
package Zeze.Builtin.GlobalCoordinatorWithRaft;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BLoginParam extends Zeze.Transaction.Bean implements BLoginParamReadOnly {
    public static final long TYPEID = 7953022222149526418L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BLoginParam.class, TYPEID, BLoginParam::new)
            .field(1, "ServerId", "int")
            .field(2, "GlobalCoordinatorHashIndex", "int")
            .field(3, "DebugMode", "bool")
            .field(4, "InstanceId", "long")
            .field(5, "ExitedInstanceId", "long")
            .field(6, "PermissionEpoch", "long")
            .field(7, "ShardCount", "int")
            .build();

    private int _ServerId;
    private int _GlobalCoordinatorHashIndex;
    private boolean _DebugMode; // 调试模式下不检查Release Timeout,方便单步调试
    private long _InstanceId;
    private long _ExitedInstanceId;
    private long _PermissionEpoch;
    private int _ShardCount;

    private static final java.lang.invoke.VarHandle vh_ServerId;
    private static final java.lang.invoke.VarHandle vh_GlobalCoordinatorHashIndex;
    private static final java.lang.invoke.VarHandle vh_DebugMode;
    private static final java.lang.invoke.VarHandle vh_InstanceId;
    private static final java.lang.invoke.VarHandle vh_ExitedInstanceId;
    private static final java.lang.invoke.VarHandle vh_PermissionEpoch;
    private static final java.lang.invoke.VarHandle vh_ShardCount;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_ServerId = _l_.findVarHandle(BLoginParam.class, "_ServerId", int.class);
            vh_GlobalCoordinatorHashIndex = _l_.findVarHandle(BLoginParam.class, "_GlobalCoordinatorHashIndex", int.class);
            vh_DebugMode = _l_.findVarHandle(BLoginParam.class, "_DebugMode", boolean.class);
            vh_InstanceId = _l_.findVarHandle(BLoginParam.class, "_InstanceId", long.class);
            vh_ExitedInstanceId = _l_.findVarHandle(BLoginParam.class, "_ExitedInstanceId", long.class);
            vh_PermissionEpoch = _l_.findVarHandle(BLoginParam.class, "_PermissionEpoch", long.class);
            vh_ShardCount = _l_.findVarHandle(BLoginParam.class, "_ShardCount", int.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getServerId() {
        if (!isManaged())
            return _ServerId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ServerId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _ServerId;
    }

    public void setServerId(int _v_) {
        if (!isManaged()) {
            _ServerId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_ServerId, _v_));
    }

    @Override
    public int getGlobalCoordinatorHashIndex() {
        if (!isManaged())
            return _GlobalCoordinatorHashIndex;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _GlobalCoordinatorHashIndex;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _GlobalCoordinatorHashIndex;
    }

    public void setGlobalCoordinatorHashIndex(int _v_) {
        if (!isManaged()) {
            _GlobalCoordinatorHashIndex = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_GlobalCoordinatorHashIndex, _v_));
    }

    @Override
    public boolean isDebugMode() {
        if (!isManaged())
            return _DebugMode;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _DebugMode;
        var log = (Zeze.Transaction.Logs.LogBool)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _DebugMode;
    }

    public void setDebugMode(boolean _v_) {
        if (!isManaged()) {
            _DebugMode = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBool(this, 3, vh_DebugMode, _v_));
    }

    @Override
    public long getInstanceId() {
        if (!isManaged())
            return _InstanceId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _InstanceId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _InstanceId;
    }

    public void setInstanceId(long _v_) {
        if (!isManaged()) {
            _InstanceId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 4, vh_InstanceId, _v_));
    }

    @Override
    public long getExitedInstanceId() {
        if (!isManaged())
            return _ExitedInstanceId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ExitedInstanceId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _ExitedInstanceId;
    }

    public void setExitedInstanceId(long _v_) {
        if (!isManaged()) {
            _ExitedInstanceId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 5, vh_ExitedInstanceId, _v_));
    }

    @Override
    public long getPermissionEpoch() {
        if (!isManaged())
            return _PermissionEpoch;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _PermissionEpoch;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 6);
        return log != null ? log.value : _PermissionEpoch;
    }

    public void setPermissionEpoch(long _v_) {
        if (!isManaged()) {
            _PermissionEpoch = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 6, vh_PermissionEpoch, _v_));
    }

    @Override
    public int getShardCount() {
        if (!isManaged())
            return _ShardCount;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ShardCount;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 7);
        return log != null ? log.value : _ShardCount;
    }

    public void setShardCount(int _v_) {
        if (!isManaged()) {
            _ShardCount = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 7, vh_ShardCount, _v_));
    }

    public BLoginParam() {
    }

    public BLoginParam(int _ServerId_, int _GlobalCoordinatorHashIndex_, boolean _DebugMode_, long _InstanceId_, long _ExitedInstanceId_, long _PermissionEpoch_, int _ShardCount_) {
        _ServerId = _ServerId_;
        _GlobalCoordinatorHashIndex = _GlobalCoordinatorHashIndex_;
        _DebugMode = _DebugMode_;
        _InstanceId = _InstanceId_;
        _ExitedInstanceId = _ExitedInstanceId_;
        _PermissionEpoch = _PermissionEpoch_;
        _ShardCount = _ShardCount_;
    }

    @Override
    public void reset() {
        setServerId(0);
        setGlobalCoordinatorHashIndex(0);
        setDebugMode(false);
        setInstanceId(0);
        setExitedInstanceId(0);
        setPermissionEpoch(0);
        setShardCount(0);
        _unknown_ = null;
    }

    public void assign(BLoginParam _o_) {
        if (_o_ == this)
            return;
        setServerId(_o_.getServerId());
        setGlobalCoordinatorHashIndex(_o_.getGlobalCoordinatorHashIndex());
        setDebugMode(_o_.isDebugMode());
        setInstanceId(_o_.getInstanceId());
        setExitedInstanceId(_o_.getExitedInstanceId());
        setPermissionEpoch(_o_.getPermissionEpoch());
        setShardCount(_o_.getShardCount());
        _unknown_ = _o_._unknown_;
    }

    public BLoginParam copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BLoginParam copy() {
        var _c_ = new BLoginParam();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BLoginParam _a_, BLoginParam _b_) {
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
        _s_.append("Zeze.Builtin.GlobalCoordinatorWithRaft.BLoginParam: {\n");
        _s_.append(_i1_).append("ServerId=").append(getServerId()).append(",\n");
        _s_.append(_i1_).append("GlobalCoordinatorHashIndex=").append(getGlobalCoordinatorHashIndex()).append(",\n");
        _s_.append(_i1_).append("DebugMode=").append(isDebugMode()).append(",\n");
        _s_.append(_i1_).append("InstanceId=").append(getInstanceId()).append(",\n");
        _s_.append(_i1_).append("ExitedInstanceId=").append(getExitedInstanceId()).append(",\n");
        _s_.append(_i1_).append("PermissionEpoch=").append(getPermissionEpoch()).append(",\n");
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
            int _x_ = getServerId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getGlobalCoordinatorHashIndex();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            boolean _x_ = isDebugMode();
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteByte(1);
            }
        }
        {
            long _x_ = getInstanceId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getExitedInstanceId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getPermissionEpoch();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getShardCount();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.INTEGER);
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
            setServerId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setServerId(0);
        if (_i_ == 2) {
            setGlobalCoordinatorHashIndex(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setGlobalCoordinatorHashIndex(0);
        if (_i_ == 3) {
            setDebugMode(_o_.ReadBool(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDebugMode(false);
        if (_i_ == 4) {
            setInstanceId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setInstanceId(0);
        if (_i_ == 5) {
            setExitedInstanceId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setExitedInstanceId(0);
        if (_i_ == 6) {
            setPermissionEpoch(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setPermissionEpoch(0);
        if (_i_ == 7) {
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
        if (!(_o_ instanceof BLoginParam))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BLoginParam)_o_;
        if (getServerId() != _b_.getServerId())
            return false;
        if (getGlobalCoordinatorHashIndex() != _b_.getGlobalCoordinatorHashIndex())
            return false;
        if (isDebugMode() != _b_.isDebugMode())
            return false;
        if (getInstanceId() != _b_.getInstanceId())
            return false;
        if (getExitedInstanceId() != _b_.getExitedInstanceId())
            return false;
        if (getPermissionEpoch() != _b_.getPermissionEpoch())
            return false;
        if (getShardCount() != _b_.getShardCount())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getServerId() < 0)
            return true;
        if (getGlobalCoordinatorHashIndex() < 0)
            return true;
        if (getInstanceId() < 0)
            return true;
        if (getExitedInstanceId() < 0)
            return true;
        if (getPermissionEpoch() < 0)
            return true;
        if (getShardCount() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _ServerId = _o_.ReadInt(_t_); return true;
        case 2: _GlobalCoordinatorHashIndex = _o_.ReadInt(_t_); return true;
        case 3: _DebugMode = _o_.ReadBool(_t_); return true;
        case 4: _InstanceId = _o_.ReadLong(_t_); return true;
        case 5: _ExitedInstanceId = _o_.ReadLong(_t_); return true;
        case 6: _PermissionEpoch = _o_.ReadLong(_t_); return true;
        case 7: _ShardCount = _o_.ReadInt(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setServerId(_r_.getInt(_pn_ + "ServerId"));
        setGlobalCoordinatorHashIndex(_r_.getInt(_pn_ + "GlobalCoordinatorHashIndex"));
        setDebugMode(_r_.getBoolean(_pn_ + "DebugMode"));
        setInstanceId(_r_.getLong(_pn_ + "InstanceId"));
        setExitedInstanceId(_r_.getLong(_pn_ + "ExitedInstanceId"));
        setPermissionEpoch(_r_.getLong(_pn_ + "PermissionEpoch"));
        setShardCount(_r_.getInt(_pn_ + "ShardCount"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "ServerId", getServerId());
        _s_.appendInt(_pn_ + "GlobalCoordinatorHashIndex", getGlobalCoordinatorHashIndex());
        _s_.appendBoolean(_pn_ + "DebugMode", isDebugMode());
        _s_.appendLong(_pn_ + "InstanceId", getInstanceId());
        _s_.appendLong(_pn_ + "ExitedInstanceId", getExitedInstanceId());
        _s_.appendLong(_pn_ + "PermissionEpoch", getPermissionEpoch());
        _s_.appendInt(_pn_ + "ShardCount", getShardCount());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "ServerId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "GlobalCoordinatorHashIndex", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "DebugMode", "bool", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "InstanceId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "ExitedInstanceId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "PermissionEpoch", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(7, "ShardCount", "int", "", ""));
        return _v_;
    }
}
