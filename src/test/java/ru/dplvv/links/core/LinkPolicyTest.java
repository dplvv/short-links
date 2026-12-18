package ru.dplvv.links.core;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class LinkPolicyTest {
    private final LinkPolicy policy =
            new LinkPolicy("https://s.local/", Duration.ofDays(1), 50, 100, 8, 20);

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
            strings = {
                " ",
                "example.org",
                "//example.org",
                "https:///path",
                "ftp://example.org",
                "file:///etc/hosts",
                "javascript:alert(1)",
                "data:text/html,test",
                "https://user:pass@example.org",
                "http://example.org/a b",
                "https://example.org:0",
                "https://example.org:65536",
                "https://example.org:",
                "https://example.org:bad",
                "https://127.1.2.999",
                "http://bad_name.org",
                "http://example.org/%ZZ",
                "https://s.local/Abcd",
                "HTTPS://S.LOCAL:443/Abcd",
                "https://s.local./Abcd"
            })
    void rejectsMalformedUnsafeOrRecursiveAddresses(String url) {
        assertThrows(IllegalArgumentException.class, () -> policy.target(url));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://example.org/news?x=1&y=2#top",
                "http://localhost:8080/a%20b",
                "https://[::1]:65535/a",
                "HTTP://127.0.0.1:80/",
                "https://example.org/путь"
            })
    void preservesValidAddresses(String url) {
        assertEquals(url, policy.target(url).toString());
    }

    @Test
    void normalizesInternationalHostWithoutDoubleEscapingQuery() {
        assertEquals(
                "https://xn--e1afmkfd.xn--p1ai/a%20b?x=%2F#test",
                policy.target("https://пример.рф/a%20b?x=%2F#test").toString());
    }

    @Test
    void rejectsLossyInternationalLabelsWithoutChangingTheDestination() {
        assertThrows(
                IllegalArgumentException.class, () -> policy.target("https://faß.example/path"));
        assertThrows(
                IllegalArgumentException.class, () -> policy.target("https://имя.те\u00adст.рф/"));
    }

    @Test
    void mixedPunycodeAndUnicodeLabelsKeepCaseNormalizationAndTrailingDot() {
        assertEquals(
                "https://xn--e1afmkfd.xn--p1ai.:8443/a?x=%2F#b",
                policy.target("https://xn--e1afmkfd.РФ.:8443/a?x=%2F#b").toString());
        assertEquals(policy.target("https://мой.рф/"), policy.target("https://МОИ\u0306\u3002рф/"));
    }

    @Test
    void sameOriginUsesDefaultPortAndTreatsEmptyPathAsRoot() {
        for (String url :
                new String[] {
                    "https://s.local", "https://s.local?query=a", "HTTPS://S.LOCAL.:443#x"
                }) {
            assertThrows(IllegalArgumentException.class, () -> policy.target(url));
        }
        assertDoesNotThrow(() -> policy.target("https://s.local:8443/path"));
        assertDoesNotThrow(() -> policy.target("http://s.local:443/path"));
        assertDoesNotThrow(() -> policy.target("http://s.local/path"));
    }

    @Test
    void customPrefixOnlyReservesItsOwnOriginAndPath() {
        LinkPolicy custom =
                new LinkPolicy("http://s.local:80/go/", Duration.ofDays(1), 50, 100, 8, 20);
        assertThrows(IllegalArgumentException.class, () -> custom.target("http://s.local/go/abc"));
        assertThrows(
                IllegalArgumentException.class, () -> custom.target("http://s.local/x/../go/abc"));
        assertDoesNotThrow(() -> custom.target("http://s.local"));
        assertDoesNotThrow(() -> custom.target("http://s.local/good/abc"));
        assertDoesNotThrow(() -> custom.target("http://s.local:81/go/abc"));
        assertDoesNotThrow(() -> custom.target("https://s.local/go/abc"));
    }

    @Test
    void respectsConfiguredLengthAtBoundary() {
        String base = "https://example.org/";
        String url = base + "x".repeat(policy.maxUrlLength() - base.length());
        assertEquals(url, policy.target(url).toString());
        assertThrows(IllegalArgumentException.class, () -> policy.target(url + "x"));
    }

    @Test
    void enforcesDomainAndLabelLengthsForAsciiHosts() {
        String label = "a".repeat(63);
        assertDoesNotThrow(() -> policy.target("https://" + label + ".org"));
        assertThrows(
                IllegalArgumentException.class, () -> policy.target("https://" + label + "a.org"));
        LinkPolicy wide = new LinkPolicy("https://s.local/", Duration.ofDays(1), 50, 1000, 8, 20);
        String host = String.join(".", label, label, label, label);
        assertThrows(IllegalArgumentException.class, () -> wide.target("https://" + host));
    }

    @Test
    void permitsLimitsInsideConfiguredRangeOnly() {
        assertDoesNotThrow(() -> policy.validateLimit(1));
        assertDoesNotThrow(() -> policy.validateLimit(50));
        for (int invalid : new int[] {Integer.MIN_VALUE, -1, 0, 51, Integer.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> policy.validateLimit(invalid));
        }
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
            strings = {
                "https://s.local/",
                "https://s.local.evil/x",
                "https://s.local/x?a=1",
                "https://s.local/x#top",
                "s.local/../x",
                "x/y",
                "абв"
            })
    void rejectsMalformedShortReferences(String reference) {
        assertThrows(IllegalArgumentException.class, () -> policy.codeOf(reference));
    }

    @ParameterizedTest
    @CsvSource({
        "https://s.local/, HttPS://S.LOCAL:443/AbC123",
        "https://S.local:443/, https://s.local/AbC123",
        "https://s.local/, s.LOCAL:443/AbC123",
        "https://s.local/, //S.LOCAL/AbC123",
        "http://example.org/Go/, HTTP://EXAMPLE.ORG:80/Go/AbC123",
        "http://example.org:80/Go/, EXAMPLE.org/Go/AbC123",
        "https://s.local:8443/go/, s.local:8443/go/AbC123",
        "https://s.local:8443/go/, //S.LOCAL:8443/go/AbC123",
        "https://[::1]:443/Go/, [::1]/Go/AbC123",
        "https://example.org/a%20b/, https://EXAMPLE.ORG:443/a%20b/AbC123"
    })
    void acceptsEquivalentServiceAddresses(String prefix, String input) {
        LinkPolicy custom = new LinkPolicy(prefix, Duration.ofDays(1), 50, 10, 6, 8);
        assertEquals("AbC123", custom.codeOf(input));
        assertEquals("AbC123", custom.codeOf(custom.shortUrl("AbC123")));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://s.local/Go/AbC123",
                "https://s.local:80/Go/AbC123",
                "s.local:8443/Go/AbC123",
                "other.example/Go/AbC123",
                "https://s.local.example/Go/AbC123",
                "https://name@s.local/Go/AbC123",
                "https://s.local/go/AbC123",
                "https://s.local/Goo/AbC123",
                "https://s.local/Go/extra/AbC123",
                "https://s.local/Go/../Go/AbC123",
                "https://s.local/%47o/AbC123",
                "https://s.local/Go/%41bC123",
                "https://s.local/Go/AbC123/",
                "https://s.local/Go/AbC123?more",
                "https://s.local/Go/AbC123#top",
                "https://s.local/Go/AbC123?",
                "https://s.local/Go/AbC123#"
            })
    void rejectsOtherOriginsOrModifiedShortPaths(String reference) {
        LinkPolicy custom =
                new LinkPolicy("https://s.local/Go/", Duration.ofDays(1), 50, 500, 6, 8);
        assertThrows(IllegalArgumentException.class, () -> custom.codeOf(reference));
    }
}
