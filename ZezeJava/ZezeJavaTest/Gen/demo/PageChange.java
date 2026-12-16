// auto-generated @formatter:off
package demo;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

// 只有 cursor 会产生独立的 BeanKey 日志。
@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class PageChange extends Zeze.Transaction.Bean implements PageChangeReadOnly {
    public static final long TYPEID = 5090486456405422431L;

    private demo.PageKey _cursor;
    private final Zeze.Transaction.Collections.PMap1<demo.PagePosition, demo.PagePosition> _positions;
    private static final Zeze.Transaction.Collections.Map1Meta<demo.PagePosition, demo.PagePosition> meta2_positions
            = Zeze.Transaction.Collections.Map1Meta.get(demo.PagePosition.class, demo.PagePosition.class);

    private final Zeze.Transaction.Collections.PList1<demo.PagePosition> _history;
    private static final Zeze.Transaction.Collections.List1Meta<demo.PagePosition> meta1_history
            = Zeze.Transaction.Collections.List1Meta.get(demo.PagePosition.class);

    private final Zeze.Transaction.GTable.GTable1<demo.PagePosition, demo.PagePosition, demo.PagePosition> _cells;
    private static final Zeze.Transaction.GTable.GTable1.Factory<demo.PagePosition, demo.PagePosition, demo.PagePosition> factory_cells
            = Zeze.Transaction.GTable.GTable1.getFactory(demo.PagePosition.class, demo.PagePosition.class, demo.PagePosition.class);

    private static final Zeze.Transaction.Collections.BeanKeyMeta<demo.PageKey> meta_cursor
            = Zeze.Transaction.Collections.BeanKeyMeta.get(demo.PageKey.class);

    private static final java.lang.invoke.VarHandle vh_cursor;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_cursor = _l_.findVarHandle(PageChange.class, "_cursor", demo.PageKey.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public demo.PageKey getCursor() {
        if (!isManaged())
            return _cursor;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _cursor;
        @SuppressWarnings("unchecked")
        var log = (Zeze.Transaction.Logs.LogBeanKey<demo.PageKey>)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _cursor;
    }

    public void setCursor(demo.PageKey _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _cursor = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBeanKey<>(this, 1, vh_cursor, meta_cursor, _v_));
    }

    public Zeze.Transaction.Collections.PMap1<demo.PagePosition, demo.PagePosition> getPositions() {
        return _positions;
    }

    @Override
    public Zeze.Transaction.Collections.PMap1ReadOnly<demo.PagePosition, demo.PagePosition> getPositionsReadOnly() {
        return new Zeze.Transaction.Collections.PMap1ReadOnly<>(_positions);
    }

    public Zeze.Transaction.Collections.PList1<demo.PagePosition> getHistory() {
        return _history;
    }

    @Override
    public Zeze.Transaction.Collections.PList1ReadOnly<demo.PagePosition> getHistoryReadOnly() {
        return new Zeze.Transaction.Collections.PList1ReadOnly<>(_history);
    }

    public Zeze.Transaction.GTable.GTable1<demo.PagePosition, demo.PagePosition, demo.PagePosition> getCells() {
        return _cells;
    }

    @Override
    public Zeze.Transaction.Collections.PMap2ReadOnly<demo.PagePosition, Zeze.Transaction.GTable.BeanMap1<demo.PagePosition, demo.PagePosition>, Zeze.Transaction.GTable.BeanMap1ReadOnly<demo.PagePosition, demo.PagePosition>> getCellsReadOnly() {
        return new Zeze.Transaction.Collections.PMap2ReadOnly<>(_cells.getPMap2());
    }

    @SuppressWarnings("deprecation")
    public PageChange() {
        _cursor = new demo.PageKey();
        _positions = new Zeze.Transaction.Collections.PMap1<>(meta2_positions);
        _positions.variableId(2);
        _history = new Zeze.Transaction.Collections.PList1<>(meta1_history);
        _history.variableId(3);
        _cells = new Zeze.Transaction.GTable.GTable1<>(factory_cells);
        _cells.variableId(4);
    }

    @SuppressWarnings("deprecation")
    public PageChange(demo.@Nullable PageKey _cursor_) {
        if (_cursor_ == null)
            _cursor_ = new demo.PageKey();
        _cursor = _cursor_;
        _positions = new Zeze.Transaction.Collections.PMap1<>(meta2_positions);
        _positions.variableId(2);
        _history = new Zeze.Transaction.Collections.PList1<>(meta1_history);
        _history.variableId(3);
        _cells = new Zeze.Transaction.GTable.GTable1<>(factory_cells);
        _cells.variableId(4);
    }

    @Override
    public void reset() {
        setCursor(new demo.PageKey());
        _positions.clear();
        _history.clear();
        _cells.clear();
        _unknown_ = null;
    }

    public void assign(PageChange _o_) {
        setCursor(_o_.getCursor());
        _positions.assign(_o_._positions);
        _history.assign(_o_._history);
        _cells.assign(_o_._cells);
        _unknown_ = _o_._unknown_;
    }

    public PageChange copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public PageChange copy() {
        var _c_ = new PageChange();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(PageChange _a_, PageChange _b_) {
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
        _s_.append("demo.PageChange: {\n");
        _s_.append(_i1_).append("cursor=");
        getCursor().buildString(_s_, _l_ + 8);
        _s_.append(",\n");
        _s_.append(_i1_).append("positions={");
        if (!_positions.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _positions.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_positions.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Key=");
                _e_.getKey().buildString(_s_, _l_ + 12);
                _s_.append(",\n");
                _s_.append(_i2_).append("Value=");
                _e_.getValue().buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("history=[");
        if (!_history.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _history) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_history.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("cells={");
        if (!_cells.isEmpty()) {
            _s_.append('\n');
            _cells.buildString(_s_, _l_ + 4);
        }
        _s_.append("}\n");
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    private static int _PRE_ALLOC_SIZE_ = 16;

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_;
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_ = _s_;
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
            int _a_ = _o_.WriteIndex;
            int _j_ = _o_.WriteTag(_i_, 1, ByteBuffer.BEAN);
            int _b_ = _o_.WriteIndex;
            getCursor().encode(_o_);
            if (_b_ + 1 == _o_.WriteIndex)
                _o_.WriteIndex = _a_;
            else
                _i_ = _j_;
        }
        {
            var _x_ = _positions;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.BEAN, ByteBuffer.BEAN);
                for (var _e_ : _x_.entrySet()) {
                    _e_.getKey().encode(_o_);
                    _e_.getValue().encode(_o_);
                    _n_--;
                }
                if (_n_ != 0)
                    throw new java.util.ConcurrentModificationException(String.valueOf(_n_));
            }
        }
        {
            var _x_ = _history;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BEAN);
                for (var _v_ : _x_) {
                    _v_.encode(_o_);
                    _n_--;
                }
                if (_n_ != 0)
                    throw new java.util.ConcurrentModificationException(String.valueOf(_n_));
            }
        }
        {
            var _x_ = _cells;
            int _n_ = _x_.getPMap2().size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.BEAN, ByteBuffer.BEAN);
                for (var _e_ : _x_.getPMap2().entrySet()) {
                    _e_.getKey().encode(_o_);
                    _e_.getValue().encode(_o_);
                    _n_--;
                }
                if (_n_ != 0)
                    throw new java.util.ConcurrentModificationException(String.valueOf(_n_));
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
            setCursor(_o_.ReadBeanKey(_t_, demo.PageKey.class, demo.PageKey::readFrom, demo.PageKey::new));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setCursor(ByteBuffer.readEmptyBean(demo.PageKey::readFrom));
        if (_i_ == 2) {
            var _x_ = _positions;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadBeanKey(_s_, demo.PagePosition.class, demo.PagePosition::readFrom, demo.PagePosition::new);
                    var _v_ = _o_.ReadBeanKey(_t_, demo.PagePosition.class, demo.PagePosition::readFrom, demo.PagePosition::new);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _positions.clear();
        if (_i_ == 3) {
            var _x_ = _history;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBeanKey(_t_, demo.PagePosition.class, demo.PagePosition::readFrom, demo.PagePosition::new));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _history.clear();
        if (_i_ == 4) {
            var _x_ = _cells;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadBeanKey(_s_, demo.PagePosition.class, demo.PagePosition::readFrom, demo.PagePosition::new);
                    var _v_ = _o_.ReadBean(_cells.getPMap2().createValue(), _t_);
                    _x_.getPMap2().put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _cells.clear();
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof PageChange))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (PageChange)_o_;
        if (!getCursor().equals(_b_.getCursor()))
            return false;
        if (!_positions.equals(_b_._positions))
            return false;
        if (!_history.equals(_b_._history))
            return false;
        if (!_cells.equals(_b_._cells))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _positions.initRootInfo(_r_, this);
        _history.initRootInfo(_r_, this);
        _cells.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _positions.initRootInfoWithRedo(_r_, this);
        _history.initRootInfoWithRedo(_r_, this);
        _cells.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getCursor().negativeCheck())
            return true;
        for (var _v_ : _positions.values()) {
            if (_v_.negativeCheck())
                return true;
        }
        for (var _v_ : _history) {
            if (_v_.negativeCheck())
                return true;
        }
        for (var _v_ : _cells.getPMap2().values()) {
            if (_v_.negativeCheck()) return true;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    @Override
    public void followerApply(Zeze.Transaction.Log _l_) {
        var _vs_ = ((Zeze.Transaction.Collections.LogBean)_l_).getVariables();
        if (_vs_ == null)
            return;
        for (var _i_ = _vs_.iterator(); _i_.moveToNext(); ) {
            var _v_ = _i_.value();
            switch (_v_.getVariableId()) {
                case 1: _cursor = ((Zeze.Transaction.Logs.LogBeanKeyValue<demo.PageKey>)_v_).value; break;
                case 2: _positions.followerApply(_v_); break;
                case 3: _history.followerApply(_v_); break;
                case 4: _cells.getPMap2().followerApply(_v_); break;
            }
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        _p_.add("cursor");
        try {
            setCursor(demo.PageKey.readFromResultSet(_p_, _r_));
        } finally {
            _p_.removeLast();
        }
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        Zeze.Serialize.Helper.decodeJsonMap(this, "positions", _positions, _r_.getString(_pn_ + "positions"));
        Zeze.Serialize.Helper.decodeJsonList(_history, demo.PagePosition.class, _r_.getString(_pn_ + "history"));
        Zeze.Serialize.Helper.decodeJsonGTable1(this, "cells", _cells, _r_.getString(_pn_ + "cells"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        _p_.add("cursor");
        getCursor().encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        _s_.appendString(_pn_ + "positions", Zeze.Serialize.Helper.encodeJson(_positions));
        _s_.appendString(_pn_ + "history", Zeze.Serialize.Helper.encodeJson(_history));
        _s_.appendString(_pn_ + "cells", Zeze.Serialize.Helper.encodeJson(_cells));
    }

    public static void registerLogs(Zeze.Transaction.LogRegistration _r_) {
        if (!_r_.enter(PageChange.class))
            return;
        _r_.register(meta2_positions);
        _r_.register(meta1_history);
        _r_.register(factory_cells.getPmapMeta());
        _r_.register(factory_cells.getBmapMeta());
        _r_.register(meta_cursor);
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "cursor", "demo.PageKey", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "positions", "map", "demo.PagePosition", "demo.PagePosition"));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "history", "list", "", "demo.PagePosition"));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "cells", "gtable", "demo.PagePosition,demo.PagePosition", "demo.PagePosition"));
        return _v_;
    }
}
