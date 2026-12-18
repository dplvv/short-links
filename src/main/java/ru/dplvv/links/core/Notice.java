package ru.dplvv.links.core;

import java.util.Objects;
import java.util.UUID;

/** Адресат важен, когда последний переход совершил другой пользователь. */
public record Notice(UUID owner, String code, Kind kind, long atMillis) {
    public enum Kind {
        EXPIRED,
        LIMIT_REACHED
    }

    public Notice {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(kind, "kind");
        if (!LinkPolicy.validCode(code)) {
            throw new IllegalArgumentException("Некорректный код в уведомлении.");
        }
    }
}
