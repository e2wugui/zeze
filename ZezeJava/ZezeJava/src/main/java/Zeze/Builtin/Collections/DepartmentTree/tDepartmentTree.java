// auto-generated @formatter:off
package Zeze.Builtin.Collections.DepartmentTree;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tDepartmentTree extends TableX<Zeze.Builtin.Collections.DepartmentTree.BDepartmentKey, Zeze.Builtin.Collections.DepartmentTree.BDepartmentTreeNode>
        implements TableReadOnly<Zeze.Builtin.Collections.DepartmentTree.BDepartmentKey, Zeze.Builtin.Collections.DepartmentTree.BDepartmentTreeNode, Zeze.Builtin.Collections.DepartmentTree.BDepartmentTreeNodeReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table(BDepartmentKey.class, BDepartmentTreeNode.class);

    public tDepartmentTree() {
        super(-1578893665, "Zeze_Builtin_Collections_DepartmentTree_tDepartmentTree");
    }

    public tDepartmentTree(String _s_) {
        super(-1578893665, "Zeze_Builtin_Collections_DepartmentTree_tDepartmentTree", _s_);
    }

    @Override
    public Class<Zeze.Builtin.Collections.DepartmentTree.BDepartmentKey> getKeyClass() {
        return Zeze.Builtin.Collections.DepartmentTree.BDepartmentKey.class;
    }

    @Override
    public Class<Zeze.Builtin.Collections.DepartmentTree.BDepartmentTreeNode> getValueClass() {
        return Zeze.Builtin.Collections.DepartmentTree.BDepartmentTreeNode.class;
    }

    public static final int VAR_ParentDepartment = 1;
    public static final int VAR_Children = 2;
    public static final int VAR_Name = 3;
    public static final int VAR_Managers = 4;
    public static final int VAR_Data = 5;

    @Override
    public Zeze.Builtin.Collections.DepartmentTree.BDepartmentKey decodeKey(ByteBuffer _os_) {
        return Zeze.Builtin.Collections.DepartmentTree.BDepartmentKey.readFrom(_os_);
    }

    @Override
    public ByteBuffer encodeKey(Zeze.Builtin.Collections.DepartmentTree.BDepartmentKey _v_) {
        return ByteBuffer.encode(_v_);
    }

    @Override
    protected void checkCustomKeyLength(String _t_, Zeze.Builtin.Collections.DepartmentTree.BDepartmentKey _k_) {
        if (17L + 3L * _k_.getOwner().length() > Zeze.Transaction.Database.eMaxKeyLength)
            super.checkCustomKeyLength(_t_, _k_);
    }

    @Override
    public Zeze.Builtin.Collections.DepartmentTree.BDepartmentKey decodeKeyResultSet(java.sql.ResultSet _s_) throws java.sql.SQLException {
        var _p_ = new java.util.ArrayList<String>();
        Zeze.Builtin.Collections.DepartmentTree.BDepartmentKey _v_;
        _p_.add("__key");
        try {
            _v_ = Zeze.Builtin.Collections.DepartmentTree.BDepartmentKey.readFromResultSet(_p_, _s_);
        } finally {
            _p_.removeLast();
        }
        return _v_;
    }

    @Override
    public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement _s_, Zeze.Builtin.Collections.DepartmentTree.BDepartmentKey _v_) {
        var _p_ = new java.util.ArrayList<String>();
        _p_.add("__key");
        _v_.encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
    }

    @Override
    public Zeze.Builtin.Collections.DepartmentTree.BDepartmentTreeNode newValue() {
        return new Zeze.Builtin.Collections.DepartmentTree.BDepartmentTreeNode();
    }

    @Override
    public @Nullable BDepartmentTreeNodeReadOnly getReadOnly(Zeze.Builtin.Collections.DepartmentTree.BDepartmentKey _k_) {
        return get(_k_);
    }
}
