// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BRoleBag extends Zeze.Transaction.Bean implements BRoleBagReadOnly {
    public static final long TYPEID = -4657732326160303050L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BRoleBag.class, TYPEID, BRoleBag::new)
            .field(1, "Capacity", "int")
            .map(2, "Bag", "int", BItem.class)
            .map(3, "Equip", "int", BItem.class)
            .list(4, "Warehouse", BItem.class)
            .set(5, "LockedSlots", "int")
            .field(6, "SortVersion", "int")
            .build();

    private int _Capacity;
    private final Zeze.Transaction.Collections.PMap2<Integer, demo.Game.BItem> _Bag;
    private static final Zeze.Transaction.Collections.Map2Meta<Integer, demo.Game.BItem> meta2_Bag
            = Zeze.Transaction.Collections.Map2Meta.get(Integer.class, demo.Game.BItem.class);

    private final Zeze.Transaction.Collections.PMap2<Integer, demo.Game.BItem> _Equip;
    private static final Zeze.Transaction.Collections.Map2Meta<Integer, demo.Game.BItem> meta2_Equip
            = Zeze.Transaction.Collections.Map2Meta.get(Integer.class, demo.Game.BItem.class);

    private final Zeze.Transaction.Collections.PList2<demo.Game.BItem> _Warehouse;
    private static final Zeze.Transaction.Collections.List2Meta<demo.Game.BItem> meta1_Warehouse
            = Zeze.Transaction.Collections.List2Meta.get(demo.Game.BItem.class);

    private final Zeze.Transaction.Collections.PSet1<Integer> _LockedSlots;
    private static final Zeze.Transaction.Collections.Set1Meta<Integer> meta1_LockedSlots
            = Zeze.Transaction.Collections.Set1Meta.get(Integer.class);

    private int _SortVersion;

    private static final java.lang.invoke.VarHandle vh_Capacity;
    private static final java.lang.invoke.VarHandle vh_SortVersion;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_Capacity = _l_.findVarHandle(BRoleBag.class, "_Capacity", int.class);
            vh_SortVersion = _l_.findVarHandle(BRoleBag.class, "_SortVersion", int.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getCapacity() {
        if (!isManaged())
            return _Capacity;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Capacity;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _Capacity;
    }

    public void setCapacity(int _v_) {
        if (!isManaged()) {
            _Capacity = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_Capacity, _v_));
    }

    public Zeze.Transaction.Collections.PMap2<Integer, demo.Game.BItem> getBag() {
        return _Bag;
    }

    @Override
    public Zeze.Transaction.Collections.PMap2ReadOnly<Integer, demo.Game.BItem, demo.Game.BItemReadOnly> getBagReadOnly() {
        return new Zeze.Transaction.Collections.PMap2ReadOnly<>(_Bag);
    }

    public Zeze.Transaction.Collections.PMap2<Integer, demo.Game.BItem> getEquip() {
        return _Equip;
    }

    @Override
    public Zeze.Transaction.Collections.PMap2ReadOnly<Integer, demo.Game.BItem, demo.Game.BItemReadOnly> getEquipReadOnly() {
        return new Zeze.Transaction.Collections.PMap2ReadOnly<>(_Equip);
    }

    public Zeze.Transaction.Collections.PList2<demo.Game.BItem> getWarehouse() {
        return _Warehouse;
    }

    @Override
    public Zeze.Transaction.Collections.PList2ReadOnly<demo.Game.BItem, demo.Game.BItemReadOnly> getWarehouseReadOnly() {
        return new Zeze.Transaction.Collections.PList2ReadOnly<>(_Warehouse);
    }

    public Zeze.Transaction.Collections.PSet1<Integer> getLockedSlots() {
        return _LockedSlots;
    }

    @Override
    public Zeze.Transaction.Collections.PSet1ReadOnly<Integer> getLockedSlotsReadOnly() {
        return new Zeze.Transaction.Collections.PSet1ReadOnly<>(_LockedSlots);
    }

    @Override
    public int getSortVersion() {
        if (!isManaged())
            return _SortVersion;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SortVersion;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 6);
        return log != null ? log.value : _SortVersion;
    }

    public void setSortVersion(int _v_) {
        if (!isManaged()) {
            _SortVersion = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 6, vh_SortVersion, _v_));
    }

    public BRoleBag() {
        _Bag = new Zeze.Transaction.Collections.PMap2<>(2, meta2_Bag);
        _Equip = new Zeze.Transaction.Collections.PMap2<>(3, meta2_Equip);
        _Warehouse = new Zeze.Transaction.Collections.PList2<>(4, meta1_Warehouse);
        _LockedSlots = new Zeze.Transaction.Collections.PSet1<>(5, meta1_LockedSlots);
    }

    public BRoleBag(int _Capacity_, int _SortVersion_) {
        _Capacity = _Capacity_;
        _Bag = new Zeze.Transaction.Collections.PMap2<>(2, meta2_Bag);
        _Equip = new Zeze.Transaction.Collections.PMap2<>(3, meta2_Equip);
        _Warehouse = new Zeze.Transaction.Collections.PList2<>(4, meta1_Warehouse);
        _LockedSlots = new Zeze.Transaction.Collections.PSet1<>(5, meta1_LockedSlots);
        _SortVersion = _SortVersion_;
    }

    @Override
    public void reset() {
        setCapacity(0);
        _Bag.clear();
        _Equip.clear();
        _Warehouse.clear();
        _LockedSlots.clear();
        setSortVersion(0);
        _unknown_ = null;
    }

    public void assign(BRoleBag _o_) {
        if (_o_ == this)
            return;
        setCapacity(_o_.getCapacity());
        _Bag.assign(_o_._Bag);
        _Equip.assign(_o_._Equip);
        _Warehouse.assign(_o_._Warehouse);
        _LockedSlots.assign(_o_._LockedSlots);
        setSortVersion(_o_.getSortVersion());
        _unknown_ = _o_._unknown_;
    }

    public BRoleBag copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BRoleBag copy() {
        var _c_ = new BRoleBag();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BRoleBag _a_, BRoleBag _b_) {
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
        _s_.append("demo.Game.BRoleBag: {\n");
        _s_.append(_i1_).append("Capacity=").append(getCapacity()).append(",\n");
        _s_.append(_i1_).append("Bag={");
        if (!_Bag.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _Bag.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Bag.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Key=").append(_e_.getKey()).append(",\n");
                _s_.append(_i2_).append("Value=");
                _e_.getValue().buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("Equip={");
        if (!_Equip.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _Equip.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Equip.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Key=").append(_e_.getKey()).append(",\n");
                _s_.append(_i2_).append("Value=");
                _e_.getValue().buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("Warehouse=[");
        if (!_Warehouse.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _Warehouse) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Warehouse.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("LockedSlots={");
        if (!_LockedSlots.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _LockedSlots) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_LockedSlots.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("SortVersion=").append(getSortVersion()).append('\n');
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
            int _x_ = getCapacity();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            var _x_ = _Bag.getMap();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.INTEGER, ByteBuffer.BEAN);
                _x_.forEach((_k_, _v_) -> {
                    _o_.WriteLong(_k_);
                    _v_.encode(_o_);
                });
            }
        }
        {
            var _x_ = _Equip.getMap();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.INTEGER, ByteBuffer.BEAN);
                _x_.forEach((_k_, _v_) -> {
                    _o_.WriteLong(_k_);
                    _v_.encode(_o_);
                });
            }
        }
        {
            var _x_ = _Warehouse.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BEAN);
                Zeze.Collections.Persistents.encodeList(_x_, _o_);
            }
        }
        {
            var _x_ = _LockedSlots.getSet();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.INTEGER);
                _x_.forEach(_v_ -> {
                    _o_.WriteLong(_v_);
                });
            }
        }
        {
            int _x_ = getSortVersion();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.INTEGER);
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
            setCapacity(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setCapacity(0);
        if (_i_ == 2) {
            var _x_ = _Bag;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadInt(_s_);
                    var _v_ = _o_.ReadBean(new demo.Game.BItem(), _t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Bag.clear();
        if (_i_ == 3) {
            var _x_ = _Equip;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadInt(_s_);
                    var _v_ = _o_.ReadBean(new demo.Game.BItem(), _t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Equip.clear();
        if (_i_ == 4) {
            var _x_ = _Warehouse;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new demo.Game.BItem(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Warehouse.clear();
        if (_i_ == 5) {
            var _x_ = _LockedSlots;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadInt(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _LockedSlots.clear();
        if (_i_ == 6) {
            setSortVersion(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSortVersion(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BRoleBag))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BRoleBag)_o_;
        if (getCapacity() != _b_.getCapacity())
            return false;
        if (!_Bag.equals(_b_._Bag))
            return false;
        if (!_Equip.equals(_b_._Equip))
            return false;
        if (!_Warehouse.equals(_b_._Warehouse))
            return false;
        if (!_LockedSlots.equals(_b_._LockedSlots))
            return false;
        if (getSortVersion() != _b_.getSortVersion())
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Bag.initRootInfo(_r_, this);
        _Equip.initRootInfo(_r_, this);
        _Warehouse.initRootInfo(_r_, this);
        _LockedSlots.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Bag.initRootInfoWithRedo(_r_, this);
        _Equip.initRootInfoWithRedo(_r_, this);
        _Warehouse.initRootInfoWithRedo(_r_, this);
        _LockedSlots.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getCapacity() < 0)
            return true;
        for (var _v_ : _Bag.values()) {
            if (_v_.negativeCheck())
                return true;
        }
        for (var _v_ : _Equip.values()) {
            if (_v_.negativeCheck())
                return true;
        }
        for (var _v_ : _Warehouse) {
            if (_v_.negativeCheck())
                return true;
        }
        for (var _v_ : _LockedSlots) {
            if (_v_ < 0)
                return true;
        }
        if (getSortVersion() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Capacity = _o_.ReadInt(_t_); return true;
        case 2: _Bag.applyDelta(_t_, _o_); return true;
        case 3: _Equip.applyDelta(_t_, _o_); return true;
        case 4: _Warehouse.applyDelta(_t_, _o_); return true;
        case 5: _LockedSlots.applyDelta(_t_, _o_); return true;
        case 6: _SortVersion = _o_.ReadInt(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setCapacity(_r_.getInt(_pn_ + "Capacity"));
        Zeze.Serialize.Helper.decodeJsonMap(this, "Bag", _Bag, _r_.getString(_pn_ + "Bag"));
        Zeze.Serialize.Helper.decodeJsonMap(this, "Equip", _Equip, _r_.getString(_pn_ + "Equip"));
        Zeze.Serialize.Helper.decodeJsonList(_Warehouse, demo.Game.BItem.class, _r_.getString(_pn_ + "Warehouse"));
        Zeze.Serialize.Helper.decodeJsonSet(_LockedSlots, Integer.class, _r_.getString(_pn_ + "LockedSlots"));
        setSortVersion(_r_.getInt(_pn_ + "SortVersion"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "Capacity", getCapacity());
        _s_.appendString(_pn_ + "Bag", Zeze.Serialize.Helper.encodeJson(_Bag));
        _s_.appendString(_pn_ + "Equip", Zeze.Serialize.Helper.encodeJson(_Equip));
        _s_.appendString(_pn_ + "Warehouse", Zeze.Serialize.Helper.encodeJson(_Warehouse));
        _s_.appendString(_pn_ + "LockedSlots", Zeze.Serialize.Helper.encodeJson(_LockedSlots));
        _s_.appendInt(_pn_ + "SortVersion", getSortVersion());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Capacity", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Bag", "map", "int", "demo.Game.BItem"));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Equip", "map", "int", "demo.Game.BItem"));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Warehouse", "list", "", "demo.Game.BItem"));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "LockedSlots", "set", "", "int"));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "SortVersion", "int", "", ""));
        return _v_;
    }
}
