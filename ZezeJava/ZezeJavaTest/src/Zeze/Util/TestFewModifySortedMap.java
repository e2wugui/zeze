package Zeze.Util;
import harness.Fast;
import org.junit.jupiter.api.Test;

import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

@Fast
public class TestFewModifySortedMap {
	@Test
	public void headExcludesAndTailIncludesBoundaryInLexicalOrder() {
		var sortedMap = new FewModifySortedMap<String, String>();
		sortedMap.putIfAbsent("/", "");
		sortedMap.putIfAbsent("/a/b", "");
		sortedMap.putIfAbsent("/a/b/c/d", "");

		sortedMap.putIfAbsent("/a/b2", "");
		var keys = List.of("/", "/a/b", "/a/b/c/d", "/a/b2");
		for (var boundary : List.of("/", "/a/b", "/a/b/c", "/a/b/c/d", "/a/b/c/d/e", "/e")) {
			assertEquals(keys.stream().filter(k -> k.compareTo(boundary) < 0).toList(),
					List.copyOf(sortedMap.headMap(boundary).keySet()), boundary);
			assertEquals(keys.stream().filter(k -> k.compareTo(boundary) >= 0).toList(),
					List.copyOf(sortedMap.tailMap(boundary).keySet()), boundary);
		}
	}
}
