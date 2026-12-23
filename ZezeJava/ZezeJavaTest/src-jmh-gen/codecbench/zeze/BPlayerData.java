// auto-generated @formatter:off
package codecbench.zeze;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BPlayerData extends Zeze.Transaction.Bean implements BPlayerDataReadOnly {
    public static final long TYPEID = 7410366972303016048L;

    private long _roleId;
    private String _name;
    private final Zeze.Transaction.Collections.PList2<codecbench.zeze.BItem> _items;
    private static final Zeze.Transaction.Collections.List2Meta<codecbench.zeze.BItem> meta1_items
            = Zeze.Transaction.Collections.List2Meta.get(codecbench.zeze.BItem.class);

    private final Zeze.Transaction.Collections.PList2<codecbench.zeze.BSkill> _skills;
    private static final Zeze.Transaction.Collections.List2Meta<codecbench.zeze.BSkill> meta1_skills
            = Zeze.Transaction.Collections.List2Meta.get(codecbench.zeze.BSkill.class);

    private final Zeze.Transaction.Collections.PList2<codecbench.zeze.BEquipment> _equips;
    private static final Zeze.Transaction.Collections.List2Meta<codecbench.zeze.BEquipment> meta1_equips
            = Zeze.Transaction.Collections.List2Meta.get(codecbench.zeze.BEquipment.class);

    private static final java.lang.invoke.VarHandle vh_roleId;
    private static final java.lang.invoke.VarHandle vh_name;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_roleId = _l_.findVarHandle(BPlayerData.class, "_roleId", long.class);
            vh_name = _l_.findVarHandle(BPlayerData.class, "_name", String.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public long getRoleId() {
        if (!isManaged())
            return _roleId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _roleId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _roleId;
    }

    public void setRoleId(long _v_) {
        if (!isManaged()) {
            _roleId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 1, vh_roleId, _v_));
    }

    @Override
    public String getName() {
        if (!isManaged())
            return _name;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _name;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 2);
        return log != null ? log.stringValue() : _name;
    }

    public void setName(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _name = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 2, vh_name, _v_));
    }

    public Zeze.Transaction.Collections.PList2<codecbench.zeze.BItem> getItems() {
        return _items;
    }

    @Override
    public Zeze.Transaction.Collections.PList2ReadOnly<codecbench.zeze.BItem, codecbench.zeze.BItemReadOnly> getItemsReadOnly() {
        return new Zeze.Transaction.Collections.PList2ReadOnly<>(_items);
    }

    public Zeze.Transaction.Collections.PList2<codecbench.zeze.BSkill> getSkills() {
        return _skills;
    }

    @Override
    public Zeze.Transaction.Collections.PList2ReadOnly<codecbench.zeze.BSkill, codecbench.zeze.BSkillReadOnly> getSkillsReadOnly() {
        return new Zeze.Transaction.Collections.PList2ReadOnly<>(_skills);
    }

    public Zeze.Transaction.Collections.PList2<codecbench.zeze.BEquipment> getEquips() {
        return _equips;
    }

    @Override
    public Zeze.Transaction.Collections.PList2ReadOnly<codecbench.zeze.BEquipment, codecbench.zeze.BEquipmentReadOnly> getEquipsReadOnly() {
        return new Zeze.Transaction.Collections.PList2ReadOnly<>(_equips);
    }

    @SuppressWarnings("deprecation")
    public BPlayerData() {
        _name = "";
        _items = new Zeze.Transaction.Collections.PList2<>(meta1_items);
        _items.variableId(3);
        _skills = new Zeze.Transaction.Collections.PList2<>(meta1_skills);
        _skills.variableId(4);
        _equips = new Zeze.Transaction.Collections.PList2<>(meta1_equips);
        _equips.variableId(5);
    }

    @SuppressWarnings("deprecation")
    public BPlayerData(long _roleId_, @Nullable String _name_) {
        _roleId = _roleId_;
        if (_name_ == null)
            _name_ = "";
        _name = _name_;
        _items = new Zeze.Transaction.Collections.PList2<>(meta1_items);
        _items.variableId(3);
        _skills = new Zeze.Transaction.Collections.PList2<>(meta1_skills);
        _skills.variableId(4);
        _equips = new Zeze.Transaction.Collections.PList2<>(meta1_equips);
        _equips.variableId(5);
    }

    @Override
    public void reset() {
        setRoleId(0);
        setName("");
        _items.clear();
        _skills.clear();
        _equips.clear();
        _unknown_ = null;
    }

    @Override
    public codecbench.zeze.BPlayerData.Data toData() {
        var _d_ = new codecbench.zeze.BPlayerData.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((codecbench.zeze.BPlayerData.Data)_o_);
    }

    public void assign(BPlayerData.Data _o_) {
        setRoleId(_o_._roleId);
        setName(_o_._name);
        _items.clear();
        for (var _e_ : _o_._items) {
            var _v_ = new codecbench.zeze.BItem();
            _v_.assign(_e_);
            _items.add(_v_);
        }
        _skills.clear();
        for (var _e_ : _o_._skills) {
            var _v_ = new codecbench.zeze.BSkill();
            _v_.assign(_e_);
            _skills.add(_v_);
        }
        _equips.clear();
        for (var _e_ : _o_._equips) {
            var _v_ = new codecbench.zeze.BEquipment();
            _v_.assign(_e_);
            _equips.add(_v_);
        }
        _unknown_ = null;
    }

    public void assign(BPlayerData _o_) {
        setRoleId(_o_.getRoleId());
        setName(_o_.getName());
        _items.clear();
        for (var _e_ : _o_._items)
            _items.add(_e_.copy());
        _skills.clear();
        for (var _e_ : _o_._skills)
            _skills.add(_e_.copy());
        _equips.clear();
        for (var _e_ : _o_._equips)
            _equips.add(_e_.copy());
        _unknown_ = _o_._unknown_;
    }

    public BPlayerData copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BPlayerData copy() {
        var _c_ = new BPlayerData();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BPlayerData _a_, BPlayerData _b_) {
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
        _s_.append("codecbench.zeze.BPlayerData: {\n");
        _s_.append(_i1_).append("roleId=").append(getRoleId()).append(",\n");
        _s_.append(_i1_).append("name=").append(getName()).append(",\n");
        _s_.append(_i1_).append("items=[");
        if (!_items.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _items) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_items.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("skills=[");
        if (!_skills.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _skills) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_skills.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("equips=[");
        if (!_equips.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _equips) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_equips.size()).append("]\n");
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
            long _x_ = getRoleId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            String _x_ = getName();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            var _x_ = _items.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BEAN);
                if (_x_ instanceof java.util.RandomAccess) {
                    for (int _j_ = 0; _j_ < _n_; _j_++) {
                        var _v_ = _x_.get(_j_);
                        _v_.encode(_o_);
                    }
                } else {
                    for (var _v_ : _x_) {
                        _v_.encode(_o_);
                    }
                }
            }
        }
        {
            var _x_ = _skills.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BEAN);
                if (_x_ instanceof java.util.RandomAccess) {
                    for (int _j_ = 0; _j_ < _n_; _j_++) {
                        var _v_ = _x_.get(_j_);
                        _v_.encode(_o_);
                    }
                } else {
                    for (var _v_ : _x_) {
                        _v_.encode(_o_);
                    }
                }
            }
        }
        {
            var _x_ = _equips.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BEAN);
                if (_x_ instanceof java.util.RandomAccess) {
                    for (int _j_ = 0; _j_ < _n_; _j_++) {
                        var _v_ = _x_.get(_j_);
                        _v_.encode(_o_);
                    }
                } else {
                    for (var _v_ : _x_) {
                        _v_.encode(_o_);
                    }
                }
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
            setRoleId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setRoleId(0);
        if (_i_ == 2) {
            setName(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setName("");
        if (_i_ == 3) {
            var _x_ = _items;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new codecbench.zeze.BItem(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _items.clear();
        if (_i_ == 4) {
            var _x_ = _skills;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new codecbench.zeze.BSkill(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _skills.clear();
        if (_i_ == 5) {
            var _x_ = _equips;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new codecbench.zeze.BEquipment(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _equips.clear();
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BPlayerData))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BPlayerData)_o_;
        if (getRoleId() != _b_.getRoleId())
            return false;
        if (!getName().equals(_b_.getName()))
            return false;
        if (!_items.equals(_b_._items))
            return false;
        if (!_skills.equals(_b_._skills))
            return false;
        if (!_equips.equals(_b_._equips))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _items.initRootInfo(_r_, this);
        _skills.initRootInfo(_r_, this);
        _equips.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _items.initRootInfoWithRedo(_r_, this);
        _skills.initRootInfoWithRedo(_r_, this);
        _equips.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getRoleId() < 0)
            return true;
        for (var _v_ : _items) {
            if (_v_.negativeCheck())
                return true;
        }
        for (var _v_ : _skills) {
            if (_v_.negativeCheck())
                return true;
        }
        for (var _v_ : _equips) {
            if (_v_.negativeCheck())
                return true;
        }
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _roleId = _o_.ReadLong(_t_); return true;
        case 2: _name = _o_.ReadString(_t_); return true;
        case 3: _items.applyDelta(_t_, _o_); return true;
        case 4: _skills.applyDelta(_t_, _o_); return true;
        case 5: _equips.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        setRoleId(_r_.getLong(_pn_ + "roleId"));
        setName(_r_.getString(_pn_ + "name"));
        if (getName() == null)
            setName("");
        Zeze.Serialize.Helper.decodeJsonList(_items, codecbench.zeze.BItem.class, _r_.getString(_pn_ + "items"));
        Zeze.Serialize.Helper.decodeJsonList(_skills, codecbench.zeze.BSkill.class, _r_.getString(_pn_ + "skills"));
        Zeze.Serialize.Helper.decodeJsonList(_equips, codecbench.zeze.BEquipment.class, _r_.getString(_pn_ + "equips"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        _s_.appendLong(_pn_ + "roleId", getRoleId());
        _s_.appendString(_pn_ + "name", getName());
        _s_.appendString(_pn_ + "items", Zeze.Serialize.Helper.encodeJson(_items));
        _s_.appendString(_pn_ + "skills", Zeze.Serialize.Helper.encodeJson(_skills));
        _s_.appendString(_pn_ + "equips", Zeze.Serialize.Helper.encodeJson(_equips));
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "roleId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "name", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "items", "list", "", "codecbench.zeze.BItem"));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "skills", "list", "", "codecbench.zeze.BSkill"));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "equips", "list", "", "codecbench.zeze.BEquipment"));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 7410366972303016048L;

    private long _roleId;
    private String _name;
    private java.util.ArrayList<codecbench.zeze.BItem.Data> _items;
    private java.util.ArrayList<codecbench.zeze.BSkill.Data> _skills;
    private java.util.ArrayList<codecbench.zeze.BEquipment.Data> _equips;

    public long getRoleId() {
        return _roleId;
    }

    public void setRoleId(long _v_) {
        _roleId = _v_;
    }

    public String getName() {
        return _name;
    }

    public void setName(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _name = _v_;
    }

    public java.util.ArrayList<codecbench.zeze.BItem.Data> getItems() {
        return _items;
    }

    public void setItems(java.util.ArrayList<codecbench.zeze.BItem.Data> _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _items = _v_;
    }

    public java.util.ArrayList<codecbench.zeze.BSkill.Data> getSkills() {
        return _skills;
    }

    public void setSkills(java.util.ArrayList<codecbench.zeze.BSkill.Data> _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _skills = _v_;
    }

    public java.util.ArrayList<codecbench.zeze.BEquipment.Data> getEquips() {
        return _equips;
    }

    public void setEquips(java.util.ArrayList<codecbench.zeze.BEquipment.Data> _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _equips = _v_;
    }

    @SuppressWarnings("deprecation")
    public Data() {
        _name = "";
        _items = new java.util.ArrayList<>();
        _skills = new java.util.ArrayList<>();
        _equips = new java.util.ArrayList<>();
    }

    @SuppressWarnings("deprecation")
    public Data(long _roleId_, @Nullable String _name_, java.util.@Nullable ArrayList<codecbench.zeze.BItem.Data> _items_, java.util.@Nullable ArrayList<codecbench.zeze.BSkill.Data> _skills_, java.util.@Nullable ArrayList<codecbench.zeze.BEquipment.Data> _equips_) {
        _roleId = _roleId_;
        if (_name_ == null)
            _name_ = "";
        _name = _name_;
        if (_items_ == null)
            _items_ = new java.util.ArrayList<>();
        _items = _items_;
        if (_skills_ == null)
            _skills_ = new java.util.ArrayList<>();
        _skills = _skills_;
        if (_equips_ == null)
            _equips_ = new java.util.ArrayList<>();
        _equips = _equips_;
    }

    @Override
    public void reset() {
        _roleId = 0;
        _name = "";
        _items.clear();
        _skills.clear();
        _equips.clear();
    }

    @Override
    public codecbench.zeze.BPlayerData toBean() {
        var _b_ = new codecbench.zeze.BPlayerData();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BPlayerData)_o_);
    }

    public void assign(BPlayerData _o_) {
        _roleId = _o_.getRoleId();
        _name = _o_.getName();
        _items.clear();
        for (var _e_ : _o_._items) {
            var _v_ = new codecbench.zeze.BItem.Data();
            _v_.assign(_e_);
            _items.add(_v_);
        }
        _skills.clear();
        for (var _e_ : _o_._skills) {
            var _v_ = new codecbench.zeze.BSkill.Data();
            _v_.assign(_e_);
            _skills.add(_v_);
        }
        _equips.clear();
        for (var _e_ : _o_._equips) {
            var _v_ = new codecbench.zeze.BEquipment.Data();
            _v_.assign(_e_);
            _equips.add(_v_);
        }
    }

    public void assign(BPlayerData.Data _o_) {
        _roleId = _o_._roleId;
        _name = _o_._name;
        _items.clear();
        for (var _e_ : _o_._items)
            _items.add(_e_.copy());
        _skills.clear();
        for (var _e_ : _o_._skills)
            _skills.add(_e_.copy());
        _equips.clear();
        for (var _e_ : _o_._equips)
            _equips.add(_e_.copy());
    }

    @Override
    public BPlayerData.Data copy() {
        var _c_ = new BPlayerData.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BPlayerData.Data _a_, BPlayerData.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BPlayerData.Data clone() {
        return (BPlayerData.Data)super.clone();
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
        _s_.append("codecbench.zeze.BPlayerData: {\n");
        _s_.append(_i1_).append("roleId=").append(_roleId).append(",\n");
        _s_.append(_i1_).append("name=").append(_name).append(",\n");
        _s_.append(_i1_).append("items=[");
        if (!_items.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _items) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_items.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("skills=[");
        if (!_skills.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _skills) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_skills.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("equips=[");
        if (!_equips.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _equips) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_equips.size()).append("]\n");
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
            long _x_ = _roleId;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            String _x_ = _name;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            var _x_ = _items;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.LIST);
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
        {
            var _x_ = _skills;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.LIST);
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
        {
            var _x_ = _equips;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.LIST);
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
            _roleId = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _roleId = 0;
        if (_i_ == 2) {
            _name = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _name = "";
        if (_i_ == 3) {
            var _x_ = _items;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new codecbench.zeze.BItem.Data(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _items.clear();
        if (_i_ == 4) {
            var _x_ = _skills;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new codecbench.zeze.BSkill.Data(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _skills.clear();
        if (_i_ == 5) {
            var _x_ = _equips;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new codecbench.zeze.BEquipment.Data(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _equips.clear();
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BPlayerData.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BPlayerData.Data)_o_;
        if (_roleId != _b_._roleId)
            return false;
        if (!_name.equals(_b_._name))
            return false;
        if (!_items.equals(_b_._items))
            return false;
        if (!_skills.equals(_b_._skills))
            return false;
        if (!_equips.equals(_b_._equips))
            return false;
        return true;
    }
}
}
