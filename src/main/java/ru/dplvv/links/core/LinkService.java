package ru.dplvv.links.core;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Одна активная сессия на консоль. Общая блокировка не даёт фоновой очистке или другому переходу
 * вклиниться между проверкой лимита, вызовом браузера и возможным откатом.
 */
public final class LinkService {
    private final LinkPolicy policy;
    private final LinkStore store;
    private final Browser browser;
    private final Clock clock;
    private final Supplier<String> codes;
    private Snapshot state;

    public LinkService(
            LinkPolicy policy,
            LinkStore store,
            Browser browser,
            Clock clock,
            Supplier<String> codes)
            throws IOException {
        this.policy = Objects.requireNonNull(policy);
        this.store = Objects.requireNonNull(store);
        this.browser = Objects.requireNonNull(browser);
        this.clock = Objects.requireNonNull(clock);
        this.codes = Objects.requireNonNull(codes);
        this.state = store.load();
        expireDue();
    }

    public LinkPolicy policy() {
        return policy;
    }

    public synchronized Optional<UUID> currentUser() {
        return Optional.ofNullable(state.currentUser());
    }

    public synchronized void switchTo(UUID user) throws IOException {
        if (user == null || !state.users().contains(user)) {
            throw new IllegalArgumentException("Пользователь с таким UUID не найден.");
        }
        setUser(user);
    }

    public synchronized void startGuestSession() throws IOException {
        setUser(null);
    }

    private void setUser(UUID user) throws IOException {
        if (!Objects.equals(user, state.currentUser())) {
            Snapshot.Draft draft = new Snapshot.Draft(state);
            draft.currentUser = user;
            commit(draft.freeze());
        }
    }

    public synchronized ShortLink create(String url, int limit) throws IOException {
        URI target = policy.target(url);
        policy.validateLimit(limit);
        long now = clock.millis();
        removeExpired(now);
        String code = nextCode();
        Snapshot.Draft draft = new Snapshot.Draft(state);
        if (draft.currentUser == null) {
            do {
                draft.currentUser = UUID.randomUUID();
            } while (!draft.users.add(draft.currentUser));
        }

        ShortLink link =
                new ShortLink(
                        code,
                        draft.currentUser,
                        target,
                        limit,
                        0,
                        now,
                        Math.addExact(now, policy.ttl().toMillis()));
        draft.links.put(code, link);
        commit(draft.freeze());
        return link;
    }

    private String nextCode() {
        for (int attempt = 0; attempt < policy.generationAttempts(); attempt++) {
            String code = codes.get();
            if (!LinkPolicy.validCode(code) || code.length() != policy.codeLength()) {
                throw new IllegalStateException("Генератор вернул некорректный код.");
            }
            if (!state.links().containsKey(code) && !state.retiredCodes().contains(code)) {
                return code;
            }
        }
        throw new IllegalStateException("Не удалось выбрать свободный код. Увеличьте длину кода.");
    }

    public synchronized List<ShortLink> list() throws IOException {
        expireDue();
        UUID owner = requireUser();
        return state.links().values().stream()
                .filter(link -> link.owner().equals(owner))
                .sorted(
                        Comparator.comparingLong(ShortLink::createdAtMillis)
                                .thenComparing(ShortLink::code))
                .toList();
    }

    public synchronized ShortLink changeTarget(String reference, String url) throws IOException {
        ShortLink changed = owned(reference).withTarget(policy.target(url));
        return replace(changed);
    }

    public synchronized ShortLink changeLimit(String reference, int limit) throws IOException {
        ShortLink link = owned(reference);
        policy.validateLimit(limit);
        return replace(link.withLimit(limit));
    }

    private ShortLink replace(ShortLink changed) throws IOException {
        Snapshot.Draft draft = new Snapshot.Draft(state);
        draft.links.put(changed.code(), changed);
        commit(draft.freeze());
        return changed;
    }

    public synchronized void delete(String reference) throws IOException {
        ShortLink link = owned(reference);
        Snapshot.Draft draft = new Snapshot.Draft(state);
        draft.retire(link);
        commit(draft.freeze());
    }

    private UUID requireUser() {
        return currentUser()
                .orElseThrow(
                        () ->
                                new IllegalStateException(
                                        "Сначала создайте ссылку командой create или укажите свой UUID командой use."));
    }

