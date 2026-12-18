package ru.dplvv.links.cli;

import static org.junit.jupiter.api.Assertions.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.dplvv.links.core.Browser;
import ru.dplvv.links.core.LinkPolicy;
import ru.dplvv.links.core.LinkService;
import ru.dplvv.links.core.ShortLink;
import ru.dplvv.links.infra.JsonLinkStore;

class ConsoleAppTest {
    private static final String ORIGINAL = "https://example.org/a?x=5&lang=ru";
    private static final String SHORT = "https://s.local/AbC123";
    private static final Duration DAY = Duration.ofDays(1);
    private final Queue<String> codes = new ArrayDeque<>(List.of("AbC123", "Def456", "Ghi789"));
    private final List<URI> opened = new ArrayList<>();
    private JsonLinkStore store;
    private LinkService service;

    @BeforeEach
    void start(@TempDir Path temp) throws IOException {
        store = new JsonLinkStore(temp.resolve("data.json"));
        service = createService(DAY, opened::add);
    }

    @AfterEach
    void close() throws IOException {
        store.close();
    }

    private LinkService createService(Duration ttl, Browser browser) throws IOException {
        LinkPolicy policy = new LinkPolicy("https://s.local/", ttl, 50, 500, 6, 8);
        return new LinkService(policy, store, browser, Clock.systemUTC(), codes::remove);
    }

    private String run(String... lines) throws IOException {
        StringWriter result = new StringWriter();
        BufferedReader in = new BufferedReader(new StringReader(String.join("\n", lines)));
        new ConsoleApp(service, Duration.ofSeconds(30), in, new PrintWriter(result, true)).run();
        return result.toString();
    }

    @ParameterizedTest
    @CsvSource({"1, 1", "2, 2", "3, 3", "1000000, 3"})
    void welcomeExampleRespectsVisitLimit(int maxVisits, int expectedLimit) throws IOException {
        LinkPolicy policy = new LinkPolicy("https://s.local/", DAY, maxVisits, 500, 6, 8);
        service = new LinkService(policy, store, opened::add, Clock.systemUTC(), codes::remove);
        String example = "create https://example.org/article " + expectedLimit;
        assertTrue(run("exit").lines().anyMatch(("Для начала введите " + example)::equals));
        assertTrue(run(example, "exit").contains("Короткая ссылка: " + SHORT));
    }

    @Test
    void welcomeShowsSyntaxWhenExampleIsTooLong() throws IOException {
        LinkPolicy policy = new LinkPolicy("https://s.local/", DAY, 2, 10, 6, 8);
        service = new LinkService(policy, store, opened::add, Clock.systemUTC(), codes::remove);
        String output = run("create http:// 1", "create http://a.b 2", "exit");
        assertFalse(output.contains("https://example.org/"));
        assertTrue(output.contains("create <URL> <лимит>"));
        assertTrue(output.contains("до 10 символов"));
        assertTrue(output.contains("от 1 до 2"));
        assertTrue(output.contains("Нужен корректный HTTP(S) URL"));
        assertTrue(output.contains("Короткая ссылка: " + SHORT));
    }

    @Test
    void welcomeDoesNotSuggestServiceAddressAsTarget() throws IOException {
        LinkPolicy policy = new LinkPolicy("https://example.org/", DAY, 5, 500, 6, 8);
        service = new LinkService(policy, store, opened::add, Clock.systemUTC(), codes::remove);
        String welcome = run("create http:// 1", "exit");
        assertFalse(welcome.contains(policy.prefix()));
        assertTrue(welcome.contains("create <URL> <лимит>"));
        assertTrue(welcome.contains("Нужен корректный HTTP(S) URL"));
        assertTrue(run("create https://example.net 3", "exit").contains("Короткая ссылка:"));
    }

    @Test
    void createEditOpenListAndDeleteFromConsole() throws IOException {
        String output =
                run(
                        "help",
                        "create " + ORIGINAL + " 2",
                        "whoami",
                        SHORT,
                        "edit " + SHORT + " https://example.org/b",
                        "limit AbC123 3",
                        "s.local/AbC123",
                        "list",
                        "delete AbC123",
                        "list",
                        "exit",
                        "open AbC123");
        assertTrue(output.contains("create <URL> <лимит>"));
        assertTrue(output.contains("Ваш UUID: " + service.currentUser().orElseThrow()));
        assertTrue(output.contains("Короткая ссылка: " + SHORT));
        assertTrue(output.contains("Переходы: 2/3"));
        assertTrue(output.contains("Ссылка удалена"));
        assertTrue(output.contains("Ссылок пока нет"));
        assertFalse(output.contains("Ошибка"));
        assertEquals(List.of(URI.create(ORIGINAL), URI.create("https://example.org/b")), opened);
        assertTrue(store.load().links().isEmpty());
    }

