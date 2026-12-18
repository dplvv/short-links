package ru.dplvv.links.infra;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Properties;
import java.util.Set;
import ru.dplvv.links.core.LinkPolicy;

public record Settings(LinkPolicy policy, Duration cleanupInterval, Path dataFile) {
    private static final Set<String> KEYS =
            Set.of(
                    "short.prefix",
                    "link.ttl",
                    "link.maxVisits",
                    "link.maxUrlLength",
                    "code.length",
                    "code.attempts",
                    "cleanup.interval",
                    "data.file");

    public static Settings load(Path file) throws IOException {
        Properties p = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(reader);
        } catch (NoSuchFileException e) {
            throw new IOException(
                    "Не найден файл настроек "
                            + file
                            + ". Запустите программу из корня проекта или передайте путь к настройкам.",
                    e);
        }
        for (String key : p.stringPropertyNames()) {
            if (!KEYS.contains(key)) {
                throw new IllegalArgumentException("Неизвестный параметр " + key + ".");
            }
        }
        for (String key : KEYS) {
            if (p.getProperty(key, "").isBlank()) {
                throw new IllegalArgumentException("Отсутствует параметр " + key + ".");
            }
        }

        LinkPolicy policy =
                new LinkPolicy(
                        p.getProperty("short.prefix").strip(),
                        duration(p, "link.ttl"),
                        integer(p, "link.maxVisits"),
                        integer(p, "link.maxUrlLength"),
                        integer(p, "code.length"),
                        integer(p, "code.attempts"));
        Duration interval = duration(p, "cleanup.interval");
        if (interval.compareTo(Duration.ofMillis(100)) < 0
                || interval.compareTo(Duration.ofDays(1)) > 0) {
            throw new IllegalArgumentException("cleanup.interval должен быть от 100 мс до суток.");
        }
        return new Settings(policy, interval, Path.of(p.getProperty("data.file").strip()));
    }

    private static int integer(Properties p, String key) {
        try {
            return Integer.parseInt(p.getProperty(key).strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Параметр " + key + " должен быть целым числом.", e);
        }
    }

    private static Duration duration(Properties p, String key) {
        try {
            return Duration.parse(p.getProperty(key).strip());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(
                    "Укажите " + key + " в формате ISO 8601, например PT1H.", e);
        }
    }
}
