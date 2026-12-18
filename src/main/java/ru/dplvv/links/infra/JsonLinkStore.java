package ru.dplvv.links.infra;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.SYNC;
import static java.nio.file.StandardOpenOption.WRITE;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import ru.dplvv.links.core.LinkStore;
import ru.dplvv.links.core.Snapshot;

/** Один локальный процесс владеет файлом, пока открыто хранилище. */
public final class JsonLinkStore implements LinkStore, AutoCloseable {
    private final JsonMapper mapper =
            JsonMapper.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                    .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                    .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                    .enable(SerializationFeature.INDENT_OUTPUT)
                    .build();

    private final Path file;
    private final FileChannel channel;
    private final FileLock lock;

    public JsonLinkStore(Path path) throws IOException {
        file = path.toAbsolutePath().normalize();
        if (file.getParent() == null || Files.isDirectory(file)) {
            throw new IOException("Параметр data.file должен указывать на файл.");
        }
        Files.createDirectories(file.getParent());
        // Блокируется соседний файл, поскольку сам JSON заменяется при каждой записи.
        Path lockFile = file.resolveSibling(file.getFileName() + ".lock");
        channel = FileChannel.open(lockFile, CREATE, WRITE);
        try {
            lock = channel.tryLock();
            if (lock == null) {
                throw new IOException("Это хранилище уже открыто в другом процессе.");
            }
        } catch (OverlappingFileLockException e) {
            channel.close();
            throw new IOException("Это хранилище уже открыто в приложении.", e);
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
    }

    @Override
    public Snapshot load() throws IOException {
        requireOpen();
        if (Files.notExists(file)) {
            return Snapshot.empty();
        }
        try {
            Snapshot snapshot = mapper.readValue(file.toFile(), Snapshot.class);
            if (snapshot == null) {
                throw new IOException("Вместо данных найдено null в файле " + file);
            }
            return snapshot;
        } catch (JsonProcessingException e) {
            throw new IOException(
                    "Некорректные данные в " + file + ". Файл оставлен без изменений.", e);
        }
    }

    @Override
    public void save(Snapshot snapshot) throws IOException {
        requireOpen();
        byte[] json = mapper.writeValueAsBytes(snapshot);
        Path temporary = Files.createTempFile(file.getParent(), ".short-links-", ".tmp");
        try {
            Files.write(temporary, json, WRITE, SYNC);
            Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private void requireOpen() throws IOException {
        if (!lock.isValid()) {
            throw new IOException("Хранилище закрыто.");
        }
    }

    @Override
    public void close() throws IOException {
        // Закрытие канала освобождает связанную с ним блокировку.
        channel.close();
    }
}
