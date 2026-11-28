package de.luluksa.xadiasend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.luluksa.xadiasend.config.MenuLink;
import java.net.URI;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MenuLinkTest {

	@Test
	void webUrlsAreAccepted() {
		assertEquals(Optional.of(new MenuLink("Stats", URI.create("https://stats.example.org/a?b=c"))),
				MenuLink.parse(" https://stats.example.org/a?b=c ", " Stats "));
		assertEquals("HTTP://a.de", MenuLink.parse("HTTP://a.de", "").orElseThrow().label());
	}

	@Test
	void unsafeOrBrokenUrlsAreRejected() {
		for (String url : new String[] {null, "", "  ", "javascript:alert(1)", "file:///etc/passwd", "a.de/x",
				"https://a b.de", "mailto:a@b.de", "https:///nohost"}) {
			assertTrue(MenuLink.parse(url, "x").isEmpty(), url);
		}
	}

	@Test
	void labelIsCleanedAndCapped() {
		assertEquals("ab", MenuLink.parse("https://a.de", "a\nb").orElseThrow().label());
		String label = MenuLink.parse("https://a.de", "x".repeat(500)).orElseThrow().label();
		assertEquals(MenuLink.MAX_LABEL_LENGTH, label.length());
	}
}