    @Test
    void guestOpensLastVisitThenOwnerReceivesNotificationOnReturn() throws IOException {
        ShortLink link = service.create(ORIGINAL, 1);
        String output = run("new", SHORT, "create " + ORIGINAL + " 5", "list");
        assertTrue(output.contains("Лимит исчерпан. Создайте новую ссылку"));
        assertFalse(output.contains("Уведомление |"));
        assertNotEquals(link.owner(), service.currentUser().orElseThrow());
        assertEquals(1, store.load().notices().size());

        service = createService(DAY, opened::add);
        String returned = run("use " + link.owner(), "list", "open AbC123", "exit");
        assertTrue(returned.contains("Уведомление |"));
        assertTrue(returned.contains("Лимит исчерпан, ссылка заблокирована."));
        assertTrue(returned.contains("Переходы: 1/1"));
        assertTrue(returned.contains("Ошибка: Лимит исчерпан"));
        assertEquals(1, opened.size());
        assertTrue(store.load().notices().isEmpty());
    }

    @Test
    void malformedCommandsDoNotAbortSessionOrAllowSupplyingTtl() throws IOException {
        String output =
                run(
                        "",
                        "  unknown ",
                        "create " + ORIGINAL + " 1 PT5H",
                        "create " + ORIGINAL + " 2147483648",
                        "create " + ORIGINAL + " 0",
                        "create " + ORIGINAL + " 51",
                        "create http:// 1",
                        "list",
                        "whoami",
                        "  CREATE  " + ORIGINAL + "   2  ");
        assertTrue(output.contains("Неизвестная команда"));
        assertTrue(output.contains("Используйте команду create"));
        assertTrue(output.contains("Лимит должен быть целым"));
        assertTrue(output.contains("Допустимый лимит переходов от 1 до 50"));
        assertTrue(output.contains("Нужен корректный HTTP(S) URL"));
        assertTrue(output.contains("Сначала создайте ссылку"));
        assertEquals(1, service.list().size());
        ShortLink link = service.list().get(0);
        assertEquals(2, link.limit());
        assertEquals(DAY.toMillis(), link.expiresAtMillis() - link.createdAtMillis());
    }

    @Test
    void useRejectsShortOrUnknownUuidAndUserCannotManageOthersLinks() throws IOException {
        ShortLink first = service.create(ORIGINAL, 1);
        String output =
                run(
                        "new",
                        "use 1-2-3-4-5",
                        "use invalid",
                        "use " + UUID.randomUUID(),
                        "create https://example.org/other 10",
                        "edit AbC123 https://example.org/evil",
                        "limit AbC123 30",
                        "delete " + SHORT);
        assertTrue(output.contains("Неверный UUID"));
        assertTrue(output.contains("Пользователь с таким UUID не найден"));
        assertTrue(output.contains("только её владелец"));
        assertEquals(first, store.load().links().get(first.code()));
        assertFalse(output.contains(ORIGINAL));
    }

    @Test
    void browserErrorShowsActionableMessageAndRestoresLastVisit() throws IOException {
        service =
                createService(
                        DAY,
                        uri -> {
                            throw new IOException("Требуется графическая среда.");
                        });
        String output = run("create " + ORIGINAL + " 1", SHORT, "list");
        assertTrue(output.contains("Переход не засчитан. Требуется графическая среда."));
        assertTrue(output.contains("Переходы: 0/1"));
        assertFalse(output.contains("Уведомление |"));
        assertFalse(service.list().get(0).blocked());
    }

    @Test
    @Timeout(10)
    void backgroundCleanupRunsWhileBlockedOnConsoleInput() throws IOException {
        service = createService(Duration.ofSeconds(1), opened::add);
        CountDownLatch delivered = new CountDownLatch(1);
        PrintWriter out =
                new PrintWriter(new StringWriter(), true) {
                    @Override
                    public void println(String line) {
                        super.println(line);
                        if (line.contains("Срок действия истёк, ссылка удалена.")) {
                            delivered.countDown();
                        }
                    }
                };
        BufferedReader in =
                new BufferedReader(new StringReader("")) {
                    private boolean first = true;

                    @Override
                    public String readLine() throws IOException {
                        if (first) {
                            first = false;
                            return "create " + ORIGINAL + " 1";
                        }
                        // Пока пользователь не ввёл вторую команду, ожидаем событие от таймера.
                        try {
                            assertTrue(delivered.await(6, TimeUnit.SECONDS));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IOException(e);
                        }
                        assertTrue(store.load().links().isEmpty());
                        return "exit";
                    }
                };
        new ConsoleApp(service, Duration.ofMillis(100), in, out).run();
        assertTrue(store.load().notices().isEmpty());
    }

