package ru.dplvv.links.core;

import java.net.URI;
import java.time.Duration;
import java.util.regex.Pattern;

/** Общие для всех владельцев правила создания и распознавания ссылок. */
public record LinkPolicy(
        String prefix,
        Duration ttl,
        int maxVisits,
        int maxUrlLength,
        int codeLength,
        int generationAttempts) {
    private static final Pattern CODE = Pattern.compile("[a-zA-Z0-9]{1,64}");

    public LinkPolicy {
        URI base = WebUrl.parse(prefix, 2048);
        if (!prefix.endsWith("/")
                || base.getRawQuery() != null
                || base.getRawFragment() != null
                || !prefix.equals(base.toASCIIString())
                || !base.normalize().equals(base)) {
            throw new IllegalArgumentException(
                    "Префикс должен быть ASCII-адресом без параметров и якоря, с / на конце.");
        }
        if (ttl == null
                || ttl.compareTo(Duration.ofSeconds(1)) < 0
                || ttl.compareTo(Duration.ofDays(3650)) > 0) {
            throw new IllegalArgumentException("TTL должен быть от 1 секунды до 3650 суток.");
        }
        if (maxVisits <= 0 || maxUrlLength < 10 || maxUrlLength > 1_000_000) {
            throw new IllegalArgumentException(
                    "Максимум переходов должен быть положительным, длина URL — от 10 до 1 000 000.");
        }
        if (codeLength < 4
                || codeLength > 64
                || generationAttempts < 1
                || generationAttempts > 10000) {
            throw new IllegalArgumentException(
                    "Длина кода должна быть от 4 до 64, число попыток генерации — от 1 до 10 000.");
        }
    }

    /** Проверяет исходный URL по текущим настройкам, исключая адреса самого сервиса. */
    public URI target(String value) {
        URI address = WebUrl.parse(value, maxUrlLength);
        URI base = URI.create(prefix);
        String path = address.normalize().getPath();
        if (WebUrl.sameOrigin(address, base)
                && (path.isEmpty() ? "/" : path).startsWith(base.getPath())) {
            throw new IllegalArgumentException(
                    "Адрес сервиса нельзя использовать как исходный URL.");
        }
        return address;
    }

    void validateLimit(int limit) {
        if (limit < 1 || limit > maxVisits) {
            throw new IllegalArgumentException(
                    "Допустимый лимит переходов от 1 до " + maxVisits + ".");
        }
    }

    static boolean validCode(String code) {
        return code != null && CODE.matcher(code).matches();
    }

    public String shortUrl(String code) {
        return prefix + code;
    }

    String codeOf(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Укажите короткую ссылку или код.");
        }
        if (validCode(value)) return value;

        URI base = URI.create(prefix);
        String url = value;
        if (value.startsWith("//")) {
            url = base.getScheme() + ":" + value;
        } else if (!value.contains("://")) {
            url = base.getScheme() + "://" + value;
        }

        URI address;
        try {
            // Ограничение для исходного URL не должно мешать открыть выданную ссылку.
            address = WebUrl.parse(url, Integer.MAX_VALUE);
        } catch (IllegalArgumentException invalid) {
            throw invalidReference();
        }

        // Регистр схемы и хоста не важен. Путь и код сверяем буквально, без декодирования.
        String path = address.getRawPath();
        String root = base.getRawPath();
        if (!WebUrl.sameOrigin(address, base)
                || address.getRawQuery() != null
                || address.getRawFragment() != null
                || !path.startsWith(root)) {
            throw invalidReference();
        }
        String code = path.substring(root.length());
        if (!validCode(code)) throw invalidReference();
        return code;
    }

    private IllegalArgumentException invalidReference() {
        return new IllegalArgumentException(
                "Ожидается короткая ссылка вида "
                        + prefix
                        + "КОД или сам код. Проверьте адрес и регистр кода.");
    }
}
