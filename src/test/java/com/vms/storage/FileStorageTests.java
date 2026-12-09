package com.vms.storage;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class FileStorageTests {
    private final String key = UUID.randomUUID() + ".jpg";
    private final byte[] bytes = {1, 2, 3};

    @Test
    void localFilesSurviveNewStorageInstanceAndRejectTraversal(@TempDir Path folder) throws IOException {
        var writer = new LocalFileStorage(folder.toString());
        writer.put(key, bytes, "image/jpeg");
        var reader = new LocalFileStorage(folder.toString());
        assertThat(reader.get(key).orElseThrow()).isEqualTo(bytes);
        assertThat(reader.legacy("../outside.jpg")).isEmpty();
        assertThatThrownBy(() -> reader.get("../outside.jpg")).isInstanceOf(IllegalArgumentException.class);
        reader.delete(key);
        assertThat(reader.get(key)).isEmpty();
    }

    @Test
    void s3WritesPrivateLogicalKeyAndReadsNewAndLegacyObjects() throws IOException {
        var client = mock(S3Client.class);
        var storage = new S3FileStorage(client, mock(S3Presigner.class), "bucket", "legacy-bucket", "old-bucket", "vms", "legacy");
        when(client.putObject(org.mockito.ArgumentMatchers.<Consumer<PutObjectRequest.Builder>>any(), any(RequestBody.class)))
                .thenAnswer(call -> {
                    Consumer<PutObjectRequest.Builder> request = call.getArgument(0);
                    var builder = PutObjectRequest.builder();
                    request.accept(builder);
                    var put = builder.build();
                    assertThat(put.key()).isEqualTo("vms/" + key);
                    assertThat(put.bucket()).isEqualTo("bucket");
                    assertThat(put.acl()).isNull();
                    assertThat(put.ifNoneMatch()).isEqualTo("*");
                    return PutObjectResponse.builder().build();
                });
        when(client.getObjectAsBytes(org.mockito.ArgumentMatchers.<Consumer<GetObjectRequest.Builder>>any()))
                .thenAnswer(call -> {
                    Consumer<GetObjectRequest.Builder> request = call.getArgument(0);
                    var builder = GetObjectRequest.builder();
                    request.accept(builder);
                    var get = builder.build();
                    if ("bucket".equals(get.bucket())) assertThat(get.key()).isEqualTo("vms/" + key);
                    else {
                        assertThat(get.bucket()).isEqualTo("legacy-bucket");
                        assertThat(get.key()).isEqualTo("legacy/photo.jpg");
                    }
                    return ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), bytes);
                });
        storage.put(key, bytes, "image/jpeg");
        assertThat(storage.get(key).orElseThrow()).isEqualTo(bytes);
        assertThat(storage.legacy("https://legacy-bucket.s3.ap-south-1.amazonaws.com/legacy/photo.jpg").orElseThrow())
                .isEqualTo(bytes);
        assertThat(storage.legacy("s3://old-bucket/legacy/photo.jpg").orElseThrow()).isEqualTo(bytes);
        assertThat(storage.legacy("https://other-bucket.s3.amazonaws.com/legacy/photo.jpg")).isEmpty();
    }

    @Test
    void s3ErrorsAreDistinguishedFromMissingObjects() {
        var client = mock(S3Client.class);
        var storage = new S3FileStorage(client, mock(S3Presigner.class), "bucket", "", "", "", "");
        when(client.getObjectAsBytes(org.mockito.ArgumentMatchers.<Consumer<GetObjectRequest.Builder>>any()))
                .thenThrow(S3Exception.builder().statusCode(404).build())
                .thenThrow(S3Exception.builder().statusCode(503).build());
        when(client.putObject(org.mockito.ArgumentMatchers.<Consumer<PutObjectRequest.Builder>>any(), any(RequestBody.class)))
                .thenThrow(S3Exception.builder().statusCode(503).build());
        assertThatCode(() -> assertThat(storage.get(key)).isEmpty()).doesNotThrowAnyException();
        assertThatThrownBy(() -> storage.get(key)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> storage.put(key, bytes, "image/jpeg")).isInstanceOf(IOException.class);
    }
}
