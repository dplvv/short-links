package ru.dplvv.links.infra;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SettingsTest {
    private static final Path DEFAULTS = Path.of("config/application.properties");
    @TempDir Path temp;

    @Test
    void shippedConfigurationUsesOneDayLifetime() throws IOException {
        Settings defaults = Settings.load(DEFAULTS);
        assertEquals(Duration.ofDays(1), defaults.policy().ttl());
        assertEquals("https://s.local/", defaults.policy().prefix());
        assertEquals(Path.of("data/links.json"), defaults.dataFile());
    }

    @Test
    void missingConfigNamesTheFileAndSuggestsFix() {
        IOException error =
                assertThrows(
                        IOException.class, () -> Settings.load(temp.resolve("missing.properties")));
        assertTrue(error.getMessage().contains("missing.properties"));
        assertTrue(error.getMessage().contains("корня проекта"));
    }

    @Test
    void readsCustomLifetimeAndLimitsFromFile() throws IOException {
        Path file = temp.resolve("local.properties");
        Files.writeString(
                file,
                """
            short.prefix=https://go.example/t/
            code.length=6
            code.attempts=12
            link.ttl=PT1H
            link.maxVisits=10
            link.maxUrlLength=512
            cleanup.interval=PT0.5S
            data.file=data/test.json
            """);
        Settings settings = Settings.load(file);
        assertEquals(Duration.ofHours(1), settings.policy().ttl());
        assertEquals(Duration.ofMillis(500), settings.cleanupInterval());
        assertEquals("https://go.example/t/ABC123", settings.policy().shortUrl("ABC123"));
        assertEquals(6, settings.policy().codeLength());
        assertEquals(12, settings.policy().generationAttempts());
        assertEquals(10, settings.policy().maxVisits());
        assertEquals(512, settings.policy().maxUrlLength());
        assertEquals(Path.of("data/test.json"), settings.dataFile());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "short.prefix=ftp://s.local/",
                "short.prefix=https://s.local",
                "short.prefix=https://s.local/?/",
                "code.length=3",
                "code.length=65",
                "code.attempts=0",
                "link.ttl=1 day",
                "link.ttl=PT0S",
                "link.ttl=P3651D",
                "link.maxVisits=0",
                "link.maxVisits=2147483648",
                "link.maxUrlLength=1",
                "cleanup.interval=PT0S",
                "cleanup.interval=P2D",
                "data.file=",
                "unknown.setting=1"
            })
    void invalidConfigurationStopsBeforeStartup(String override) throws IOException {
        Path file = temp.resolve("bad.properties");
        Files.writeString(file, Files.readString(DEFAULTS) + "\n" + override + "\n");
        assertThrows(IllegalArgumentException.class, () -> Settings.load(file));
    }
}
