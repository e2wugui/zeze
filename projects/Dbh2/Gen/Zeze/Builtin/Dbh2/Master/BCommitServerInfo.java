// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

// CommitServer 注册与客户端自动发现协议（方案 B：Master 维护活跃协调器视图并实时推送）
@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BCommitServerInfo extends Zeze.Transaction.Bean implements BCommitServerInfoReadOnly {
    public static final long TYPEID = -1963860802411768794L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BCommitServerInfo.class, TYPEID, BCommitServerInfo::new).data(Data.class, Data::new)
            .field(1, "Host", "string")
            .field(2, "Port", "int")
            .field(3, "Draining", "bool")
            .build();

    private String _Host;
    private int _Port;
    private boolean _Draining;

    private static final java.lang.invoke.VarHandle vh_Host;
    private static final java.lang.invoke.VarHandle vh_Port;
    private static final java.lang.invoke.VarHandle vh_Draining;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_Host = _l_.findVarHandle(BCommitServerInfo.class, "_Host", String.class);
            vh_Port = _l_.findVarHandle(BCommitServerInfo.class, "_Port", int.class);
            vh_Draining = _l_.findVarHandle(BCommitServerInfo.class, "_Draining", boolean.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public String getHost() {
        if (!isManaged())
            return _Host;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Host;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 1);
        return log != null ? log.stringValue() : _Host;
    }

    public void setHost(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Host = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 1, vh_Host, _v_));
    }

    @Override
    public int getPort() {
        if (!isManaged())
            return _Port;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Port;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _Port;
    }

    public void setPort(int _v_) {
        if (!isManaged()) {
            _Port = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_Port, _v_));
    }

    @Override
    public boolean isDraining() {
        if (!isManaged())
            return _Draining;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Draining;
        var log = (Zeze.Transaction.Logs.LogBool)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _Draining;
    }

    public void setDraining(boolean _v_) {
        if (!isManaged()) {
            _Draining = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBool(this, 3, vh_Draining, _v_));
    }

    public BCommitServerInfo() {
        _Host = "";
    }

    public BCommitServerInfo(@Nullable String _Host_, int _Port_, boolean _Draining_) {
        if (_Host_ == null)
            _Host_ = "";
        _Host = _Host_;
        _Port = _Port_;
        _Draining = _Draining_;
    }

    @Override
    public void reset() {
        setHost("");
        setPort(0);
        setDraining(false);
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data)_o_);
    }

    public void assign(BCommitServerInfo.Data _o_) {
        setHost(_o_._Host);
        setPort(_o_._Port);
        setDraining(_o_._Draining);
        _unknown_ = null;
    }

    public void assign(BCommitServerInfo _o_) {
        if (_o_ == this)
            return;
        setHost(_o_.getHost());
        setPort(_o_.getPort());
        setDraining(_o_.isDraining());
        _unknown_ = _o_._unknown_;
    }

    public BCommitServerInfo copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BCommitServerInfo copy() {
        var _c_ = new BCommitServerInfo();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BCommitServerInfo _a_, BCommitServerInfo _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.Master.BCommitServerInfo: {\n");
        _s_.append(_i1_).append("Host=").append(getHost()).append(",\n");
        _s_.append(_i1_).append("Port=").append(getPort()).append(",\n");
        _s_.append(_i1_).append("Draining=").append(isDraining()).append('\n');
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
            String _x_ = getHost();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            int _x_ = getPort();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            boolean _x_ = isDraining();
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteByte(1);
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
            setHost(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setHost("");
        if (_i_ == 2) {
            setPort(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setPort(0);
        if (_i_ == 3) {
            setDraining(_o_.ReadBool(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDraining(false);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BCommitServerInfo))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BCommitServerInfo)_o_;
        if (!getHost().equals(_b_.getHost()))
            return false;
        if (getPort() != _b_.getPort())
            return false;
        if (isDraining() != _b_.isDraining())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getPort() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Host = _o_.ReadString(_t_); return true;
        case 2: _Port = _o_.ReadInt(_t_); return true;
        case 3: _Draining = _o_.ReadBool(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setHost(_r_.getString(_pn_ + "Host"));
        if (getHost() == null)
            setHost("");
        setPort(_r_.getInt(_pn_ + "Port"));
        setDraining(_r_.getBoolean(_pn_ + "Draining"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "Host", getHost());
        _s_.appendInt(_pn_ + "Port", getPort());
        _s_.appendBoolean(_pn_ + "Draining", isDraining());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Host", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Port", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Draining", "bool", "", ""));
        return _v_;
    }

// CommitServer 注册与客户端自动发现协议（方案 B：Master 维护活跃协调器视图并实时推送）
@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = -1963860802411768794L;

    private String _Host;
    private int _Port;
    private boolean _Draining;

    public String getHost() {
        return _Host;
    }

    public void setHost(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Host = _v_;
    }

    public int getPort() {
        return _Port;
    }

    public void setPort(int _v_) {
        _Port = _v_;
    }

    public boolean isDraining() {
        return _Draining;
    }

    public void setDraining(boolean _v_) {
        _Draining = _v_;
    }

    public Data() {
        _Host = "";
    }

    public Data(@Nullable String _Host_, int _Port_, boolean _Draining_) {
        if (_Host_ == null)
            _Host_ = "";
        _Host = _Host_;
        _Port = _Port_;
        _Draining = _Draining_;
    }

    @Override
    public void reset() {
        _Host = "";
        _Port = 0;
        _Draining = false;
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BCommitServerInfo toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.Master.BCommitServerInfo();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BCommitServerInfo)_o_);
    }

    public void assign(BCommitServerInfo _o_) {
        _Host = _o_.getHost();
        _Port = _o_.getPort();
        _Draining = _o_.isDraining();
    }

    public void assign(BCommitServerInfo.Data _o_) {
        if (_o_ == this)
            return;
        _Host = _o_._Host;
        _Port = _o_._Port;
        _Draining = _o_._Draining;
    }

    @Override
    public BCommitServerInfo.Data copy() {
        var _c_ = new BCommitServerInfo.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BCommitServerInfo.Data _a_, BCommitServerInfo.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BCommitServerInfo.Data clone() {
        return (BCommitServerInfo.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.Master.BCommitServerInfo: {\n");
        _s_.append(_i1_).append("Host=").append(_Host).append(",\n");
        _s_.append(_i1_).append("Port=").append(_Port).append(",\n");
        _s_.append(_i1_).append("Draining=").append(_Draining).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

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
            String _x_ = _Host;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            int _x_ = _Port;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            boolean _x_ = _Draining;
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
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
            _Host = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Host = "";
        if (_i_ == 2) {
            _Port = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Port = 0;
        if (_i_ == 3) {
            _Draining = _o_.ReadBool(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Draining = false;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BCommitServerInfo.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BCommitServerInfo.Data)_o_;
        if (!_Host.equals(_b_._Host))
            return false;
        if (_Port != _b_._Port)
            return false;
        if (_Draining != _b_._Draining)
            return false;
        return true;
    }
}
}
