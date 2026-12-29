// auto-generated @formatter:off
package Zeze.Builtin.Collections.LinkedMap;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tValueIdToNodeId extends TableX<Zeze.Builtin.Collections.LinkedMap.BLinkedMapKey, Zeze.Builtin.Collections.LinkedMap.BLinkedMapNodeId>
        implements TableReadOnly<Zeze.Builtin.Collections.LinkedMap.BLinkedMapKey, Zeze.Builtin.Collections.LinkedMap.BLinkedMapNodeId, Zeze.Builtin.Collections.LinkedMap.BLinkedMapNodeIdReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table(BLinkedMapKey.class, BLinkedMapNodeId.class);

    public tValueIdToNodeId() {
        super(-1128401683, "Zeze_Builtin_Collections_LinkedMap_tValueIdToNodeId");
    }

    public tValueIdToNodeId(String _s_) {
        super(-1128401683, "Zeze_Builtin_Collections_LinkedMap_tValueIdToNodeId", _s_);
    }

    @Override
    public Class<Zeze.Builtin.Collections.LinkedMap.BLinkedMapKey> getKeyClass() {
        return Zeze.Builtin.Collections.LinkedMap.BLinkedMapKey.class;
    }

    @Override
    public Class<Zeze.Builtin.Collections.LinkedMap.BLinkedMapNodeId> getValueClass() {
        return Zeze.Builtin.Collections.LinkedMap.BLinkedMapNodeId.class;
    }

    public static final int VAR_NodeId = 1;
    public static final int VAR_SerialNo = 2;

    @Override
    public Zeze.Builtin.Collections.LinkedMap.BLinkedMapKey decodeKey(ByteBuffer _os_) {
        return Zeze.Builtin.Collections.LinkedMap.BLinkedMapKey.readFrom(_os_);
    }

    @Override
    public ByteBuffer encodeKey(Zeze.Builtin.Collections.LinkedMap.BLinkedMapKey _v_) {
        return ByteBuffer.encode(_v_);
    }

    @Override
    protected void checkCustomKeyLength(String _t_, Zeze.Builtin.Collections.LinkedMap.BLinkedMapKey _k_) {
        if (13L + 3L * _k_.getName().length() + 3L * _k_.getValueId().length() > Zeze.Transaction.Database.eMaxKeyLength)
            super.checkCustomKeyLength(_t_, _k_);
    }

    @Override
    public Zeze.Builtin.Collections.LinkedMap.BLinkedMapKey decodeKeyResultSet(java.sql.ResultSet _s_) throws java.sql.SQLException {
        var _p_ = new java.util.ArrayList<String>();
        Zeze.Builtin.Collections.LinkedMap.BLinkedMapKey _v_;
        _p_.add("__key");
        try {
            _v_ = Zeze.Builtin.Collections.LinkedMap.BLinkedMapKey.readFromResultSet(_p_, _s_);
        } finally {
            _p_.removeLast();
        }
        return _v_;
    }

    @Override
    public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement _s_, Zeze.Builtin.Collections.LinkedMap.BLinkedMapKey _v_) {
        var _p_ = new java.util.ArrayList<String>();
        _p_.add("__key");
        _v_.encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
    }

    @Override
    public Zeze.Builtin.Collections.LinkedMap.BLinkedMapNodeId newValue() {
        return new Zeze.Builtin.Collections.LinkedMap.BLinkedMapNodeId();
    }

    @Override
    public @Nullable BLinkedMapNodeIdReadOnly getReadOnly(Zeze.Builtin.Collections.LinkedMap.BLinkedMapKey _k_) {
        return get(_k_);
    }
}
