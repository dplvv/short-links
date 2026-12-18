package ru.dplvv.links.infra;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.dplvv.links.core.LinkPolicy;
import ru.dplvv.links.core.LinkService;
import ru.dplvv.links.core.Notice;
import ru.dplvv.links.core.ShortLink;
import ru.dplvv.links.core.Snapshot;

class JsonLinkStoreTest {
    private static final String URL = "https://example.org/новости?q=a%20b#anchor";
    private static final Clock START =
            Clock.fixed(Instant.parse("2026-03-01T10:00:00Z"), ZoneOffset.UTC);
    private final List<URI> opened = new ArrayList<>();
    @TempDir Path temp;

    private LinkService service(JsonLinkStore store, Clock clock) throws IOException {
        var policy = new LinkPolicy("https://s.local/", Duration.ofDays(1), 100, 4096, 8, 64);
        return new LinkService(
                policy, store, opened::add, clock, new SecureCodes(policy.codeLength()));
    }

    @Test
    void persistsOwnerBlockedStateNoticesAndRetiredCodesAcrossRestarts() throws IOException {
        Path file = temp.resolve("data/links.json");
        ShortLink first;
        ShortLink second;
        String deletedCode;
        try (JsonLinkStore store = new JsonLinkStore(file)) {
            LinkService app = service(store, START);
            first = app.create(URL, 1);
            assertTrue(first.code().matches("[a-zA-Z0-9]{8}"));
            deletedCode = app.create("https://private.example.org/", 1).code();
            app.delete(deletedCode);
            app.startGuestSession();
            second = app.create(URL, 5);
            app.open(first.code());
            assertTrue(app.takeNotices().isEmpty());
        }

        assertFalse(Files.readString(file).contains("private.example.org"));
        try (JsonLinkStore store = new JsonLinkStore(file)) {
            LinkService app = service(store, START);
            assertEquals(second.owner(), app.currentUser().orElseThrow());
            assertEquals(List.of(second), app.list());
            assertTrue(store.load().retiredCodes().contains(deletedCode));
            assertThrows(IllegalStateException.class, () -> app.open(first.code()));
            app.switchTo(first.owner());
            assertTrue(app.list().get(0).blocked());
            assertEquals(Notice.Kind.LIMIT_REACHED, app.takeNotices().get(0).kind());
            app.startGuestSession();
        }

        try (JsonLinkStore store = new JsonLinkStore(file)) {
            LinkService app = service(store, START);
            assertTrue(app.currentUser().isEmpty());
            app.switchTo(first.owner());
            assertTrue(app.takeNotices().isEmpty());
        }
        assertEquals(List.of(URI.create(URL)), opened);
    }

    @Test
    void expiredWhileClosedIsRemovedOnStartupAndOwnerCanReadEventLater() throws IOException {
        Path file = temp.resolve("links.json");
        UUID owner;
        try (JsonLinkStore store = new JsonLinkStore(file)) {
            LinkService app = service(store, START);
            owner = app.create(URL, 2).owner();
            app.startGuestSession();
        }
        Clock tomorrow = Clock.offset(START, Duration.ofDays(1));
        try (JsonLinkStore store = new JsonLinkStore(file)) {
            LinkService app = service(store, tomorrow);
            assertTrue(app.takeNotices().isEmpty());
            assertTrue(store.load().links().isEmpty());
            assertFalse(Files.readString(file).contains("example.org"));
        }
        try (JsonLinkStore store = new JsonLinkStore(file)) {
            LinkService app = service(store, tomorrow);
            app.switchTo(owner);
            assertEquals(Notice.Kind.EXPIRED, app.takeNotices().get(0).kind());
        }
    }

    @Test
    void exclusiveLockIsReleasedOnClose() throws IOException {
        Path file = temp.resolve("links.json");
        try (JsonLinkStore first = new JsonLinkStore(file)) {
            assertEquals(Snapshot.empty(), first.load());
            assertThrows(IOException.class, () -> new JsonLinkStore(file));
        }
        try (JsonLinkStore next = new JsonLinkStore(file)) {
            next.save(Snapshot.empty());
            assertEquals(Snapshot.empty(), next.load());
        }
    }

    @Test
    void closedStoreCannotWriteOverLiveStore() throws IOException {
        Path file = temp.resolve("links.json");
        JsonLinkStore closed = new JsonLinkStore(file);
        closed.close();
        assertThrows(IOException.class, () -> closed.save(Snapshot.empty()));
        assertFalse(Files.exists(file));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-json", "{}", "null", "{\"users\": []}", "[]", "true false"})
    void malformedDataIsNeverReplacedWithAnEmptyDatabase(String text) throws IOException {
        Path file = temp.resolve("links.json");
        Files.writeString(file, text);
        try (JsonLinkStore store = new JsonLinkStore(file)) {
            assertThrows(IOException.class, () -> service(store, START));
        }
        assertEquals(text, Files.readString(file));
    }

    @Test
    void invalidProtocolInSavedDataDoesNotReachBrowser() throws IOException {
        Path file = temp.resolve("links.json");
        try (JsonLinkStore store = new JsonLinkStore(file)) {
            service(store, START).create(URL, 2);
        }
        String altered =
                Files.readString(file).replace("https://example.org", "file://example.org");
        Files.writeString(file, altered);
        try (JsonLinkStore store = new JsonLinkStore(file)) {
            assertThrows(IOException.class, () -> service(store, START));
        }
        assertEquals(altered, Files.readString(file));
        assertTrue(opened.isEmpty());
    }
}
