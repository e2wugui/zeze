package Zeze;

import javax.xml.parsers.DocumentBuilderFactory;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@Fast
public class TestDruidPasswordPreservation {

	private static Element databaseElement() throws Exception {
		return DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument().createElement("DatabaseConf");
	}

	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(strings = {"  example secret\t ", " \t "})
	public void explicitPasswordPreservesWhitespace(String value) throws Exception {
		var element = databaseElement();
		element.setAttribute("Password", value);
		assertEquals(value, new Config.DruidConf(element).password);
	}

	@Test
	public void missingOrEmptyPasswordKeepsTheUrlFallback() throws Exception {
		var element = databaseElement();
		assertNull(new Config.DruidConf(element).password);
		element.setAttribute("Password", "");
		assertNull(new Config.DruidConf(element).password);
	}
}
