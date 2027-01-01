// auto-generated @formatter:off
package Zeze.Builtin.Zoker;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BCloseFile extends Zeze.Transaction.Bean implements BCloseFileReadOnly {
    public static final long TYPEID = 5018222612881627001L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BCloseFile.class, TYPEID, BCloseFile::new, Data.class, Data::new)
            .field(1, "ServiceName", "string")
            .field(2, "FileName", "string")
            .field(3, "Md5", "binary")
            .build();

    private String _ServiceName;
    private String _FileName;
    private Zeze.Net.Binary _Md5;

    private static final java.lang.invoke.VarHandle vh_ServiceName;
    private static final java.lang.invoke.VarHandle vh_FileName;
    private static final java.lang.invoke.VarHandle vh_Md5;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_ServiceName = _l_.findVarHandle(BCloseFile.class, "_ServiceName", String.class);
            vh_FileName = _l_.findVarHandle(BCloseFile.class, "_FileName", String.class);
            vh_Md5 = _l_.findVarHandle(BCloseFile.class, "_Md5", Zeze.Net.Binary.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public String getServiceName() {
        if (!isManaged())
            return _ServiceName;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ServiceName;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 1);
        return log != null ? log.stringValue() : _ServiceName;
    }

    public void setServiceName(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _ServiceName = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 1, vh_ServiceName, _v_));
    }

    @Override
    public String getFileName() {
        if (!isManaged())
            return _FileName;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _FileName;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 2);
        return log != null ? log.stringValue() : _FileName;
    }

    public void setFileName(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _FileName = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 2, vh_FileName, _v_));
    }

    @Override
    public Zeze.Net.Binary getMd5() {
        if (!isManaged())
            return _Md5;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Md5;
        var log = (Zeze.Transaction.Logs.LogBinary)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _Md5;
    }

    public void setMd5(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Md5 = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBinary(this, 3, vh_Md5, _v_));
    }

    public BCloseFile() {
        _ServiceName = "";
        _FileName = "";
        _Md5 = Zeze.Net.Binary.Empty;
    }

    public BCloseFile(@Nullable String _ServiceName_, @Nullable String _FileName_, Zeze.Net.@Nullable Binary _Md5_) {
        if (_ServiceName_ == null)
            _ServiceName_ = "";
        _ServiceName = _ServiceName_;
        if (_FileName_ == null)
            _FileName_ = "";
        _FileName = _FileName_;
        if (_Md5_ == null)
            _Md5_ = Zeze.Net.Binary.Empty;
        _Md5 = _Md5_;
    }

    @Override
    public void reset() {
        setServiceName("");
        setFileName("");
        setMd5(Zeze.Net.Binary.Empty);
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Zoker.BCloseFile.Data toData() {
        var _d_ = new Zeze.Builtin.Zoker.BCloseFile.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Zoker.BCloseFile.Data)_o_);
    }

    public void assign(BCloseFile.Data _o_) {
        setServiceName(_o_._ServiceName);
        setFileName(_o_._FileName);
        setMd5(_o_._Md5);
        _unknown_ = null;
    }

    public void assign(BCloseFile _o_) {
        if (_o_ == this)
            return;
        setServiceName(_o_.getServiceName());
        setFileName(_o_.getFileName());
        setMd5(_o_.getMd5());
        _unknown_ = _o_._unknown_;
    }

    public BCloseFile copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BCloseFile copy() {
        var _c_ = new BCloseFile();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BCloseFile _a_, BCloseFile _b_) {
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
        _s_.append("Zeze.Builtin.Zoker.BCloseFile: {\n");
        _s_.append(_i1_).append("ServiceName=").append(getServiceName()).append(",\n");
        _s_.append(_i1_).append("FileName=").append(getFileName()).append(",\n");
        _s_.append(_i1_).append("Md5=").append(getMd5()).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_.get(getMd5().size());
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_.record(_s_, getMd5().size());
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
            String _x_ = getServiceName();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = getFileName();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            var _x_ = getMd5();
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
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
            setServiceName(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setServiceName("");
        if (_i_ == 2) {
            setFileName(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setFileName("");
        if (_i_ == 3) {
            setMd5(_o_.ReadBinary(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setMd5(Zeze.Net.Binary.Empty);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BCloseFile))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BCloseFile)_o_;
        if (!getServiceName().equals(_b_.getServiceName()))
            return false;
        if (!getFileName().equals(_b_.getFileName()))
            return false;
        if (!getMd5().equals(_b_.getMd5()))
            return false;
        return true;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _ServiceName = _o_.ReadString(_t_); return true;
        case 2: _FileName = _o_.ReadString(_t_); return true;
        case 3: _Md5 = _o_.ReadBinary(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setServiceName(_r_.getString(_pn_ + "ServiceName"));
        if (getServiceName() == null)
            setServiceName("");
        setFileName(_r_.getString(_pn_ + "FileName"));
        if (getFileName() == null)
            setFileName("");
        {
            var _bytes_ = _r_.getBytes(_pn_ + "Md5");
            setMd5(_bytes_ != null ? new Zeze.Net.Binary(_bytes_) : Zeze.Net.Binary.Empty);
        }
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "ServiceName", getServiceName());
        _s_.appendString(_pn_ + "FileName", getFileName());
        _s_.appendBinary(_pn_ + "Md5", getMd5());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "ServiceName", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "FileName", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Md5", "binary", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 5018222612881627001L;

    private String _ServiceName;
    private String _FileName;
    private Zeze.Net.Binary _Md5;

    public String getServiceName() {
        return _ServiceName;
    }

    public void setServiceName(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _ServiceName = _v_;
    }

    public String getFileName() {
        return _FileName;
    }

    public void setFileName(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _FileName = _v_;
    }

    public Zeze.Net.Binary getMd5() {
        return _Md5;
    }

    public void setMd5(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Md5 = _v_;
    }

    public Data() {
        _ServiceName = "";
        _FileName = "";
        _Md5 = Zeze.Net.Binary.Empty;
    }

    public Data(@Nullable String _ServiceName_, @Nullable String _FileName_, Zeze.Net.@Nullable Binary _Md5_) {
        if (_ServiceName_ == null)
            _ServiceName_ = "";
        _ServiceName = _ServiceName_;
        if (_FileName_ == null)
            _FileName_ = "";
        _FileName = _FileName_;
        if (_Md5_ == null)
            _Md5_ = Zeze.Net.Binary.Empty;
        _Md5 = _Md5_;
    }

    @Override
    public void reset() {
        _ServiceName = "";
        _FileName = "";
        _Md5 = Zeze.Net.Binary.Empty;
    }

    @Override
    public Zeze.Builtin.Zoker.BCloseFile toBean() {
        var _b_ = new Zeze.Builtin.Zoker.BCloseFile();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BCloseFile)_o_);
    }

    public void assign(BCloseFile _o_) {
        _ServiceName = _o_.getServiceName();
        _FileName = _o_.getFileName();
        _Md5 = _o_.getMd5();
    }

    public void assign(BCloseFile.Data _o_) {
        if (_o_ == this)
            return;
        _ServiceName = _o_._ServiceName;
        _FileName = _o_._FileName;
        _Md5 = _o_._Md5;
    }

    @Override
    public BCloseFile.Data copy() {
        var _c_ = new BCloseFile.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BCloseFile.Data _a_, BCloseFile.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BCloseFile.Data clone() {
        return (BCloseFile.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Zoker.BCloseFile: {\n");
        _s_.append(_i1_).append("ServiceName=").append(_ServiceName).append(",\n");
        _s_.append(_i1_).append("FileName=").append(_FileName).append(",\n");
        _s_.append(_i1_).append("Md5=").append(_Md5).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_.get(_Md5.size());
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_.record(_s_, _Md5.size());
    }

    @Override
    public void encode(ByteBuffer _o_) {
        int _i_ = 0;
        {
            String _x_ = _ServiceName;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = _FileName;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            var _x_ = _Md5;
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _ServiceName = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ServiceName = "";
        if (_i_ == 2) {
            _FileName = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _FileName = "";
        if (_i_ == 3) {
            _Md5 = _o_.ReadBinary(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Md5 = Zeze.Net.Binary.Empty;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BCloseFile.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BCloseFile.Data)_o_;
        if (!_ServiceName.equals(_b_._ServiceName))
            return false;
        if (!_FileName.equals(_b_._FileName))
            return false;
        if (!_Md5.equals(_b_._Md5))
            return false;
        return true;
    }
}
}
