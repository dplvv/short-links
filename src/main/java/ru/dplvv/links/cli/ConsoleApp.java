package ru.dplvv.links.cli;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import ru.dplvv.links.core.LinkPolicy;
import ru.dplvv.links.core.LinkService;
import ru.dplvv.links.core.Notice;
import ru.dplvv.links.core.ShortLink;

public final class ConsoleApp {
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss z", Locale.ROOT)
                    .withZone(ZoneId.systemDefault());

    private final LinkService service;
    private final LinkPolicy policy;
    private final long intervalMillis;
    private final BufferedReader input;
    private final PrintWriter output;
    private boolean closed;

    public ConsoleApp(
            LinkService service, Duration interval, BufferedReader input, PrintWriter output) {
        this.service = service;
        this.policy = service.policy();
        this.intervalMillis = Math.min(interval.toMillis(), policy.ttl().toMillis());
        this.input = input;
        this.output = output;
    }

    public void run() throws IOException {
        output.println("Короткие ссылки | help — команды, exit — выход");
        showCreateExample();
        output.println("Для перехода вставьте полученную короткую ссылку и нажмите Enter.");
        showUser();
        refresh(false);
        prompt();

        var timer =
                Executors.newSingleThreadScheduledExecutor(
                        task -> {
                            Thread thread = new Thread(task, "link-expiry");
                            thread.setDaemon(true);
                            return thread;
                        });
        try {
            timer.scheduleWithFixedDelay(
                    () -> refresh(true), intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
            // Ожидание ввода не держит монитор консоли и не задерживает удаление по TTL.
            String line;
            while ((line = input.readLine()) != null) {
                if (!handle(line.strip())) {
                    break;
                }
            }
        } finally {
            synchronized (this) {
                closed = true;
            }
            timer.shutdownNow();
        }
    }

    private void showCreateExample() {
        String example = "https://example.org/article";
        try {
            policy.target(example);
        } catch (IllegalArgumentException unsuitableExample) {
            output.println("Формат команды — create <URL> <лимит>.");
            output.printf(
                    Locale.ROOT,
                    "Укажите внешний HTTP(S)-адрес до %d символов и лимит от 1 до %d.%n",
                    policy.maxUrlLength(),
                    policy.maxVisits());
            return;
        }
        output.println(
                "Для начала введите create " + example + " " + Math.min(3, policy.maxVisits()));
    }

    private synchronized boolean handle(String line) {
        try {
            if (line.equalsIgnoreCase("exit")) {
                output.println("До встречи!");
                return false;
            }
            if (!line.isEmpty()) {
                execute(line);
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            output.println("Ошибка: " + e.getMessage());
        } catch (IOException e) {
            output.println("Ошибка хранилища: " + e.getMessage());
        }
        refresh(false);
        prompt();
        return true;
    }

    private void execute(String line) throws IOException {
        String[] parts = line.split("\\s+");
        // Ссылку без команды разбираем по тем же правилам, что и аргумент open.
        if (parts.length == 1 && line.contains("/")) {
            open(line);
            return;
        }
        switch (parts[0].toLowerCase(Locale.ROOT)) {
            case "create" -> {
                expect(parts, 3, "create <URL> <лимит>");
                boolean first = service.currentUser().isEmpty();
                ShortLink link = service.create(parts[1], number(parts[2]));
                if (first) {
                    output.println(
                            "Ваш UUID: " + link.owner() + ". Сохраните его для команды use.");
                }
                output.println("Короткая ссылка: " + policy.shortUrl(link.code()));
                output.println(
                        "Лимит: "
                                + link.limit()
                                + ". Действует до "
                                + format(link.expiresAtMillis())
                                + ".");
            }
            case "open" -> {
                expect(parts, 2, "open <ссылка или код>");
                open(parts[1]);
            }
            case "list" -> {
                expect(parts, 1, "list");
                List<ShortLink> links = service.list();
                if (links.isEmpty()) {
                    output.println("Ссылок пока нет.");
                }
                links.forEach(this::showLink);
            }
            case "edit" -> {
                expect(parts, 3, "edit <ссылка или код> <новый URL>");
                showLink(service.changeTarget(parts[1], parts[2]));
            }
            case "limit" -> {
                expect(parts, 3, "limit <ссылка или код> <новый лимит>");
                showLink(service.changeLimit(parts[1], number(parts[2])));
            }
            case "delete" -> {
                expect(parts, 2, "delete <ссылка или код>");
                service.delete(parts[1]);
                output.println("Ссылка удалена.");
            }
            case "new" -> {
                expect(parts, 1, "new");
                var previous = service.currentUser();
                service.startGuestSession();
                previous.ifPresent(
                        id -> output.println("Для возврата в прежний профиль введите use " + id));
                showUser();
            }
            case "use" -> {
                expect(parts, 2, "use <UUID>");
                service.switchTo(userId(parts[1]));
                showUser();
            }
            case "whoami" -> {
                expect(parts, 1, "whoami");
                showUser();
            }
            case "help" -> {
                expect(parts, 1, "help");
                help();
            }
            default -> throw new IllegalArgumentException("Неизвестная команда. Введите help.");
        }
    }

    private void open(String reference) throws IOException {
        LinkService.OpenResult result = service.open(reference);
        output.println("Ссылка передана браузеру.");
        if (result.lastVisit() && !result.ownLink()) {
            output.println("Лимит исчерпан. Создайте новую ссылку командой create <URL> <лимит>.");
        }
    }

    private void showUser() {
        service.currentUser()
                .ifPresentOrElse(
                        id -> output.println("Текущий UUID: " + id),
                        () ->
                                output.println(
                                        "Гостевой режим. UUID появится при создании первой ссылки."));
    }

    private void showLink(ShortLink link) {
        output.println(policy.shortUrl(link.code()) + " → " + link.target());
        output.printf(
                "  Переходы: %d/%d. До %s. %s%n",
                link.visits(),
                link.limit(),
                format(link.expiresAtMillis()),
                link.blocked() ? "Заблокирована." : "Активна.");
    }

    private synchronized void refresh(boolean background) {
        if (closed) {
            return;
        }
        try {
            List<Notice> notices = service.takeNotices();
            if (notices.isEmpty()) {
                return;
            }
            if (background) {
                output.println();
            }
            for (Notice notice : notices) {
                String reason =
                        switch (notice.kind()) {
                            case LIMIT_REACHED -> "Лимит исчерпан, ссылка заблокирована.";
                            case EXPIRED -> "Срок действия истёк, ссылка удалена.";
                        };
                output.println(
                        "Уведомление | "
                                + format(notice.atMillis())
                                + " | "
                                + policy.shortUrl(notice.code())
                                + " | "
                                + reason
                                + " Создайте новую ссылку командой create <URL> <лимит>.");
                if (notice.kind() == Notice.Kind.LIMIT_REACHED) {
                    service.nextLimitForOwner(notice.code())
                            .ifPresent(
                                    next ->
                                            output.println(
                                                    "Для ещё одного перехода по прежней ссылке введите limit "
                                                            + notice.code()
                                                            + " "
                                                            + next
                                                            + "."));
                }
            }
        } catch (IOException e) {
            output.println("Ошибка фоновой проверки: " + e.getMessage());
        }
        if (background) {
            prompt();
        }
    }

    private void help() {
        output.println(
                """
                create <URL> <лимит>  Создать ссылку и при первом запросе получить UUID
                open <код>            Открыть адрес в браузере
                list                  Показать свои ссылки, счётчики и сроки
                edit <код> <URL>      Заменить исходный URL
                limit <код> <число>   Изменить общий лимит без сброса счётчика
                delete <код>          Удалить свою ссылку
                whoami                Показать текущий UUID
                new                   Перейти в гостевой режим для нового пользователя
                use <UUID>            Вернуться в созданный ранее профиль
                help                  Показать эту справку
                exit                  Завершить работу""");
        output.println(
                "Вместо кода можно передать короткую ссылку. Для перехода достаточно вставить её без команды.");
        output.println("Схему можно опустить. В пути и коде важен регистр букв.");
        output.println(
                "Владелец может увеличить исчерпанный лимит до максимума, пока действует ссылка.");
        output.printf(
                "Префикс: %s. Лимит: 1–%d. Срок действия: %s. Только HTTP(S), до %d символов.%n",
                policy.prefix(), policy.maxVisits(), policy.ttl(), policy.maxUrlLength());
    }

    private void prompt() {
        output.print("> ");
        output.flush();
    }

    private static String format(long millis) {
        return DATE.format(Instant.ofEpochMilli(millis));
    }

    private static void expect(String[] parts, int length, String usage) {
        if (parts.length != length) {
            throw new IllegalArgumentException("Используйте команду " + usage);
        }
    }

    private static int number(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "Лимит должен быть целым числом в допустимом диапазоне.", e);
        }
    }

    private static UUID userId(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) {
                return id;
            }
        } catch (IllegalArgumentException ignored) {
            // Отдельное понятное сообщение для всех некорректных форм UUID.
        }
        throw new IllegalArgumentException(
                "Неверный UUID. Нужен идентификатор в формате 8-4-4-4-12.");
    }
}
