package ru.dplvv.links.core;

import java.net.URI;
import java.util.Objects;
import java.util.UUID;

/** Меняются только адрес, лимит и счётчик. Срок всегда отсчитывается от создания. */
public record ShortLink(
        String code,
        UUID owner,
        URI target,
        int limit,
        int visits,
        long createdAtMillis,
        long expiresAtMillis) {
    public ShortLink {
        Objects.requireNonNull(owner, "owner");
        WebUrl.parse(target.toString(), Integer.MAX_VALUE);
        if (!LinkPolicy.validCode(code)
                || limit < 1
                || visits < 0
                || visits > limit
                || expiresAtMillis <= createdAtMillis) {
            throw new IllegalArgumentException("Некорректные данные ссылки.");
        }
    }

    public int remaining() {
        return limit - visits;
    }

    public boolean blocked() {
        return remaining() == 0;
    }

    boolean expired(long now) {
        return now >= expiresAtMillis;
    }

    ShortLink visited() {
        return new ShortLink(
                code, owner, target, limit, visits + 1, createdAtMillis, expiresAtMillis);
    }

    ShortLink withTarget(URI address) {
        return new ShortLink(code, owner, address, limit, visits, createdAtMillis, expiresAtMillis);
    }

    ShortLink withLimit(int newLimit) {
        if (newLimit <= visits) {
            throw new IllegalArgumentException(
                    "Новый лимит должен быть больше числа уже совершённых переходов ("
                            + visits
                            + ").");
        }
        return new ShortLink(
                code, owner, target, newLimit, visits, createdAtMillis, expiresAtMillis);
    }
}
