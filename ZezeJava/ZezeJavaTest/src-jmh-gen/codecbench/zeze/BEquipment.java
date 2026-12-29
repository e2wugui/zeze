// auto-generated @formatter:off
package codecbench.zeze;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BEquipment extends Zeze.Transaction.Bean implements BEquipmentReadOnly {
    public static final long TYPEID = 3459942363374629415L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BEquipment.class, TYPEID, BEquipment::new).data(Data.class, Data::new)
            .field(1, "slot", "int")
            .field(2, "itemId", "long")
            .field(3, "templateId", "int")
            .field(4, "enhanceLevel", "int")
            .build();

    private int _slot;
    private long _itemId;
    private int _templateId;
    private int _enhanceLevel;

    private static final java.lang.invoke.VarHandle vh_slot;
    private static final java.lang.invoke.VarHandle vh_itemId;
    private static final java.lang.invoke.VarHandle vh_templateId;
    private static final java.lang.invoke.VarHandle vh_enhanceLevel;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_slot = _l_.findVarHandle(BEquipment.class, "_slot", int.class);
            vh_itemId = _l_.findVarHandle(BEquipment.class, "_itemId", long.class);
            vh_templateId = _l_.findVarHandle(BEquipment.class, "_templateId", int.class);
            vh_enhanceLevel = _l_.findVarHandle(BEquipment.class, "_enhanceLevel", int.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getSlot() {
        if (!isManaged())
            return _slot;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _slot;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _slot;
    }

    public void setSlot(int _v_) {
        if (!isManaged()) {
            _slot = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_slot, _v_));
    }

    @Override
    public long getItemId() {
        if (!isManaged())
            return _itemId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _itemId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _itemId;
    }

    public void setItemId(long _v_) {
        if (!isManaged()) {
            _itemId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 2, vh_itemId, _v_));
    }

    @Override
    public int getTemplateId() {
        if (!isManaged())
            return _templateId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _templateId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _templateId;
    }

    public void setTemplateId(int _v_) {
        if (!isManaged()) {
            _templateId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_templateId, _v_));
    }

    @Override
    public int getEnhanceLevel() {
        if (!isManaged())
            return _enhanceLevel;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _enhanceLevel;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _enhanceLevel;
    }

    public void setEnhanceLevel(int _v_) {
        if (!isManaged()) {
            _enhanceLevel = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 4, vh_enhanceLevel, _v_));
    }

    public BEquipment() {
    }

    public BEquipment(int _slot_, long _itemId_, int _templateId_, int _enhanceLevel_) {
        _slot = _slot_;
        _itemId = _itemId_;
        _templateId = _templateId_;
        _enhanceLevel = _enhanceLevel_;
    }

    @Override
    public void reset() {
        setSlot(0);
        setItemId(0);
        setTemplateId(0);
        setEnhanceLevel(0);
        _unknown_ = null;
    }

    @Override
    public codecbench.zeze.BEquipment.Data toData() {
        var _d_ = new codecbench.zeze.BEquipment.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((codecbench.zeze.BEquipment.Data)_o_);
    }

    public void assign(BEquipment.Data _o_) {
        setSlot(_o_._slot);
        setItemId(_o_._itemId);
        setTemplateId(_o_._templateId);
        setEnhanceLevel(_o_._enhanceLevel);
        _unknown_ = null;
    }

    public void assign(BEquipment _o_) {
        if (_o_ == this)
            return;
        setSlot(_o_.getSlot());
        setItemId(_o_.getItemId());
        setTemplateId(_o_.getTemplateId());
        setEnhanceLevel(_o_.getEnhanceLevel());
        _unknown_ = _o_._unknown_;
    }

    public BEquipment copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BEquipment copy() {
        var _c_ = new BEquipment();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BEquipment _a_, BEquipment _b_) {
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
        _s_.append("codecbench.zeze.BEquipment: {\n");
        _s_.append(_i1_).append("slot=").append(getSlot()).append(",\n");
        _s_.append(_i1_).append("itemId=").append(getItemId()).append(",\n");
        _s_.append(_i1_).append("templateId=").append(getTemplateId()).append(",\n");
        _s_.append(_i1_).append("enhanceLevel=").append(getEnhanceLevel()).append('\n');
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
            int _x_ = getSlot();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getItemId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getTemplateId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getEnhanceLevel();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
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
            setSlot(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSlot(0);
        if (_i_ == 2) {
            setItemId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setItemId(0);
        if (_i_ == 3) {
            setTemplateId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTemplateId(0);
        if (_i_ == 4) {
            setEnhanceLevel(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setEnhanceLevel(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BEquipment))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BEquipment)_o_;
        if (getSlot() != _b_.getSlot())
            return false;
        if (getItemId() != _b_.getItemId())
            return false;
        if (getTemplateId() != _b_.getTemplateId())
            return false;
        if (getEnhanceLevel() != _b_.getEnhanceLevel())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getSlot() < 0)
            return true;
        if (getItemId() < 0)
            return true;
        if (getTemplateId() < 0)
            return true;
        if (getEnhanceLevel() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _slot = _o_.ReadInt(_t_); return true;
        case 2: _itemId = _o_.ReadLong(_t_); return true;
        case 3: _templateId = _o_.ReadInt(_t_); return true;
        case 4: _enhanceLevel = _o_.ReadInt(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setSlot(_r_.getInt(_pn_ + "slot"));
        setItemId(_r_.getLong(_pn_ + "itemId"));
        setTemplateId(_r_.getInt(_pn_ + "templateId"));
        setEnhanceLevel(_r_.getInt(_pn_ + "enhanceLevel"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "slot", getSlot());
        _s_.appendLong(_pn_ + "itemId", getItemId());
        _s_.appendInt(_pn_ + "templateId", getTemplateId());
        _s_.appendInt(_pn_ + "enhanceLevel", getEnhanceLevel());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "slot", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "itemId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "templateId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "enhanceLevel", "int", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 3459942363374629415L;

    private int _slot;
    private long _itemId;
    private int _templateId;
    private int _enhanceLevel;

    public int getSlot() {
        return _slot;
    }

    public void setSlot(int _v_) {
        _slot = _v_;
    }

    public long getItemId() {
        return _itemId;
    }

    public void setItemId(long _v_) {
        _itemId = _v_;
    }

    public int getTemplateId() {
        return _templateId;
    }

    public void setTemplateId(int _v_) {
        _templateId = _v_;
    }

    public int getEnhanceLevel() {
        return _enhanceLevel;
    }

    public void setEnhanceLevel(int _v_) {
        _enhanceLevel = _v_;
    }

    public Data() {
    }

    public Data(int _slot_, long _itemId_, int _templateId_, int _enhanceLevel_) {
        _slot = _slot_;
        _itemId = _itemId_;
        _templateId = _templateId_;
        _enhanceLevel = _enhanceLevel_;
    }

    @Override
    public void reset() {
        _slot = 0;
        _itemId = 0;
        _templateId = 0;
        _enhanceLevel = 0;
    }

    @Override
    public codecbench.zeze.BEquipment toBean() {
        var _b_ = new codecbench.zeze.BEquipment();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BEquipment)_o_);
    }

    public void assign(BEquipment _o_) {
        _slot = _o_.getSlot();
        _itemId = _o_.getItemId();
        _templateId = _o_.getTemplateId();
        _enhanceLevel = _o_.getEnhanceLevel();
    }

    public void assign(BEquipment.Data _o_) {
        if (_o_ == this)
            return;
        _slot = _o_._slot;
        _itemId = _o_._itemId;
        _templateId = _o_._templateId;
        _enhanceLevel = _o_._enhanceLevel;
    }

    @Override
    public BEquipment.Data copy() {
        var _c_ = new BEquipment.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BEquipment.Data _a_, BEquipment.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BEquipment.Data clone() {
        return (BEquipment.Data)super.clone();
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
        _s_.append("codecbench.zeze.BEquipment: {\n");
        _s_.append(_i1_).append("slot=").append(_slot).append(",\n");
        _s_.append(_i1_).append("itemId=").append(_itemId).append(",\n");
        _s_.append(_i1_).append("templateId=").append(_templateId).append(",\n");
        _s_.append(_i1_).append("enhanceLevel=").append(_enhanceLevel).append('\n');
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
            int _x_ = _slot;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = _itemId;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = _templateId;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = _enhanceLevel;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _slot = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _slot = 0;
        if (_i_ == 2) {
            _itemId = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _itemId = 0;
        if (_i_ == 3) {
            _templateId = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _templateId = 0;
        if (_i_ == 4) {
            _enhanceLevel = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _enhanceLevel = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BEquipment.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BEquipment.Data)_o_;
        if (_slot != _b_._slot)
            return false;
        if (_itemId != _b_._itemId)
            return false;
        if (_templateId != _b_._templateId)
            return false;
        if (_enhanceLevel != _b_._enhanceLevel)
            return false;
        return true;
    }
}
}
