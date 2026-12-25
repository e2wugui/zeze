// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BItem extends Zeze.Transaction.Bean implements BItemReadOnly {
    public static final long TYPEID = -5832249605075278139L;

    private int _ItemId;
    private int _Count;
    private int _Atk;
    private int _Def;
    private int _AddHp;
    private int _Price;
    private long _Uid;
    private int _Quality;
    private final demo.Game.BItem.DynamicBean_Extra _Extra;

    public static final long DynamicTypeId_Extra_demo_Game_BItemExtraEquip = 1L;

    public static final long DynamicTypeId_Extra_demo_Game_BItemExtraConsumable = 2L;

    public static final class DynamicBean_Extra extends Zeze.Transaction.DynamicBean.Typed<DynamicBean_Extra> {
        public DynamicBean_Extra() {
            super(9);
        }

        private DynamicBean_Extra(Zeze.Transaction.Bean value) {
            super(9, value);
        }

        @Override
        protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
            return new DynamicBean_Extra(value);
        }

        @Override
        protected long toTypeId(Zeze.Transaction.Bean _b_) {
            var _t_ = _b_.typeId();
            if (_t_ == 8689734535489661637L)
                return 1L; // demo.Game.BItemExtraEquip
            if (_t_ == 2950450135948092824L)
                return 2L; // demo.Game.BItemExtraConsumable
            throw new UnsupportedOperationException("Unknown Bean! dynamic@demo.Game.BItem:Extra:" + _t_);
        }

        @Override
        protected Zeze.Transaction.@Nullable Bean toBean(long _t_) {
            if (_t_ == 1L)
                return new demo.Game.BItemExtraEquip();
            if (_t_ == 2L)
                return new demo.Game.BItemExtraConsumable();
            return null;
        }
    }

    private transient @Nullable Object __zeze_map_key__;

    @Override
    public @Nullable Object mapKey() {
        return __zeze_map_key__;
    }

    @Override
    public void mapKey(Object _v_) {
        __zeze_map_key__ = _v_;
    }

    private static final java.lang.invoke.VarHandle vh_ItemId;
    private static final java.lang.invoke.VarHandle vh_Count;
    private static final java.lang.invoke.VarHandle vh_Atk;
    private static final java.lang.invoke.VarHandle vh_Def;
    private static final java.lang.invoke.VarHandle vh_AddHp;
    private static final java.lang.invoke.VarHandle vh_Price;
    private static final java.lang.invoke.VarHandle vh_Uid;
    private static final java.lang.invoke.VarHandle vh_Quality;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_ItemId = _l_.findVarHandle(BItem.class, "_ItemId", int.class);
            vh_Count = _l_.findVarHandle(BItem.class, "_Count", int.class);
            vh_Atk = _l_.findVarHandle(BItem.class, "_Atk", int.class);
            vh_Def = _l_.findVarHandle(BItem.class, "_Def", int.class);
            vh_AddHp = _l_.findVarHandle(BItem.class, "_AddHp", int.class);
            vh_Price = _l_.findVarHandle(BItem.class, "_Price", int.class);
            vh_Uid = _l_.findVarHandle(BItem.class, "_Uid", long.class);
            vh_Quality = _l_.findVarHandle(BItem.class, "_Quality", int.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getItemId() {
        if (!isManaged())
            return _ItemId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ItemId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _ItemId;
    }

    public void setItemId(int _v_) {
        if (!isManaged()) {
            _ItemId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_ItemId, _v_));
    }

    @Override
    public int getCount() {
        if (!isManaged())
            return _Count;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Count;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _Count;
    }

    public void setCount(int _v_) {
        if (!isManaged()) {
            _Count = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_Count, _v_));
    }

    @Override
    public int getAtk() {
        if (!isManaged())
            return _Atk;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Atk;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _Atk;
    }

    public void setAtk(int _v_) {
        if (!isManaged()) {
            _Atk = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_Atk, _v_));
    }

    @Override
    public int getDef() {
        if (!isManaged())
            return _Def;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Def;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _Def;
    }

    public void setDef(int _v_) {
        if (!isManaged()) {
            _Def = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 4, vh_Def, _v_));
    }

    @Override
    public int getAddHp() {
        if (!isManaged())
            return _AddHp;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _AddHp;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _AddHp;
    }

    public void setAddHp(int _v_) {
        if (!isManaged()) {
            _AddHp = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 5, vh_AddHp, _v_));
    }

    @Override
    public int getPrice() {
        if (!isManaged())
            return _Price;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Price;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 6);
        return log != null ? log.value : _Price;
    }

    public void setPrice(int _v_) {
        if (!isManaged()) {
            _Price = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 6, vh_Price, _v_));
    }

    @Override
    public long getUid() {
        if (!isManaged())
            return _Uid;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Uid;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 7);
        return log != null ? log.value : _Uid;
    }

    public void setUid(long _v_) {
        if (!isManaged()) {
            _Uid = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 7, vh_Uid, _v_));
    }

    @Override
    public int getQuality() {
        if (!isManaged())
            return _Quality;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Quality;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 8);
        return log != null ? log.value : _Quality;
    }

    public void setQuality(int _v_) {
        if (!isManaged()) {
            _Quality = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 8, vh_Quality, _v_));
    }

    public demo.Game.BItem.DynamicBean_Extra getExtra() {
        return _Extra;
    }

    public demo.Game.BItemExtraEquip getExtra_demo_Game_BItemExtraEquip() {
        return (demo.Game.BItemExtraEquip)_Extra.getBean();
    }

    public void setExtra(demo.Game.BItemExtraEquip _v_) {
        _Extra.setBean(_v_);
    }

    public demo.Game.BItemExtraConsumable getExtra_demo_Game_BItemExtraConsumable() {
        return (demo.Game.BItemExtraConsumable)_Extra.getBean();
    }

    public void setExtra(demo.Game.BItemExtraConsumable _v_) {
        _Extra.setBean(_v_);
    }

    @Override
    public Zeze.Transaction.DynamicBeanReadOnly getExtraReadOnly() {
        return _Extra;
    }

    @Override
    public demo.Game.BItemExtraEquipReadOnly getExtra_demo_Game_BItemExtraEquipReadOnly() {
        return (demo.Game.BItemExtraEquip)_Extra.getBean();
    }

    @Override
    public demo.Game.BItemExtraConsumableReadOnly getExtra_demo_Game_BItemExtraConsumableReadOnly() {
        return (demo.Game.BItemExtraConsumable)_Extra.getBean();
    }

    @SuppressWarnings("deprecation")
    public BItem() {
        _Extra = new DynamicBean_Extra();
    }

    @SuppressWarnings("deprecation")
    public BItem(int _ItemId_, int _Count_, int _Atk_, int _Def_, int _AddHp_, int _Price_, long _Uid_, int _Quality_) {
        _ItemId = _ItemId_;
        _Count = _Count_;
        _Atk = _Atk_;
        _Def = _Def_;
        _AddHp = _AddHp_;
        _Price = _Price_;
        _Uid = _Uid_;
        _Quality = _Quality_;
        _Extra = new DynamicBean_Extra();
    }

    @Override
    public void reset() {
        setItemId(0);
        setCount(0);
        setAtk(0);
        setDef(0);
        setAddHp(0);
        setPrice(0);
        setUid(0);
        setQuality(0);
        _Extra.reset();
        _unknown_ = null;
    }

    public void assign(BItem _o_) {
        if (_o_ == this)
            return;
        setItemId(_o_.getItemId());
        setCount(_o_.getCount());
        setAtk(_o_.getAtk());
        setDef(_o_.getDef());
        setAddHp(_o_.getAddHp());
        setPrice(_o_.getPrice());
        setUid(_o_.getUid());
        setQuality(_o_.getQuality());
        _Extra.assign(_o_._Extra);
        _unknown_ = _o_._unknown_;
    }

    @SuppressWarnings("deprecation")
    private BItem(BItem _o_) {
        setItemId(_o_.getItemId());
        setCount(_o_.getCount());
        setAtk(_o_.getAtk());
        setDef(_o_.getDef());
        setAddHp(_o_.getAddHp());
        setPrice(_o_.getPrice());
        setUid(_o_.getUid());
        setQuality(_o_.getQuality());
        _Extra = _o_._Extra.copy();
        _unknown_ = _o_._unknown_;
    }

    public BItem copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BItem copy() {
        return new BItem(this);
    }

    public static void swap(BItem _a_, BItem _b_) {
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
        _s_.append("demo.Game.BItem: {\n");
        _s_.append(_i1_).append("ItemId=").append(getItemId()).append(",\n");
        _s_.append(_i1_).append("Count=").append(getCount()).append(",\n");
        _s_.append(_i1_).append("Atk=").append(getAtk()).append(",\n");
        _s_.append(_i1_).append("Def=").append(getDef()).append(",\n");
        _s_.append(_i1_).append("AddHp=").append(getAddHp()).append(",\n");
        _s_.append(_i1_).append("Price=").append(getPrice()).append(",\n");
        _s_.append(_i1_).append("Uid=").append(getUid()).append(",\n");
        _s_.append(_i1_).append("Quality=").append(getQuality()).append(",\n");
        _s_.append(_i1_).append("Extra=");
        _Extra.getBean().buildString(_s_, _l_ + 8);
        _s_.append('\n');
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
            int _x_ = getItemId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getCount();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getAtk();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getDef();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getAddHp();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getPrice();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getUid();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getQuality();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 8, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            var _x_ = _Extra;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 9, ByteBuffer.DYNAMIC);
                _x_.encode(_o_);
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
            setItemId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setItemId(0);
        if (_i_ == 2) {
            setCount(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setCount(0);
        if (_i_ == 3) {
            setAtk(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setAtk(0);
        if (_i_ == 4) {
            setDef(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDef(0);
        if (_i_ == 5) {
            setAddHp(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setAddHp(0);
        if (_i_ == 6) {
            setPrice(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setPrice(0);
        if (_i_ == 7) {
            setUid(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setUid(0);
        if (_i_ == 8) {
            setQuality(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setQuality(0);
        if (_i_ == 9) {
            _o_.ReadDynamic(_Extra, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Extra.reset();
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BItem))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BItem)_o_;
        if (getItemId() != _b_.getItemId())
            return false;
        if (getCount() != _b_.getCount())
            return false;
        if (getAtk() != _b_.getAtk())
            return false;
        if (getDef() != _b_.getDef())
            return false;
        if (getAddHp() != _b_.getAddHp())
            return false;
        if (getPrice() != _b_.getPrice())
            return false;
        if (getUid() != _b_.getUid())
            return false;
        if (getQuality() != _b_.getQuality())
            return false;
        if (!_Extra.equals(_b_._Extra))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Extra.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Extra.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getItemId() < 0)
            return true;
        if (getCount() < 0)
            return true;
        if (getAtk() < 0)
            return true;
        if (getDef() < 0)
            return true;
        if (getAddHp() < 0)
            return true;
        if (getPrice() < 0)
            return true;
        if (getUid() < 0)
            return true;
        if (getQuality() < 0)
            return true;
        if (_Extra.negativeCheck())
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _ItemId = _o_.ReadInt(_t_); return true;
        case 2: _Count = _o_.ReadInt(_t_); return true;
        case 3: _Atk = _o_.ReadInt(_t_); return true;
        case 4: _Def = _o_.ReadInt(_t_); return true;
        case 5: _AddHp = _o_.ReadInt(_t_); return true;
        case 6: _Price = _o_.ReadInt(_t_); return true;
        case 7: _Uid = _o_.ReadLong(_t_); return true;
        case 8: _Quality = _o_.ReadInt(_t_); return true;
        case 9: _Extra.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        setItemId(_r_.getInt(_pn_ + "ItemId"));
        setCount(_r_.getInt(_pn_ + "Count"));
        setAtk(_r_.getInt(_pn_ + "Atk"));
        setDef(_r_.getInt(_pn_ + "Def"));
        setAddHp(_r_.getInt(_pn_ + "AddHp"));
        setPrice(_r_.getInt(_pn_ + "Price"));
        setUid(_r_.getLong(_pn_ + "Uid"));
        setQuality(_r_.getInt(_pn_ + "Quality"));
        Zeze.Serialize.Helper.decodeJsonDynamic(_Extra, _r_.getString(_pn_ + "Extra"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        _s_.appendInt(_pn_ + "ItemId", getItemId());
        _s_.appendInt(_pn_ + "Count", getCount());
        _s_.appendInt(_pn_ + "Atk", getAtk());
        _s_.appendInt(_pn_ + "Def", getDef());
        _s_.appendInt(_pn_ + "AddHp", getAddHp());
        _s_.appendInt(_pn_ + "Price", getPrice());
        _s_.appendLong(_pn_ + "Uid", getUid());
        _s_.appendInt(_pn_ + "Quality", getQuality());
        _s_.appendString(_pn_ + "Extra", Zeze.Serialize.Helper.encodeJson(_Extra));
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "ItemId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Count", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Atk", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Def", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "AddHp", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "Price", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(7, "Uid", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(8, "Quality", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(9, "Extra", "dynamic", "", "demo.Game.BItemExtraEquip,demo.Game.BItemExtraConsumable"));
        return _v_;
    }
}
