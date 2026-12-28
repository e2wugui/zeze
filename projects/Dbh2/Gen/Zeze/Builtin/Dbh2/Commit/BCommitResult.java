// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Commit;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BCommitResult extends Zeze.Transaction.Bean implements BCommitResultReadOnly {
    public static final long TYPEID = -3689115837265361963L;

    private final Zeze.Transaction.Collections.PList1<String> _StaleTables;
    private static final Zeze.Transaction.Collections.List1Meta<String> meta1_StaleTables
            = Zeze.Transaction.Collections.List1Meta.get(String.class);

    public Zeze.Transaction.Collections.PList1<String> getStaleTables() {
        return _StaleTables;
    }

    @Override
    public Zeze.Transaction.Collections.PList1ReadOnly<String> getStaleTablesReadOnly() {
        return new Zeze.Transaction.Collections.PList1ReadOnly<>(_StaleTables);
    }

    @SuppressWarnings("deprecation")
    public BCommitResult() {
        _StaleTables = new Zeze.Transaction.Collections.PList1<>(meta1_StaleTables);
        _StaleTables.variableId(1);
    }

    @Override
    public void reset() {
        _StaleTables.clear();
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.Commit.BCommitResult.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.Commit.BCommitResult.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.Commit.BCommitResult.Data)_o_);
    }

    public void assign(BCommitResult.Data _o_) {
        _StaleTables.assignData(_o_._StaleTables);
        _unknown_ = null;
    }

    public void assign(BCommitResult _o_) {
        if (_o_ == this)
            return;
        _StaleTables.assign(_o_._StaleTables);
        _unknown_ = _o_._unknown_;
    }

    public BCommitResult copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BCommitResult copy() {
        var _c_ = new BCommitResult();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BCommitResult _a_, BCommitResult _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.Commit.BCommitResult: {\n");
        _s_.append(_i1_).append("StaleTables=[");
        if (!_StaleTables.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _StaleTables) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_StaleTables.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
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
            var _x_ = _StaleTables.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BYTES);
                Zeze.Collections.Persistents.forEach(_x_, _o_, ByteBuffer::WriteString);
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
            var _x_ = _StaleTables;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadString(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _StaleTables.clear();
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BCommitResult))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BCommitResult)_o_;
        if (!_StaleTables.equals(_b_._StaleTables))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _StaleTables.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _StaleTables.initRootInfoWithRedo(_r_, this);
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _StaleTables.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        Zeze.Serialize.Helper.decodeJsonList(_StaleTables, String.class, _r_.getString(_pn_ + "StaleTables"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        _s_.appendString(_pn_ + "StaleTables", Zeze.Serialize.Helper.encodeJson(_StaleTables));
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "StaleTables", "list", "", "string"));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = -3689115837265361963L;

    private java.util.ArrayList<String> _StaleTables;

    public java.util.ArrayList<String> getStaleTables() {
        return _StaleTables;
    }

    public void setStaleTables(java.util.ArrayList<String> _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _StaleTables = _v_;
    }

    @SuppressWarnings("deprecation")
    public Data() {
        _StaleTables = new java.util.ArrayList<>();
    }

    @SuppressWarnings("deprecation")
    public Data(java.util.@Nullable ArrayList<String> _StaleTables_) {
        if (_StaleTables_ == null)
            _StaleTables_ = new java.util.ArrayList<>();
        _StaleTables = _StaleTables_;
    }

    @Override
    public void reset() {
        _StaleTables.clear();
    }

    @Override
    public Zeze.Builtin.Dbh2.Commit.BCommitResult toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.Commit.BCommitResult();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BCommitResult)_o_);
    }

    public void assign(BCommitResult _o_) {
        _StaleTables.clear();
        Zeze.Collections.Persistents.copyTo(_o_._StaleTables.getList(), _StaleTables);
    }

    public void assign(BCommitResult.Data _o_) {
        if (_o_ == this)
            return;
        _StaleTables.clear();
        _StaleTables.addAll(_o_._StaleTables);
    }

    @Override
    public BCommitResult.Data copy() {
        var _c_ = new BCommitResult.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BCommitResult.Data _a_, BCommitResult.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BCommitResult.Data clone() {
        return (BCommitResult.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.Commit.BCommitResult: {\n");
        _s_.append(_i1_).append("StaleTables=[");
        if (!_StaleTables.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _StaleTables) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_StaleTables.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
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
            var _x_ = _StaleTables;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BYTES);
                for (int _j_ = 0, _c_ = _x_.size(); _j_ < _c_; _j_++) {
                    var _v_ = _x_.get(_j_);
                    _o_.WriteString(_v_);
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
            var _x_ = _StaleTables;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadString(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _StaleTables.clear();
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BCommitResult.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BCommitResult.Data)_o_;
        if (!_StaleTables.equals(_b_._StaleTables))
            return false;
        return true;
    }
}
}
