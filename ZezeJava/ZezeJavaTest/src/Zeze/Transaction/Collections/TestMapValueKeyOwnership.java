package Zeze.Transaction.Collections;

import java.util.Map;
import java.util.Set;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.Record;
import Zeze.Transaction.TableKey;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

@Fast
public class TestMapValueKeyOwnership {
    public static class Value extends Bean {
        private @Nullable Object key;

        public Value() {
        }

        @Override
        public @Nullable Object mapKey() {
            return key;
        }

        @Override
        public void mapKey(Object value) {
            key = value;
        }

        @Override
        public void encode(ByteBuffer bb) {
            bb.WriteByte(0);
        }

        @Override
        public void decode(IByteBuffer bb) {
            bb.ReadByte();
        }
    }

    private static void attach(Bean map, boolean redo) {
        var owner = new EmptyBean();
        var root = new Record.RootInfo(null, new TableKey(123, 1L));
        owner.initRootInfo(root, null);
        map.variableId(1);
        if (redo)
            map.initRootInfoWithRedo(root, owner);
        else
            map.initRootInfo(root, owner);
    }

    private static void verifyChangeKey(Bean map, Value value) {
        var log = (Map2ChangeBase<?, ?, ?>)map.createChange(null);
        var child = new BeanChange(0, value);
        log.addChild(map, child);
        var changed = ChangeFixture.changedSnapshot(log);
        assertEquals(Set.of(1), changed.keySet());
        assertSame(child, changed.get(1));
    }

    private static <M extends Bean & Map<Integer, Value>> void checkAlias(M map, M alias) {
        var value = new Value();
        map.put(1, value);
        attach(map, false);
        alias.put(2, value);
        assertEquals(1, value.mapKey());
        alias.putAll(Map.of(3, value));
        assertEquals(1, value.mapKey());
        assertSame(map, value.parent());
        verifyChangeKey(map, value);
    }

    private static <M extends Bean & Map<Integer, Value>> void checkAttachment(M map, M alias, boolean redo) {
        var value = new Value();
        map.put(1, value);
        alias.putAll(Map.of(2, value));
        attach(map, redo);
        assertEquals(1, value.mapKey());
        assertSame(map, value.parent());
        verifyChangeKey(map, value);
    }

    @Test
    public void transientMapsPreserveManagedValueKey() {
        checkAlias(new PMap2<>(Integer.class, Value.class), new PMap2<>(Integer.class, Value.class));
    }

    @Test
    public void transientSortedMapsPreserveManagedValueKey() {
        checkAlias(new PSortedMap2<>(Integer.class, Value.class), new PSortedMap2<>(Integer.class, Value.class));
    }

    @Test
    public void mapAttachmentBindsTheActualOwnerKey() {
        for (boolean redo : new boolean[]{false, true})
            checkAttachment(new PMap2<>(Integer.class, Value.class), new PMap2<>(Integer.class, Value.class), redo);
    }

    @Test
    public void sortedMapAttachmentBindsTheActualOwnerKey() {
        for (boolean redo : new boolean[]{false, true})
            checkAttachment(new PSortedMap2<>(Integer.class, Value.class), new PSortedMap2<>(Integer.class, Value.class), redo);
    }
}
