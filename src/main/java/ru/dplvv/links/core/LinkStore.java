package ru.dplvv.links.core;

import java.io.IOException;

/** Хранилище атомарно заменяет снимок целиком либо оставляет предыдущий. */
public interface LinkStore {
    Snapshot load() throws IOException;

    void save(Snapshot snapshot) throws IOException;
}
