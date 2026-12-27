package Zeze.Transaction.Collections;

import java.util.Map;
import java.util.Set;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.DynamicBean;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.GTable.BeanMap1;
import Zeze.Transaction.GTable.BeanMap2;
import Zeze.Transaction.Record;
import Zeze.Transaction.TableKey;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestMapValueKeyOwnership {
    public static class Value extends MapValueBean {
        @Override
        public void encode(ByteBuffer bb) {
            bb.WriteByte(0);
        }

        @Override
        public void decode(IByteBuffer bb) {
            bb.ReadByte();
        }
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    public void rawMetadataRejectsOrdinaryBeans() {
        Class plain = EmptyBean.class;
        assertThrows(IllegalArgumentException.class, () -> Map2Meta.get(Integer.class, plain));
        assertThrows(IllegalArgumentException.class, () -> SortedMap2Meta.get(Integer.class, plain));
        assertThrows(IllegalArgumentException.class, () -> Map2Meta.create(Integer.class, plain, Value::new));
    }

    @Test
    public void mapKeyIsReadOnlyOutsideCollections() throws NoSuchMethodException {
        assertThrows(NoSuchMethodException.class, () -> Bean.class.getMethod("mapKey"));
        assertThrows(NoSuchMethodException.class, () -> Bean.class.getMethod("mapKey", Object.class));
        for (var type : new Class<?>[]{MapValueBean.class, demo.Module1.BValue.class,
                DynamicBean.class, BeanMap1.class, BeanMap2.class}) {
            assertEquals(Object.class, type.getMethod("mapKey").getReturnType());
            assertThrows(NoSuchMethodException.class, () -> type.getMethod("mapKey", Object.class));
            assertThrows(NoSuchMethodException.class, () -> type.getMethod("bindMapKey", Object.class));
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
        var changed = ChangeFixture.copyChanged(log);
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
    public void replayedValuesBindToTheFinalOwnerAcrossMapTypes() {
        for (boolean redo : new boolean[]{false, true}) {
            var map = new PMap2<>(Integer.class, Value.class);
            var sorted = new PSortedMap2<>(Integer.class, Value.class);
            checkReplay(map, map.getMeta(), new PSortedMap2<>(Integer.class, Value.class), redo);
            checkReplay(sorted, sorted.getMeta(), new PMap2<>(Integer.class, Value.class), redo);
        }
    }

    private static <M extends Bean & Map<Integer, Value>> void checkReplay(
            M target, BeanValueMapMeta<Integer, Value> meta, Map<Integer, Value> alias, boolean redo) {
        var bytes = ByteBuffer.Allocate();
        MapDeltaCodec.encodeBeans(bytes, meta, Map.of(1, new Value()), Map.of());
        target.applyDelta(bytes);
        var value = java.util.Objects.requireNonNull(target.get(1));
        assertFalse(value.isManaged());
        assertSame(target, value.parent());
        assertEquals(1, value.mapKey());
        alias.put(2, value);
        assertEquals(2, value.mapKey());
        attach(target, redo);
        assertTrue(value.isManaged());
        assertSame(target, value.parent());
        assertEquals(1, value.mapKey());
        verifyChangeKey(target, value);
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