    private ShortLink owned(String reference) throws IOException {
        UUID owner = requireUser();
        ShortLink link = find(reference);
        if (!link.owner().equals(owner)) {
            throw new IllegalStateException("Изменять ссылку может только её владелец.");
        }
        return link;
    }

    private ShortLink find(String reference) throws IOException {
        expireDue();
        String code = policy.codeOf(reference);
        ShortLink link = state.links().get(code);
        if (link == null) {
            String reason =
                    state.retiredCodes().contains(code)
                            ? "Ссылка удалена или срок её действия истёк."
                            : "Ссылка не найдена. Проверьте код и регистр букв.";
            throw new IllegalArgumentException(
                    reason + " Создайте новую ссылку командой create <URL> <лимит>.");
        }
        return link;
    }

    /** У отложенного уведомления ссылка уже может быть удалена или просрочена. */
    public synchronized OptionalInt nextLimitForOwner(String code) {
        ShortLink link = state.links().get(code);
        if (link == null
                || !link.owner().equals(state.currentUser())
                || !link.blocked()
                || link.expired(clock.millis())
                || link.visits() >= policy.maxVisits()) {
            return OptionalInt.empty();
        }
        return OptionalInt.of(link.visits() + 1);
    }

    public record OpenResult(boolean lastVisit, boolean ownLink) {}

    /** Перейти может и гость. Данные владельца посетителю не возвращаются. */
    public synchronized OpenResult open(String reference) throws IOException {
        ShortLink link = find(reference);
        if (link.blocked()) {
            String message = "Лимит исчерпан. Создайте новую ссылку командой create <URL> <лимит>.";
            OptionalInt nextLimit = nextLimitForOwner(link.code());
            if (nextLimit.isPresent()) {
                message +=
                        " Чтобы сохранить прежнюю ссылку, увеличьте лимит командой limit "
                                + link.code()
                                + " "
                                + nextLimit.getAsInt()
                                + ".";
            }
            throw new IllegalStateException(message);
        }

        // Резервируем переход на диске до внешнего эффекта. Если запись не удалась,
        // браузер не запустится. В случае ошибки браузера откатываем и уведомление.
        Snapshot before = state;
        ShortLink visited = link.visited();
        Snapshot.Draft draft = new Snapshot.Draft(before);
        draft.links.put(visited.code(), visited);
        if (visited.blocked()) {
            draft.notices.add(
                    new Notice(
                            visited.owner(),
                            visited.code(),
                            Notice.Kind.LIMIT_REACHED,
                            clock.millis()));
        }
        commit(draft.freeze());
        try {
            browser.open(link.target());
        } catch (IOException | RuntimeException error) {
            try {
                commit(before);
            } catch (IOException rollback) {
                rollback.addSuppressed(error);
                throw new IOException(
                        "Браузер не открылся, восстановить счётчик на диске не удалось.", rollback);
            }
            throw new IllegalStateException(
                    "Не удалось открыть браузер. Переход не засчитан. " + error.getMessage(),
                    error);
        }
        return new OpenResult(visited.blocked(), visited.owner().equals(state.currentUser()));
    }

    /** Вызывается также перед доступом к данным, независимо от интервала фоновой проверки. */
    public synchronized int expireDue() throws IOException {
        return removeExpired(clock.millis());
    }

    private int removeExpired(long now) throws IOException {
        List<ShortLink> expired =
                state.links().values().stream().filter(link -> link.expired(now)).toList();
        if (expired.isEmpty()) {
            return 0;
        }
        Snapshot.Draft draft = new Snapshot.Draft(state);
        for (ShortLink link : expired) {
            draft.retire(link);
            draft.notices.add(new Notice(link.owner(), link.code(), Notice.Kind.EXPIRED, now));
        }
        commit(draft.freeze());
        return expired.size();
    }

    /** Снимает из очереди уведомления только текущего владельца. */
    public synchronized List<Notice> takeNotices() throws IOException {
        expireDue();
        UUID owner = state.currentUser();
        List<Notice> mine =
                state.notices().stream().filter(notice -> notice.owner().equals(owner)).toList();
        if (!mine.isEmpty()) {
            Snapshot.Draft draft = new Snapshot.Draft(state);
            draft.notices.removeIf(notice -> notice.owner().equals(owner));
            commit(draft.freeze());
        }
        return mine;
    }

    private void commit(Snapshot next) throws IOException {
        store.save(next);
        state = next;
    }
}
