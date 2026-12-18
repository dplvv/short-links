package ru.dplvv.links.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LinkServiceTest {
    private static final String URL = "https://example.org/news?a=1&b=2#section";
    private static final String ANOTHER_URL = "https://example.org/help";
    private static final Duration DAY = Duration.ofDays(1);

    private final MutableClock clock = new MutableClock();
    private final MemoryStore store = new MemoryStore();
    private final List<URI> opened = new ArrayList<>();
    private final Queue<String> codes = new ArrayDeque<>(List.of("Ab23", "ab23", "Cd45", "Ef67"));
    private LinkService service;

    @BeforeEach
    void start() throws IOException {
        service = createService(DAY, codes::remove, opened::add);
    }

    private LinkService createService(Duration ttl, Supplier<String> generator, Browser browser)
            throws IOException {
        LinkPolicy policy = new LinkPolicy("https://s.local/", ttl, 50, 512, 4, 3);
        return new LinkService(policy, store, browser, clock, generator);
    }

    @Test
    void assignsUuidOnlyAfterFirstValidCreation() throws IOException {
        assertTrue(service.currentUser().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.create("file:///bad", 1));
        assertTrue(service.currentUser().isEmpty());
        assertTrue(store.data.users().isEmpty());

        ShortLink first = service.create(URL, 2);
        ShortLink second = service.create(ANOTHER_URL, 3);
        assertEquals(first.owner(), service.currentUser().orElseThrow());
        assertEquals(4, first.owner().version());
        assertEquals(first.owner(), second.owner());
        assertEquals(List.of(first, second), service.list());
    }

    @Test
    void independentLinksForSameTargetInTwoAccounts() throws IOException {
        ShortLink first = service.create(URL, 2);
        service.startGuestSession();
        ShortLink second = service.create(URL, 1);
        assertNotEquals(first.owner(), second.owner());
        assertNotEquals(first.code(), second.code());
        assertEquals(List.of(second), service.list());
        service.open(second.code());
        service.switchTo(first.owner());
        assertEquals(List.of(first), service.list());
        assertTrue(service.takeNotices().isEmpty());
    }

    @Test
    void inventedUuidCannotBecomeActive() throws IOException {
        ShortLink first = service.create(URL, 1);
        assertThrows(IllegalArgumentException.class, () -> service.switchTo(UUID.randomUUID()));
        assertEquals(first.owner(), service.currentUser().orElseThrow());
    }

    @Test
    void onlyOwnerMayListChangeOrDelete() throws IOException {
        ShortLink first = service.create(URL, 2);
        service.startGuestSession();
        assertThrows(IllegalStateException.class, service::list);
        assertThrows(IllegalStateException.class, () -> service.delete(first.code()));
        service.create(URL, 10);
        assertThrows(
                IllegalStateException.class, () -> service.changeTarget(first.code(), ANOTHER_URL));
        assertThrows(IllegalStateException.class, () -> service.changeLimit(first.code(), 5));
        assertThrows(IllegalStateException.class, () -> service.delete(first.code()));
        service.switchTo(first.owner());
        assertEquals(List.of(first), service.list());
        service.delete(first.code());
        assertTrue(service.list().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.open(first.code()));
        assertTrue(opened.isEmpty());
    }

    @Test
    void collisionCheckIncludesActiveAndRetiredCodes() throws IOException {
        Queue<String> sequence =
                new ArrayDeque<>(List.of("A111", "A111", "B222", "A111", "B222", "C333"));
        service = createService(DAY, sequence::remove, opened::add);
        ShortLink a = service.create(URL, 1);
        ShortLink b = service.create(URL, 2);
        service.delete(a.code());
        ShortLink c = service.create(ANOTHER_URL, 1);
        assertEquals("B222", b.code());
        assertEquals("C333", c.code());
        assertThrows(IllegalArgumentException.class, () -> service.open(a.code()));
    }

    @Test
    void repeatedCollisionsFailWithoutOverwritingExistingLink() throws IOException {
        service = createService(DAY, () -> "same", opened::add);
        ShortLink first = service.create(URL, 2);
        assertThrows(IllegalStateException.class, () -> service.create(ANOTHER_URL, 1));
        assertEquals(List.of(first), service.list());
    }

    @Test
    void opensByFullUrlBareAddressAndCaseSensitiveCode() throws IOException {
        service.create(URL, 3);
        service.open("https://s.local/Ab23");
        service.open("s.local/Ab23");
        assertThrows(IllegalArgumentException.class, () -> service.open("ab23"));
        assertTrue(service.open("Ab23").lastVisit());
        assertEquals(List.of(URI.create(URL), URI.create(URL), URI.create(URL)), opened);
    }

    @Test
    void lastVisitBlocksImmediatelyAndNotifiesOwnerOnce() throws IOException {
        ShortLink link = service.create(URL, 2);
        assertFalse(service.open(link.code()).lastVisit());
        assertTrue(service.takeNotices().isEmpty());
        LinkService.OpenResult last = service.open(link.code());
        assertTrue(last.lastVisit());
        assertTrue(last.ownLink());
        assertTrue(service.list().get(0).blocked());
        assertThrows(IllegalStateException.class, () -> service.open(link.code()));
        assertEquals(2, opened.size());
        assertEquals(
                List.of(
                        new Notice(
                                link.owner(),
                                link.code(),
                                Notice.Kind.LIMIT_REACHED,
                                clock.millis())),
                service.takeNotices());
        assertTrue(service.takeNotices().isEmpty());
    }

    @Test
    void guestCanVisitWithoutCreatingAccountOrReceivingOwnersEvents() throws IOException {
        ShortLink link = service.create(URL, 1);
        service.startGuestSession();
        assertFalse(service.open(link.code()).ownLink());
        assertTrue(service.currentUser().isEmpty());
        assertTrue(service.takeNotices().isEmpty());
        service.switchTo(link.owner());
        assertEquals(1, service.takeNotices().size());
    }

    @Test
    void notificationWaitsForOwnerWhileOtherUserIsActive() throws IOException {
        ShortLink first = service.create(URL, 1);
        service.startGuestSession();
        ShortLink second = service.create(ANOTHER_URL, 1);
        LinkService.OpenResult visit = service.open(first.code());
        assertTrue(visit.lastVisit());
        assertFalse(visit.ownLink());
        assertTrue(service.takeNotices().isEmpty());
        assertEquals(List.of(second), service.list());
        service.switchTo(first.owner());
        assertEquals(first.code(), service.takeNotices().get(0).code());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 24})
    void exclusiveTtlBoundaryAndAutomaticExpiryOnAccess(int hours) throws IOException {
        Duration ttl = Duration.ofHours(hours);
        service = createService(ttl, codes::remove, opened::add);
        ShortLink link = service.create(URL, 3);
        assertEquals(clock.millis() + ttl.toMillis(), link.expiresAtMillis());
        clock.advance(ttl.minusMillis(1));
        service.open(link.code());
        clock.advance(Duration.ofMillis(1));
        assertThrows(IllegalArgumentException.class, () -> service.open(link.code()));
        assertEquals(1, opened.size());
        assertTrue(service.list().isEmpty());
        assertTrue(store.data.links().isEmpty());
        assertEquals(0, service.expireDue());
        assertEquals(
                List.of(new Notice(link.owner(), link.code(), Notice.Kind.EXPIRED, clock.millis())),
                service.takeNotices());
    }

    @Test
    void cleanupRemovesOnlyDueLinksAcrossAccounts() throws IOException {
        ShortLink first = service.create(URL, 2);
        clock.advance(Duration.ofHours(2));
        service.startGuestSession();
        ShortLink second = service.create(URL, 1);
        clock.advance(Duration.ofHours(22));
        assertEquals(1, service.expireDue());
        assertEquals(List.of(second), service.list());
        assertTrue(service.takeNotices().isEmpty());
        service.switchTo(first.owner());
        assertTrue(service.list().isEmpty());
        assertEquals(Notice.Kind.EXPIRED, service.takeNotices().get(0).kind());
    }

    @Test
    void restartAndChangedConfigDoNotExtendExistingLifetime() throws IOException {
        ShortLink first = service.create(URL, 2);
        clock.advance(DAY);
        LinkService restarted = createService(Duration.ofDays(2), codes::remove, opened::add);
        assertTrue(restarted.list().isEmpty());
        assertEquals(first.code(), restarted.takeNotices().get(0).code());
        assertEquals(
                clock.millis() + DAY.multipliedBy(2).toMillis(),
                restarted.create(URL, 3).expiresAtMillis());
    }

    @Test
    void editingDoesNotResetCounterOrLifetime() throws IOException {
        ShortLink first = service.create(URL, 2);
        service.open(first.code());
        clock.advance(Duration.ofHours(3));
        ShortLink changed = service.changeTarget(first.code(), ANOTHER_URL);
        assertEquals(first.expiresAtMillis(), changed.expiresAtMillis());
        assertEquals(1, changed.visits());
        assertThrows(IllegalArgumentException.class, () -> service.changeLimit(first.code(), 1));
        assertThrows(IllegalArgumentException.class, () -> service.changeLimit(first.code(), 51));
        assertThrows(
                IllegalArgumentException.class,
                () -> service.changeTarget(first.code(), "file:///x"));
        assertTrue(service.open(first.code()).lastVisit());
        assertEquals(List.of(URI.create(URL), URI.create(ANOTHER_URL)), opened);
        assertTrue(service.changeTarget(first.code(), URL).blocked());
        assertThrows(IllegalStateException.class, () -> service.open(first.code()));
        ShortLink raised = service.changeLimit(first.code(), 3);
        assertEquals(1, raised.remaining());
        assertEquals(first.expiresAtMillis(), raised.expiresAtMillis());
        assertTrue(service.open(first.code()).lastVisit());
    }

    @Test
    void failedBrowserRollsBackReservationAndNotification() throws IOException {
        service =
                createService(
                        DAY,
                        codes::remove,
                        uri -> {
                            throw new IOException("headless");
                        });
        ShortLink link = service.create(URL, 1);
        Snapshot before = store.data;
        IllegalStateException error =
                assertThrows(IllegalStateException.class, () -> service.open(link.code()));
        assertTrue(error.getMessage().contains("не засчитан"));
        assertEquals(before, store.data);
        assertEquals(List.of(link), service.list());
        assertTrue(service.takeNotices().isEmpty());
        assertTrue(createService(DAY, codes::remove, opened::add).open(link.code()).lastVisit());
    }

    @Test
    void storageFailureDoesNotLaunchBrowserOrChangeSession() throws IOException {
        store.failWrites = true;
        assertThrows(IOException.class, () -> service.create(URL, 2));
        assertTrue(service.currentUser().isEmpty());
        store.failWrites = false;
        ShortLink link = service.create(URL, 1);
        store.failWrites = true;
        assertThrows(IOException.class, () -> service.open(link.code()));
        assertThrows(IOException.class, service::startGuestSession);
        assertTrue(opened.isEmpty());
        assertEquals(List.of(link), service.list());
    }

    @Test
    void concurrentRequestsCannotExceedLimit() throws Exception {
        ShortLink link = service.create(URL, 5);
        var pool = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 32; i++) {
                results.add(
                        pool.submit(
                                () -> {
                                    start.await();
                                    try {
                                        service.open(link.code());
                                        return true;
                                    } catch (IllegalStateException expected) {
                                        assertTrue(expected.getMessage().contains("исчерпан"));
                                        return false;
                                    }
                                }));
            }
            start.countDown();
            int success = 0;
            for (Future<Boolean> result : results) {
                if (result.get(5, TimeUnit.SECONDS)) {
                    success++;
                }
            }
            assertEquals(5, success);
            assertEquals(5, opened.size());
            assertEquals(0, service.list().get(0).remaining());
            assertEquals(1, service.takeNotices().size());
        } finally {
            pool.shutdownNow();
        }
    }

    private static final class MemoryStore implements LinkStore {
        private Snapshot data = Snapshot.empty();
        private boolean failWrites;

        @Override
        public Snapshot load() {
            return data;
        }

        @Override
        public void save(Snapshot snapshot) throws IOException {
            if (failWrites) {
                throw new IOException("disk full");
            }
            data = snapshot;
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T12:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