    @Test
    void fullBareAndExplicitPortReferencesWorkForVisitsAndOwnerCommands() throws IOException {
        String output =
                run(
                        "create " + ORIGINAL + " 5",
                        "HTTPS://S.LOCAL:443/AbC123",
                        "open s.Local:443/AbC123",
                        "edit s.LOCAL/AbC123 https://example.org/b",
                        "limit https://S.LOCAL:443/AbC123 4",
                        "//S.LOCAL/AbC123",
                        "list",
                        "delete HTTPS://s.local/AbC123");
        assertFalse(output.contains("Ошибка"), output);
        assertTrue(output.contains("Переходы: 3/4"));
        assertEquals(
                List.of(
                        URI.create(ORIGINAL),
                        URI.create(ORIGINAL),
                        URI.create("https://example.org/b")),
                opened);
        assertTrue(store.load().links().isEmpty());
    }

    @Test
    void customPortAndPathAreRequiredAndCodeRemainsCaseSensitive() throws IOException {
        LinkPolicy policy = new LinkPolicy("https://S.Local:8443/Go/", DAY, 50, 500, 6, 8);
        service = new LinkService(policy, store, opened::add, Clock.systemUTC(), codes::remove);
        String output =
                run(
                        "create " + ORIGINAL + " 2",
                        "s.local/Go/AbC123",
                        "https://elsewhere.org:8443/Go/AbC123",
                        "s.local:8443/go/AbC123",
                        "open s.local:8443/Go/abc123",
                        "S.LOCAL:8443/Go/AbC123",
                        "list");
        assertEquals(
                3,
                output.lines().filter(line -> line.contains("Ожидается короткая ссылка")).count());
        assertTrue(output.contains("Проверьте код и регистр букв."));
        assertTrue(output.contains("Переходы: 1/2"));
        assertEquals(List.of(URI.create(ORIGINAL)), opened);
    }

    @Test
    void guestAndOwnerGetNextStepsForExpiredAndUnknownReferences() throws IOException {
        Clock start = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        LinkPolicy policy = service.policy();
        service = new LinkService(policy, store, opened::add, start, codes::remove);
        ShortLink link = service.create(ORIGINAL, 1);
        service.startGuestSession();
        service =
                new LinkService(
                        policy, store, opened::add, Clock.offset(start, DAY), codes::remove);
        String guest = run(SHORT, "open NotIssued");
        String owner = run("use " + link.owner(), "open AbC123", "open NotIssued");
        for (String output : List.of(guest, owner)) {
            assertTrue(
                    output.contains(
                            "Ссылка удалена или срок её действия истёк. Создайте новую ссылку командой create <URL> <лимит>."));
            assertTrue(
                    output.contains(
                            "Ссылка не найдена. Проверьте код и регистр букв. Создайте новую ссылку командой create <URL> <лимит>."));
            assertFalse(output.contains("limit AbC123"));
        }
        assertFalse(guest.contains("Уведомление |"));
        assertEquals(1, owner.lines().filter(line -> line.contains("Уведомление |")).count());
        assertTrue(
                owner.contains(
                        "Срок действия истёк, ссылка удалена. Создайте новую ссылку командой create <URL> <лимит>."));
        assertTrue(opened.isEmpty());
    }

    @Test
    void limitHintIsUsableAndOnlyGivenToOwnerBelowConfiguredMaximum() throws IOException {
        LinkPolicy policy = new LinkPolicy("https://s.local/", DAY, 2, 500, 6, 8);
        service = new LinkService(policy, store, opened::add, Clock.systemUTC(), codes::remove);
        ShortLink link = service.create(ORIGINAL, 1);
        String guest = run("new", SHORT, SHORT);
        assertEquals(
                2,
                guest.lines()
                        .filter(
                                line ->
                                        line.contains(
                                                "Лимит исчерпан. Создайте новую ссылку командой create <URL> <лимит>."))
                        .count());
        assertFalse(guest.contains("limit AbC123"));
        String owner = run("use " + link.owner());
        assertTrue(owner.contains("limit AbC123 2"));
        assertTrue(run(SHORT).contains("limit AbC123 2"));
        String maximum = run("limit AbC123 2", SHORT, SHORT, "list");
        assertTrue(maximum.contains("Переходы: 2/2"));
        assertTrue(maximum.contains("Создайте новую ссылку командой create <URL> <лимит>."));
        assertFalse(maximum.contains("limit AbC123"));
        assertEquals(2, opened.size());
    }

    @Test
    void delayedLimitNoticeDoesNotSuggestIncreasingAnExpiredLink() throws IOException {
        Clock start = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        LinkPolicy policy = service.policy();
        service = new LinkService(policy, store, opened::add, start, codes::remove);
        ShortLink link = service.create(ORIGINAL, 1);
        run("new", SHORT);
        assertTrue(service.nextLimitForOwner(link.code()).isEmpty());
        service =
                new LinkService(
                        policy, store, opened::add, Clock.offset(start, DAY), codes::remove);
        String owner = run("use " + link.owner());
        assertTrue(owner.contains("Лимит исчерпан"));
        assertTrue(owner.contains("Срок действия истёк, ссылка удалена."));
        assertFalse(owner.contains("limit AbC123"));
        assertTrue(run("list").contains("Ссылок пока нет."));
        assertEquals(1, opened.size());
    }
}
