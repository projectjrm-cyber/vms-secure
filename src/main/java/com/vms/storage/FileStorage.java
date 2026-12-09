package com.vms.storage;

import java.io.IOException;
import java.net.URI;
import java.util.Optional;

public interface FileStorage {
    void put(String key, byte[] bytes, String contentType) throws IOException;
    Optional<byte[]> get(String key) throws IOException;
    Optional<byte[]> legacy(String reference) throws IOException;
    void delete(String key) throws IOException;

    default Optional<URI> sharePhoto(String key) {
        return Optional.empty();
    }

    static String checkedKey(String key) {
        if (key == null || !key.matches("[a-f0-9-]{36}[.](jpg|pdf)")) {
            throw new IllegalArgumentException("Invalid attachment key");
        }
        return key;
    }
}
