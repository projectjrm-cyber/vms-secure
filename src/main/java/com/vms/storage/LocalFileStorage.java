package com.vms.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("local")
public class LocalFileStorage implements FileStorage {
    private final Path root;

    public LocalFileStorage(@Value("${vms.storage.directory}") String root) throws IOException {
        this.root = Files.createDirectories(Path.of(root)).toRealPath();
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) throws IOException {
        Files.write(root.resolve(FileStorage.checkedKey(key)), bytes, StandardOpenOption.CREATE_NEW);
    }

    @Override
    public Optional<byte[]> get(String key) throws IOException {
        return read(root.resolve(FileStorage.checkedKey(key)));
    }

    @Override
    public Optional<byte[]> legacy(String reference) throws IOException {
        if (reference == null || reference.isBlank()) return Optional.empty();
        String relative = reference.replaceFirst("^/?visitor-data/", "");
        if (!relative.matches("[a-zA-Z0-9_ ./()-]+") || relative.startsWith("/")
                || relative.contains("..")) return Optional.empty();
        return read(root.resolve(relative));
    }

    private Optional<byte[]> read(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        Path real = path.toRealPath();
        if (!real.startsWith(root)) return Optional.empty();
        return Optional.of(Files.readAllBytes(real));
    }

    @Override
    public void delete(String key) throws IOException {
        Files.deleteIfExists(root.resolve(FileStorage.checkedKey(key)));
    }
}
