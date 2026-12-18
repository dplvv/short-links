package ru.dplvv.links.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Снимок для диска. В retiredCodes остаются лишь коды, без исходных URL. */
public record Snapshot(
        UUID currentUser,
        Set<UUID> users,
        Map<String, ShortLink> links,
        Set<String> retiredCodes,
        List<Notice> notices) {
    public Snapshot {
        users = Set.copyOf(users);
        links = Map.copyOf(links);
        retiredCodes = Set.copyOf(retiredCodes);
        notices = List.copyOf(notices);
        if (currentUser != null && !users.contains(currentUser)) {
            throw new IllegalArgumentException("Неизвестный активный пользователь.");
        }
        for (var entry : links.entrySet()) {
            ShortLink link = entry.getValue();
            if (!entry.getKey().equals(link.code())
                    || !users.contains(link.owner())
                    || retiredCodes.contains(link.code())) {
                throw new IllegalArgumentException("Неверный код или владелец ссылки.");
            }
        }
        for (String code : retiredCodes) {
            if (!LinkPolicy.validCode(code)) {
                throw new IllegalArgumentException("Неверный архивный код.");
            }
        }
        for (Notice notice : notices) {
            if (!users.contains(notice.owner())) {
                throw new IllegalArgumentException("Неизвестный адресат уведомления.");
            }
        }
    }

    public static Snapshot empty() {
        return new Snapshot(null, Set.of(), Map.of(), Set.of(), List.of());
    }

    /** Изменения не попадают в рабочее состояние до успешной записи. */
    static final class Draft {
        UUID currentUser;
        final Set<UUID> users;
        final Map<String, ShortLink> links;
        final Set<String> retiredCodes;
        final List<Notice> notices;

        Draft(Snapshot original) {
            currentUser = original.currentUser();
            users = new HashSet<>(original.users());
            links = new HashMap<>(original.links());
            retiredCodes = new HashSet<>(original.retiredCodes());
            notices = new ArrayList<>(original.notices());
        }

        void retire(ShortLink link) {
            links.remove(link.code());
            retiredCodes.add(link.code());
        }

        Snapshot freeze() {
            return new Snapshot(currentUser, users, links, retiredCodes, notices);
        }
    }
}
