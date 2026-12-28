// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BCommitServerList extends Zeze.Transaction.Bean implements BCommitServerListReadOnly {
    public static final long TYPEID = -1280648054520820426L;

    private final Zeze.Transaction.Collections.PList2<Zeze.Builtin.Dbh2.Master.BCommitServerInfo> _Servers;
    private static final Zeze.Transaction.Collections.List2Meta<Zeze.Builtin.Dbh2.Master.BCommitServerInfo> meta1_Servers
            = Zeze.Transaction.Collections.List2Meta.get(Zeze.Builtin.Dbh2.Master.BCommitServerInfo.class);

    public Zeze.Transaction.Collections.PList2<Zeze.Builtin.Dbh2.Master.BCommitServerInfo> getServers() {
        return _Servers;
    }

    @Override
    public Zeze.Transaction.Collections.PList2ReadOnly<Zeze.Builtin.Dbh2.Master.BCommitServerInfo, Zeze.Builtin.Dbh2.Master.BCommitServerInfoReadOnly> getServersReadOnly() {
        return new Zeze.Transaction.Collections.PList2ReadOnly<>(_Servers);
    }

    @SuppressWarnings("deprecation")
    public BCommitServerList() {
        _Servers = new Zeze.Transaction.Collections.PList2<>(meta1_Servers);
        _Servers.variableId(1);
    }

    @Override
    public void reset() {
        _Servers.clear();
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BCommitServerList.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.Master.BCommitServerList.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.Master.BCommitServerList.Data)_o_);
    }

    public void assign(BCommitServerList.Data _o_) {
        _Servers.assignData(_o_._Servers);
        _unknown_ = null;
    }

    public void assign(BCommitServerList _o_) {
        if (_o_ == this)
            return;
        _Servers.assign(_o_._Servers);
        _unknown_ = _o_._unknown_;
    }

    public BCommitServerList copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BCommitServerList copy() {
        var _c_ = new BCommitServerList();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BCommitServerList _a_, BCommitServerList _b_) {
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
        var _i2_ = Zeze.Util.Str.indent(_l_ + 8);
        _s_.append("Zeze.Builtin.Dbh2.Master.BCommitServerList: {\n");
        _s_.append(_i1_).append("Servers=[");
        if (!_Servers.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _Servers) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Servers.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("]\n");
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
            var _x_ = _Servers.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BEAN);
                Zeze.Collections.Persistents.encodeList(_x_, _o_);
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
            var _x_ = _Servers;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new Zeze.Builtin.Dbh2.Master.BCommitServerInfo(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Servers.clear();
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BCommitServerList))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BCommitServerList)_o_;
        if (!_Servers.equals(_b_._Servers))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Servers.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Servers.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        for (var _v_ : _Servers) {
            if (_v_.negativeCheck())
                return true;
        }
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Servers.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        Zeze.Serialize.Helper.decodeJsonList(_Servers, Zeze.Builtin.Dbh2.Master.BCommitServerInfo.class, _r_.getString(_pn_ + "Servers"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        _s_.appendString(_pn_ + "Servers", Zeze.Serialize.Helper.encodeJson(_Servers));
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Servers", "list", "", "Zeze.Builtin.Dbh2.Master.BCommitServerInfo"));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = -1280648054520820426L;

    private java.util.ArrayList<Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data> _Servers;

    public java.util.ArrayList<Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data> getServers() {
        return _Servers;
    }

    public void setServers(java.util.ArrayList<Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data> _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Servers = _v_;
    }

    @SuppressWarnings("deprecation")
    public Data() {
        _Servers = new java.util.ArrayList<>();
    }

    @SuppressWarnings("deprecation")
    public Data(java.util.@Nullable ArrayList<Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data> _Servers_) {
        if (_Servers_ == null)
            _Servers_ = new java.util.ArrayList<>();
        _Servers = _Servers_;
    }

    @Override
    public void reset() {
        _Servers.clear();
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BCommitServerList toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.Master.BCommitServerList();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BCommitServerList)_o_);
    }

    public void assign(BCommitServerList _o_) {
        _Servers.clear();
        _o_._Servers.toDataList(_Servers);
    }

    public void assign(BCommitServerList.Data _o_) {
        if (_o_ == this)
            return;
        _Servers.clear();
        _Servers.ensureCapacity(_o_._Servers.size());
        for (int _i_ = 0, _n_ = _o_._Servers.size(); _i_ < _n_; _i_++)
            _Servers.add(_o_._Servers.get(_i_).copy());
    }

    @Override
    public BCommitServerList.Data copy() {
        var _c_ = new BCommitServerList.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BCommitServerList.Data _a_, BCommitServerList.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BCommitServerList.Data clone() {
        return (BCommitServerList.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.Master.BCommitServerList: {\n");
        _s_.append(_i1_).append("Servers=[");
        if (!_Servers.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _Servers) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Servers.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("]\n");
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
            var _x_ = _Servers;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BEAN);
                for (int _j_ = 0, _c_ = _x_.size(); _j_ < _c_; _j_++) {
                    var _v_ = _x_.get(_j_);
                    _v_.encode(_o_);
                    _n_--;
                }
                if (_n_ != 0)
                    throw new java.util.ConcurrentModificationException(String.valueOf(_n_));
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            var _x_ = _Servers;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Servers.clear();
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BCommitServerList.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BCommitServerList.Data)_o_;
        if (!_Servers.equals(_b_._Servers))
            return false;
        return true;
    }
}
}
