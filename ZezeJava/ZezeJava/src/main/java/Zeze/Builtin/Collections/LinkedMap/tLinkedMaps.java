// auto-generated @formatter:off
package Zeze.Builtin.Collections.LinkedMap;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

// key: LinkedMap的Name
@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tLinkedMaps extends TableX<String, Zeze.Builtin.Collections.LinkedMap.BLinkedMap>
        implements TableReadOnly<String, Zeze.Builtin.Collections.LinkedMap.BLinkedMap, Zeze.Builtin.Collections.LinkedMap.BLinkedMapReadOnly> {
    public tLinkedMaps() {
        super(-72689413, "Zeze_Builtin_Collections_LinkedMap_tLinkedMaps");
    }

    public tLinkedMaps(String _s_) {
        super(-72689413, "Zeze_Builtin_Collections_LinkedMap_tLinkedMaps", _s_);
    }

    @Override
    public Class<String> getKeyClass() {
        return String.class;
    }

    @Override
    public Class<Zeze.Builtin.Collections.LinkedMap.BLinkedMap> getValueClass() {
        return Zeze.Builtin.Collections.LinkedMap.BLinkedMap.class;
    }

    @Override
    public void registerLogs(Zeze.Transaction.LogRegistration _r_) {
        Zeze.Builtin.Collections.LinkedMap.BLinkedMap.registerLogs(_r_);
    }

    public static final int VAR_HeadNodeId = 1;
    public static final int VAR_TailNodeId = 2;
    public static final int VAR_Count = 3;
    public static final int VAR_LastNodeId = 4;
    public static final int VAR_SerialNo = 5;

    @Override
    public String decodeKey(ByteBuffer _os_) {
        String _v_;
        _v_ = _os_.ReadString();
        return _v_;
    }

    @Override
    public ByteBuffer encodeKey(String _v_) {
        ByteBuffer _os_ = ByteBuffer.Allocate(16);
        _os_.WriteString(_v_);
        return _os_;
    }

    @Override
    public String decodeKeyResultSet(java.sql.ResultSet _s_) throws java.sql.SQLException {
        String _v_;
        _v_ = _s_.getString("__key");
        if (_v_ == null)
            _v_ = "";
        return _v_;
    }

    @Override
    public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement _s_, String _v_) {
        _s_.appendString("__key", _v_);
    }

    @Override
    public Zeze.Builtin.Collections.LinkedMap.BLinkedMap newValue() {
        return new Zeze.Builtin.Collections.LinkedMap.BLinkedMap();
    }

    @Override
    public @Nullable BLinkedMapReadOnly getReadOnly(String _k_) {
        return get(_k_);
    }
}
