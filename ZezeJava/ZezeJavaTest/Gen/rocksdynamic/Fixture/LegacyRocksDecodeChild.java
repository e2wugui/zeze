// auto-generated rocks @formatter:off
package rocksdynamic.Fixture;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "UnusedAssignment", "RedundantIfStatement", "SwitchStatementWithTooFewBranches", "RedundantSuppression", "SuspiciousNameCombination"})
public final class LegacyRocksDecodeChild extends Zeze.Raft.RocksRaft.Bean {
    public static final long TYPEID = -709967184711325602L;

    private int _Number;
    private int _Scratch;
    private final Zeze.Raft.RocksRaft.CollList1<Integer> _Entries;

    public int getNumber() {
        if (!isManaged())
            return _Number;
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        if (txn == null)
            return _Number;
        var log = txn.getLog(objectId() + 1);
        if (log == null)
            return _Number;
        return ((Zeze.Raft.RocksRaft.Log1.LogInt)log).value;
    }

    public void setNumber(int value) {
        if (!isManaged()) {
            _Number = value;
            return;
        }
        var txn = Zeze.Raft.RocksRaft.Transaction.getCurrent();
        txn.putLog(new Zeze.Raft.RocksRaft.Log1.LogInt(this, 1, value));
    }

    public int getScratch() {
        return _Scratch;
    }

    public void setScratch(int value) {
        _Scratch = value;
    }

    public Zeze.Raft.RocksRaft.CollList1<Integer> getEntries() {
        return _Entries;
    }

    public LegacyRocksDecodeChild() {
        _Number = 7;
        _Entries = new Zeze.Raft.RocksRaft.CollList1<>(Integer.class);
        _Entries.variableId(3);
    }

    public LegacyRocksDecodeChild(int _Number_, int _Scratch_) {
        _Number = _Number_;
        _Scratch = _Scratch_;
        _Entries = new Zeze.Raft.RocksRaft.CollList1<>(Integer.class);
        _Entries.variableId(3);
    }

    public void assign(LegacyRocksDecodeChild other) {
        if (other == this)
            return;
        setNumber(other.getNumber());
        setScratch(other.getScratch());
        _Entries.clear();
        for (var e : other._Entries)
            _Entries.add(e);
    }

    public LegacyRocksDecodeChild copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public LegacyRocksDecodeChild copy() {
        var copy = new LegacyRocksDecodeChild();
        copy.assign(this);
        return copy;
    }

    public static void swap(LegacyRocksDecodeChild a, LegacyRocksDecodeChild b) {
        LegacyRocksDecodeChild save = a.copy();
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
        _s_.append("rocksdynamic.Fixture.LegacyRocksDecodeChild: {\n");
        _s_.append(_i1_).append("Number=").append(getNumber()).append(",\n");
        _s_.append(_i1_).append("Scratch=").append(getScratch()).append(",\n");
        _s_.append(_i1_).append("Entries=[\n");
        for (var _item_ : getEntries()) {
            _s_.append(_i2_).append("Item=").append(_item_).append(",\n");
        }
        _s_.append(_i1_).append("]\n");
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
            int _x_ = getNumber();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            var _x_ = getEntries().getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.INTEGER);
                if (_x_ instanceof java.util.RandomAccess) {
                    for (int _j_ = 0; _j_ < _n_; _j_++) {
                        var _v_ = _x_.get(_j_);
                        _o_.WriteLong(_v_);
                    }
                } else {
                    for (var _v_ : _x_) {
                        _o_.WriteLong(_v_);
                    }
                }
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _Number = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else {
            _Number = 0;
        }
        while (_t_ != 0 && _i_ < 3) {
            _o_.SkipUnknownField(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
        if (_i_ == 3) {
            var _x_ = getEntries();
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadInt(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else {
            _Entries.clear();
        }
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Raft.RocksRaft.Record.@Nullable RootInfo root) {
        _Entries.initRootInfo(root, this);
    }

    @Override
    public void leaderApplyNoRecursive(Zeze.Raft.RocksRaft.Log vlog) {
        switch (vlog.getVariableId()) {
            case 1: _Number = ((Zeze.Raft.RocksRaft.Log1.LogInt)vlog).value; break;
            case 3: _Entries.leaderApplyNoRecursive(vlog); break;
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
                case 1: _Number = ((Zeze.Raft.RocksRaft.Log1.LogInt)vlog).value; break;
                case 3: _Entries.followerApply(vlog); break;
            }
        }
    }
}
