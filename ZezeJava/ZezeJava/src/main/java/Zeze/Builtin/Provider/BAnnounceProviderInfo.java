// auto-generated @formatter:off
package Zeze.Builtin.Provider;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

// gs to link
@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BAnnounceProviderInfo extends Zeze.Transaction.Bean implements BAnnounceProviderInfoReadOnly {
    public static final long TYPEID = 4964769950995033065L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BAnnounceProviderInfo.class, TYPEID, BAnnounceProviderInfo::new).data(Data.class, Data::new)
            .field(1, "ServiceNamePrefix", "string")
            .field(2, "ServiceIdentity", "string")
            .field(3, "ProviderDirectIp", "string")
            .field(4, "ProviderDirectPort", "int")
            .field(5, "AppVersion", "long")
            .field(6, "DisableChoice", "bool")
            .build();

    private String _ServiceNamePrefix;
    private String _ServiceIdentity;
    private String _ProviderDirectIp;
    private int _ProviderDirectPort;
    private long _AppVersion; // 4段版本号(a.b.c.d),从高到低依次占16位,a位不兼容,b位向后兼容,c和d前后兼容
    private boolean _DisableChoice;

    private static final java.lang.invoke.VarHandle vh_ServiceNamePrefix;
    private static final java.lang.invoke.VarHandle vh_ServiceIdentity;
    private static final java.lang.invoke.VarHandle vh_ProviderDirectIp;
    private static final java.lang.invoke.VarHandle vh_ProviderDirectPort;
    private static final java.lang.invoke.VarHandle vh_AppVersion;
    private static final java.lang.invoke.VarHandle vh_DisableChoice;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_ServiceNamePrefix = _l_.findVarHandle(BAnnounceProviderInfo.class, "_ServiceNamePrefix", String.class);
            vh_ServiceIdentity = _l_.findVarHandle(BAnnounceProviderInfo.class, "_ServiceIdentity", String.class);
            vh_ProviderDirectIp = _l_.findVarHandle(BAnnounceProviderInfo.class, "_ProviderDirectIp", String.class);
            vh_ProviderDirectPort = _l_.findVarHandle(BAnnounceProviderInfo.class, "_ProviderDirectPort", int.class);
            vh_AppVersion = _l_.findVarHandle(BAnnounceProviderInfo.class, "_AppVersion", long.class);
            vh_DisableChoice = _l_.findVarHandle(BAnnounceProviderInfo.class, "_DisableChoice", boolean.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public String getServiceNamePrefix() {
        if (!isManaged())
            return _ServiceNamePrefix;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ServiceNamePrefix;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 1);
        return log != null ? log.stringValue() : _ServiceNamePrefix;
    }

    public void setServiceNamePrefix(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _ServiceNamePrefix = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 1, vh_ServiceNamePrefix, _v_));
    }

    @Override
    public String getServiceIdentity() {
        if (!isManaged())
            return _ServiceIdentity;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ServiceIdentity;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 2);
        return log != null ? log.stringValue() : _ServiceIdentity;
    }

    public void setServiceIdentity(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _ServiceIdentity = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 2, vh_ServiceIdentity, _v_));
    }

    @Override
    public String getProviderDirectIp() {
        if (!isManaged())
            return _ProviderDirectIp;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ProviderDirectIp;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 3);
        return log != null ? log.stringValue() : _ProviderDirectIp;
    }

    public void setProviderDirectIp(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _ProviderDirectIp = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 3, vh_ProviderDirectIp, _v_));
    }

    @Override
    public int getProviderDirectPort() {
        if (!isManaged())
            return _ProviderDirectPort;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ProviderDirectPort;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _ProviderDirectPort;
    }

    public void setProviderDirectPort(int _v_) {
        if (!isManaged()) {
            _ProviderDirectPort = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 4, vh_ProviderDirectPort, _v_));
    }

    @Override
    public long getAppVersion() {
        if (!isManaged())
            return _AppVersion;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _AppVersion;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _AppVersion;
    }

    public void setAppVersion(long _v_) {
        if (!isManaged()) {
            _AppVersion = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 5, vh_AppVersion, _v_));
    }

    @Override
    public boolean isDisableChoice() {
        if (!isManaged())
            return _DisableChoice;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _DisableChoice;
        var log = (Zeze.Transaction.Logs.LogBool)_t_.getLog(objectId() + 6);
        return log != null ? log.value : _DisableChoice;
    }

    public void setDisableChoice(boolean _v_) {
        if (!isManaged()) {
            _DisableChoice = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBool(this, 6, vh_DisableChoice, _v_));
    }

    public BAnnounceProviderInfo() {
        _ServiceNamePrefix = "";
        _ServiceIdentity = "";
        _ProviderDirectIp = "";
    }

    public BAnnounceProviderInfo(@Nullable String _ServiceNamePrefix_, @Nullable String _ServiceIdentity_, @Nullable String _ProviderDirectIp_, int _ProviderDirectPort_, long _AppVersion_, boolean _DisableChoice_) {
        if (_ServiceNamePrefix_ == null)
            _ServiceNamePrefix_ = "";
        _ServiceNamePrefix = _ServiceNamePrefix_;
        if (_ServiceIdentity_ == null)
            _ServiceIdentity_ = "";
        _ServiceIdentity = _ServiceIdentity_;
        if (_ProviderDirectIp_ == null)
            _ProviderDirectIp_ = "";
        _ProviderDirectIp = _ProviderDirectIp_;
        _ProviderDirectPort = _ProviderDirectPort_;
        _AppVersion = _AppVersion_;
        _DisableChoice = _DisableChoice_;
    }

    @Override
    public void reset() {
        setServiceNamePrefix("");
        setServiceIdentity("");
        setProviderDirectIp("");
        setProviderDirectPort(0);
        setAppVersion(0);
        setDisableChoice(false);
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Provider.BAnnounceProviderInfo.Data toData() {
        var _d_ = new Zeze.Builtin.Provider.BAnnounceProviderInfo.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Provider.BAnnounceProviderInfo.Data)_o_);
    }

    public void assign(BAnnounceProviderInfo.Data _o_) {
        setServiceNamePrefix(_o_._ServiceNamePrefix);
        setServiceIdentity(_o_._ServiceIdentity);
        setProviderDirectIp(_o_._ProviderDirectIp);
        setProviderDirectPort(_o_._ProviderDirectPort);
        setAppVersion(_o_._AppVersion);
        setDisableChoice(_o_._DisableChoice);
        _unknown_ = null;
    }

    public void assign(BAnnounceProviderInfo _o_) {
        if (_o_ == this)
            return;
        setServiceNamePrefix(_o_.getServiceNamePrefix());
        setServiceIdentity(_o_.getServiceIdentity());
        setProviderDirectIp(_o_.getProviderDirectIp());
        setProviderDirectPort(_o_.getProviderDirectPort());
        setAppVersion(_o_.getAppVersion());
        setDisableChoice(_o_.isDisableChoice());
        _unknown_ = _o_._unknown_;
    }

    public BAnnounceProviderInfo copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BAnnounceProviderInfo copy() {
        var _c_ = new BAnnounceProviderInfo();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BAnnounceProviderInfo _a_, BAnnounceProviderInfo _b_) {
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
        _s_.append("Zeze.Builtin.Provider.BAnnounceProviderInfo: {\n");
        _s_.append(_i1_).append("ServiceNamePrefix=").append(getServiceNamePrefix()).append(",\n");
        _s_.append(_i1_).append("ServiceIdentity=").append(getServiceIdentity()).append(",\n");
        _s_.append(_i1_).append("ProviderDirectIp=").append(getProviderDirectIp()).append(",\n");
        _s_.append(_i1_).append("ProviderDirectPort=").append(getProviderDirectPort()).append(",\n");
        _s_.append(_i1_).append("AppVersion=").append(getAppVersion()).append(",\n");
        _s_.append(_i1_).append("DisableChoice=").append(isDisableChoice()).append('\n');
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
            String _x_ = getServiceNamePrefix();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = getServiceIdentity();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = getProviderDirectIp();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            int _x_ = getProviderDirectPort();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getAppVersion();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            boolean _x_ = isDisableChoice();
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.INTEGER);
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
            setServiceNamePrefix(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setServiceNamePrefix("");
        if (_i_ == 2) {
            setServiceIdentity(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setServiceIdentity("");
        if (_i_ == 3) {
            setProviderDirectIp(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setProviderDirectIp("");
        if (_i_ == 4) {
            setProviderDirectPort(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setProviderDirectPort(0);
        if (_i_ == 5) {
            setAppVersion(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setAppVersion(0);
        if (_i_ == 6) {
            setDisableChoice(_o_.ReadBool(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDisableChoice(false);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BAnnounceProviderInfo))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BAnnounceProviderInfo)_o_;
        if (!getServiceNamePrefix().equals(_b_.getServiceNamePrefix()))
            return false;
        if (!getServiceIdentity().equals(_b_.getServiceIdentity()))
            return false;
        if (!getProviderDirectIp().equals(_b_.getProviderDirectIp()))
            return false;
        if (getProviderDirectPort() != _b_.getProviderDirectPort())
            return false;
        if (getAppVersion() != _b_.getAppVersion())
            return false;
        if (isDisableChoice() != _b_.isDisableChoice())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getProviderDirectPort() < 0)
            return true;
        if (getAppVersion() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _ServiceNamePrefix = _o_.ReadString(_t_); return true;
        case 2: _ServiceIdentity = _o_.ReadString(_t_); return true;
        case 3: _ProviderDirectIp = _o_.ReadString(_t_); return true;
        case 4: _ProviderDirectPort = _o_.ReadInt(_t_); return true;
        case 5: _AppVersion = _o_.ReadLong(_t_); return true;
        case 6: _DisableChoice = _o_.ReadBool(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setServiceNamePrefix(_r_.getString(_pn_ + "ServiceNamePrefix"));
        if (getServiceNamePrefix() == null)
            setServiceNamePrefix("");
        setServiceIdentity(_r_.getString(_pn_ + "ServiceIdentity"));
        if (getServiceIdentity() == null)
            setServiceIdentity("");
        setProviderDirectIp(_r_.getString(_pn_ + "ProviderDirectIp"));
        if (getProviderDirectIp() == null)
            setProviderDirectIp("");
        setProviderDirectPort(_r_.getInt(_pn_ + "ProviderDirectPort"));
        setAppVersion(_r_.getLong(_pn_ + "AppVersion"));
        setDisableChoice(_r_.getBoolean(_pn_ + "DisableChoice"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "ServiceNamePrefix", getServiceNamePrefix());
        _s_.appendString(_pn_ + "ServiceIdentity", getServiceIdentity());
        _s_.appendString(_pn_ + "ProviderDirectIp", getProviderDirectIp());
        _s_.appendInt(_pn_ + "ProviderDirectPort", getProviderDirectPort());
        _s_.appendLong(_pn_ + "AppVersion", getAppVersion());
        _s_.appendBoolean(_pn_ + "DisableChoice", isDisableChoice());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "ServiceNamePrefix", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "ServiceIdentity", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "ProviderDirectIp", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "ProviderDirectPort", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "AppVersion", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "DisableChoice", "bool", "", ""));
        return _v_;
    }

// gs to link
@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 4964769950995033065L;

    private String _ServiceNamePrefix;
    private String _ServiceIdentity;
    private String _ProviderDirectIp;
    private int _ProviderDirectPort;
    private long _AppVersion; // 4段版本号(a.b.c.d),从高到低依次占16位,a位不兼容,b位向后兼容,c和d前后兼容
    private boolean _DisableChoice;

    public String getServiceNamePrefix() {
        return _ServiceNamePrefix;
    }

    public void setServiceNamePrefix(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _ServiceNamePrefix = _v_;
    }

    public String getServiceIdentity() {
        return _ServiceIdentity;
    }

    public void setServiceIdentity(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _ServiceIdentity = _v_;
    }

    public String getProviderDirectIp() {
        return _ProviderDirectIp;
    }

    public void setProviderDirectIp(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _ProviderDirectIp = _v_;
    }

    public int getProviderDirectPort() {
        return _ProviderDirectPort;
    }

    public void setProviderDirectPort(int _v_) {
        _ProviderDirectPort = _v_;
    }

    public long getAppVersion() {
        return _AppVersion;
    }

    public void setAppVersion(long _v_) {
        _AppVersion = _v_;
    }

    public boolean isDisableChoice() {
        return _DisableChoice;
    }

    public void setDisableChoice(boolean _v_) {
        _DisableChoice = _v_;
    }

    public Data() {
        _ServiceNamePrefix = "";
        _ServiceIdentity = "";
        _ProviderDirectIp = "";
    }

    public Data(@Nullable String _ServiceNamePrefix_, @Nullable String _ServiceIdentity_, @Nullable String _ProviderDirectIp_, int _ProviderDirectPort_, long _AppVersion_, boolean _DisableChoice_) {
        if (_ServiceNamePrefix_ == null)
            _ServiceNamePrefix_ = "";
        _ServiceNamePrefix = _ServiceNamePrefix_;
        if (_ServiceIdentity_ == null)
            _ServiceIdentity_ = "";
        _ServiceIdentity = _ServiceIdentity_;
        if (_ProviderDirectIp_ == null)
            _ProviderDirectIp_ = "";
        _ProviderDirectIp = _ProviderDirectIp_;
        _ProviderDirectPort = _ProviderDirectPort_;
        _AppVersion = _AppVersion_;
        _DisableChoice = _DisableChoice_;
    }

    @Override
    public void reset() {
        _ServiceNamePrefix = "";
        _ServiceIdentity = "";
        _ProviderDirectIp = "";
        _ProviderDirectPort = 0;
        _AppVersion = 0;
        _DisableChoice = false;
    }

    @Override
    public Zeze.Builtin.Provider.BAnnounceProviderInfo toBean() {
        var _b_ = new Zeze.Builtin.Provider.BAnnounceProviderInfo();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BAnnounceProviderInfo)_o_);
    }

    public void assign(BAnnounceProviderInfo _o_) {
        _ServiceNamePrefix = _o_.getServiceNamePrefix();
        _ServiceIdentity = _o_.getServiceIdentity();
        _ProviderDirectIp = _o_.getProviderDirectIp();
        _ProviderDirectPort = _o_.getProviderDirectPort();
        _AppVersion = _o_.getAppVersion();
        _DisableChoice = _o_.isDisableChoice();
    }

    public void assign(BAnnounceProviderInfo.Data _o_) {
        if (_o_ == this)
            return;
        _ServiceNamePrefix = _o_._ServiceNamePrefix;
        _ServiceIdentity = _o_._ServiceIdentity;
        _ProviderDirectIp = _o_._ProviderDirectIp;
        _ProviderDirectPort = _o_._ProviderDirectPort;
        _AppVersion = _o_._AppVersion;
        _DisableChoice = _o_._DisableChoice;
    }

    @Override
    public BAnnounceProviderInfo.Data copy() {
        var _c_ = new BAnnounceProviderInfo.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BAnnounceProviderInfo.Data _a_, BAnnounceProviderInfo.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BAnnounceProviderInfo.Data clone() {
        return (BAnnounceProviderInfo.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Provider.BAnnounceProviderInfo: {\n");
        _s_.append(_i1_).append("ServiceNamePrefix=").append(_ServiceNamePrefix).append(",\n");
        _s_.append(_i1_).append("ServiceIdentity=").append(_ServiceIdentity).append(",\n");
        _s_.append(_i1_).append("ProviderDirectIp=").append(_ProviderDirectIp).append(",\n");
        _s_.append(_i1_).append("ProviderDirectPort=").append(_ProviderDirectPort).append(",\n");
        _s_.append(_i1_).append("AppVersion=").append(_AppVersion).append(",\n");
        _s_.append(_i1_).append("DisableChoice=").append(_DisableChoice).append('\n');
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
            String _x_ = _ServiceNamePrefix;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = _ServiceIdentity;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = _ProviderDirectIp;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            int _x_ = _ProviderDirectPort;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = _AppVersion;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            boolean _x_ = _DisableChoice;
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.INTEGER);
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
            _ServiceNamePrefix = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ServiceNamePrefix = "";
        if (_i_ == 2) {
            _ServiceIdentity = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ServiceIdentity = "";
        if (_i_ == 3) {
            _ProviderDirectIp = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ProviderDirectIp = "";
        if (_i_ == 4) {
            _ProviderDirectPort = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ProviderDirectPort = 0;
        if (_i_ == 5) {
            _AppVersion = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _AppVersion = 0;
        if (_i_ == 6) {
            _DisableChoice = _o_.ReadBool(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _DisableChoice = false;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BAnnounceProviderInfo.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BAnnounceProviderInfo.Data)_o_;
        if (!_ServiceNamePrefix.equals(_b_._ServiceNamePrefix))
            return false;
        if (!_ServiceIdentity.equals(_b_._ServiceIdentity))
            return false;
        if (!_ProviderDirectIp.equals(_b_._ProviderDirectIp))
            return false;
        if (_ProviderDirectPort != _b_._ProviderDirectPort)
            return false;
        if (_AppVersion != _b_._AppVersion)
            return false;
        if (_DisableChoice != _b_._DisableChoice)
            return false;
        return true;
    }
}
}
