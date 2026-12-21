package Zeze.Transaction.Collections;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Changes;

public final class LogOneFixture {
    private LogOneFixture() {
    }

    public static byte[] encodeChildEdit(ByteBuffer key, Changes.Record record, int variableId) {
        if (!(record.getVariableChange(variableId) instanceof LogOne<?> captured) || captured.beanChange == null)
            throw new AssertionError("expected a captured LogOne child edit");

        var childOnly = new LogOne<>(captured.getBelong(), variableId, captured.getThis(), null);
        childOnly.beanChange = captured.beanChange;
        var root = new BeanChange(0, null);
        root.getVariablesOrNew().put(variableId, childOnly);

        var bb = ByteBuffer.Allocate();
        bb.WriteString("orders");
        bb.WriteByteBuffer(key);
        bb.WriteByte(Changes.Record.Edit);
        root.encode(bb);
        return bb.Copy();
    }
}
