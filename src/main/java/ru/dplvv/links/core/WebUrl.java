package ru.dplvv.links.core;

import java.net.IDN;
import java.net.URI;
import java.net.URISyntaxException;
import java.text.Normalizer;
import java.util.Locale;

/** Валидация адреса без DNS-запросов и изменения пути или параметров. */
final class WebUrl {
    private WebUrl() {}

    static URI parse(String value, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Укажите URL.");
        }
        if (value.length() > maxLength) {
            throw new IllegalArgumentException("URL длиннее " + maxLength + " символов.");
        }
        try {
            URI url = new URI(value);
            String scheme = url.getScheme();
            String authority = url.getRawAuthority();
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || authority == null
                    || authority.contains("@")
                    || authority.endsWith(":")) {
                throw new URISyntaxException(value, "scheme or authority");
            }

            // URI распознаёт только ASCII-имена хостов. IPv6 уже представлен в скобках.
            if (url.getHost() == null && !authority.startsWith("[")) {
                int colon = authority.lastIndexOf(':');
                String host = colon < 0 ? authority : authority.substring(0, colon);
                String ascii = asciiHost(host);
                String suffix = value.substring(scheme.length() + 3 + host.length());
                url = new URI(scheme + "://" + ascii + suffix);
            }
            url = url.parseServerAuthority();
            if (url.getHost() == null || url.getPort() == 0 || url.getPort() > 65535) {
                throw new URISyntaxException(value, "host or port");
            }
            String host = hostName(url);
            if (!host.startsWith("[")) {
                if (host.length() > 253) {
                    throw new URISyntaxException(value, "host too long");
                }
                for (String label : host.split("\\.")) {
                    if (label.length() > 63) {
                        throw new URISyntaxException(value, "DNS label too long");
                    }
                }
            }
            return url;
        } catch (URISyntaxException | IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Нужен корректный HTTP(S) URL длиной до "
                            + maxLength
                            + " символов с именем хоста, без логина и пароля.",
                    e);
        }
    }

    // IDN в JDK 17 может необратимо заменить символы, например ß на ss.
    // Проверяем только Unicode-метки, сохраняя уже заданные метки Punycode.
    private static String asciiHost(String host) {
        String[] labels = host.split("[.\u3002\uff0e\uff61]", -1);
        for (int i = 0; i < labels.length; i++) {
            String label = labels[i];
            if (label.isEmpty() && i == labels.length - 1) break;
            if (label.isEmpty()) throw new IllegalArgumentException("Пустая метка домена.");
            String ascii = IDN.toASCII(label, IDN.USE_STD3_ASCII_RULES);
            if (label.chars().anyMatch(c -> c > 127)
                    && !canonicalLabel(label).equals(canonicalLabel(IDN.toUnicode(ascii)))) {
                throw new IllegalArgumentException("Неоднозначное преобразование доменного имени.");
            }
            labels[i] = ascii;
        }
        return String.join(".", labels);
    }

    private static String canonicalLabel(String label) {
        return Normalizer.normalize(label.toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
    }

    static boolean sameOrigin(URI first, URI second) {
        return first.getScheme().equalsIgnoreCase(second.getScheme())
                && hostName(first).equalsIgnoreCase(hostName(second))
                && effectivePort(first) == effectivePort(second);
    }

    private static int effectivePort(URI url) {
        if (url.getPort() != -1) return url.getPort();
        return "https".equalsIgnoreCase(url.getScheme()) ? 443 : 80;
    }

    private static String hostName(URI url) {
        String host = url.getHost();
        return host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
    }
}
