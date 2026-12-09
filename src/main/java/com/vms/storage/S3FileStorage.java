package com.vms.storage;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@Component
@Profile("prod")
public class S3FileStorage implements FileStorage {
    private final S3Client client;
    private final S3Presigner presigner;
    private final String bucket;
    private final String legacyBucket;
    private final String legacySourceBucket;
    private final String prefix;
    private final String legacyPrefix;

    public S3FileStorage(S3Client client, S3Presigner presigner,
                         @Value("${vms.storage.bucket}") String bucket,
                         @Value("${VMS_S3_LEGACY_BUCKET:}") String legacyBucket,
                         @Value("${VMS_S3_LEGACY_SOURCE_BUCKET:}") String legacySourceBucket,
                         @Value("${vms.storage.prefix:}") String prefix,
                         @Value("${vms.storage.legacy-prefix:}") String legacyPrefix) {
        this.client = client;
        this.presigner = presigner;
        this.bucket = bucket;
        this.legacyBucket = legacyBucket.isBlank() ? bucket : legacyBucket;
        this.legacySourceBucket = legacySourceBucket.isBlank() ? this.legacyBucket : legacySourceBucket;
        this.prefix = prefix(prefix);
        this.legacyPrefix = prefix(legacyPrefix);
    }

    private String prefix(String value) {
        if (value.isBlank()) return "";
        if (!value.matches("[a-zA-Z0-9_-]+(/[a-zA-Z0-9_-]+)*/?")) {
            throw new IllegalStateException("Invalid S3 storage prefix");
        }
        return value.endsWith("/") ? value : value + "/";
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) throws IOException {
        String object = prefix + FileStorage.checkedKey(key);
        try {
            client.putObject(request -> request.bucket(bucket).key(object).contentType(contentType)
                    .ifNoneMatch("*"), RequestBody.fromBytes(bytes));
        } catch (SdkException ex) {
            throw new IOException("Photo storage upload failed", ex);
        }
    }

    @Override
    public Optional<byte[]> get(String key) throws IOException {
        return read(bucket, prefix + FileStorage.checkedKey(key));
    }

    @Override
    public Optional<byte[]> legacy(String reference) throws IOException {
        if (reference == null || reference.isBlank()) return Optional.empty();
        String key = reference;
        if (reference.startsWith("s3://") || reference.startsWith("https://")) {
            try {
                URI uri = URI.create(reference);
                String host = uri.getHost();
                if (host == null || uri.getUserInfo() != null) return Optional.empty();
                boolean configuredBucket = matchesBucket(uri, host, legacyBucket) || matchesBucket(uri, host, legacySourceBucket);
                if (!configuredBucket) return Optional.empty();
                key = uri.getPath().replaceFirst("^/", "");
            } catch (IllegalArgumentException ex) {
                return Optional.empty();
            }
        } else {
            key = legacyPrefix + key.replaceFirst("^/?visitor-data/", "");
        }
        if (!key.matches("[a-zA-Z0-9_ ./()-]+") || key.startsWith("/") || key.contains("..")
                || !key.startsWith(legacyPrefix)) return Optional.empty();
        return read(legacyBucket, key);
    }

    private boolean matchesBucket(URI uri, String host, String bucketName) {
        return "s3".equals(uri.getScheme()) ? host.equals(bucketName)
                : host.matches(java.util.regex.Pattern.quote(bucketName) + "[.]s3([.-][a-z0-9-]+)?[.]amazonaws[.]com");
    }

    private Optional<byte[]> read(String target, String object) throws IOException {
        try {
            return Optional.of(client.getObjectAsBytes(request -> request.bucket(target).key(object)).asByteArray());
        } catch (S3Exception ex) {
            if (ex.statusCode() == 404) return Optional.empty();
            throw new IOException("Photo storage retrieval failed", ex);
        } catch (SdkException ex) {
            throw new IOException("Photo storage retrieval failed", ex);
        }
    }

    @Override
    public void delete(String key) throws IOException {
        String object = prefix + FileStorage.checkedKey(key);
        try {
            client.deleteObject(request -> request.bucket(bucket).key(object));
        } catch (SdkException ex) {
            throw new IOException("Photo storage cleanup failed", ex);
        }
    }

    @Override
    public Optional<URI> sharePhoto(String key) {
        if (key == null) return Optional.empty();
        String object = prefix + FileStorage.checkedKey(key);
        return Optional.of(URI.create(presigner.presignGetObject(request -> request
                .signatureDuration(Duration.ofMinutes(15))
                .getObjectRequest(get -> get.bucket(bucket).key(object))).url().toExternalForm()));
    }
}
