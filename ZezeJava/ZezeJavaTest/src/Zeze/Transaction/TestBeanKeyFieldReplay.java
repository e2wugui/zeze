package Zeze.Transaction;

import java.util.ArrayList;
import java.util.Objects;

import Zeze.Serialize.ByteBuffer;
import demo.PageChange;
import demo.PageKey;
import demo.PagePosition;
import harness.Fast;
import harness.TableTemplate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证 BeanKey 主键、直接字段以及集合/GTable 中的 BeanKey 无需任何注册即可完整增量复现。 */
@Fast
public class TestBeanKeyFieldReplay {
	@Test
	public void beanKeyFieldsAndCollectionsReplayWithoutRegistration() throws Exception {
		var app = Map2TestSupport.newApp("BeanKeyFieldReplay");
		try {
			var table = new TableDynamic<PagePosition, PageChange>(app, "page_change_replay",
					new TableTemplate<>("page_change_replay", PagePosition.class, PageChange.class, ByteBuffer::encode, PagePosition::readFrom, PageChange::new));
			var records = new ArrayList<byte[]>();
			table.getChangeListenerMap().addListener((key, record) -> {
				var bytes = ByteBuffer.Allocate();
				record.encode(bytes);
				records.add(bytes.Copy());
			});
			var key = new PagePosition(2, 1);
			var next = new PagePosition(4, 3);
			var cursor = new PageKey("suffix", next, "tenant");
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.put(key, new PageChange());
				return Procedure.Success;
			}, "InsertPage").call());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				Objects.requireNonNull(table.get(key)).setCursor(cursor);
				return Procedure.Success;
			}, "ChangeCursor").call());
			var expected = ByteBuffer.Allocate();
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var row = Objects.requireNonNull(table.get(key));
				row.getHistory().add(key);
				row.getPositions().put(key, next);
				row.getCells().put(key, next, key);
				expected.Reset();
				row.encode(expected);
				return Procedure.Success;
			}, "ChangeCollections").call());
			assertEquals(3, records.size());
			assertEquals(key, table.decodeKey(table.encodeKey(key)));

			PageChange copy = null;
			for (var bytes : records) {
				var input = ByteBuffer.Wrap(bytes);
				copy = table.applyChange(copy, input);
				assertTrue(input.isEmpty());
			}
			assertEquals(cursor, Objects.requireNonNull(copy).getCursor());
			assertEquals(key, copy.getHistory().get(0));
			assertEquals(next, copy.getPositions().get(key));
			assertEquals(key, copy.getCells().get(key, next));
			assertArrayEquals(expected.Copy(), ByteBuffer.encode(copy).Copy());
		} finally {
			app.stop();
		}
	}
}
