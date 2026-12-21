package rupp.co.weather.features.ai.service;

import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import rupp.co.weather.features.ai.config.MinioProperties;

import java.io.ByteArrayInputStream;
import java.util.UUID;

/**
 * S3-compatible MinIO object storage for uploaded enterprise PDF knowledge documents.
 * Gracefully no-ops when app.storage.minio.enabled=false.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MinioStorageService {

    private final MinioProperties properties;
    private volatile MinioClient cachedClient;

    public boolean isEnabled() {
        return properties.isEnabled();
    }

    public String getBucket() {
        return properties.getBucket();
    }

    public String uploadPdf(String originalFilename, byte[] pdfBytes) {
        if (!properties.isEnabled()) {
            return null;
        }
        String safeName = originalFilename == null ? "document.pdf"
                : originalFilename.replaceAll("[^a-zA-Z0-9._-]", "_");
        String objectKey = "knowledge/" + UUID.randomUUID() + "-" + safeName;
        try {
            MinioClient client = getOrCreateClient();
            ensureBucket(client);
            try (ByteArrayInputStream stream = new ByteArrayInputStream(pdfBytes)) {
                client.putObject(PutObjectArgs.builder()
                        .bucket(properties.getBucket())
                        .object(objectKey)
                        .stream(stream, pdfBytes.length, -1)
                        .contentType("application/pdf")
                        .build());
            }
            log.info("Stored PDF in MinIO bucket={} key={} ({} bytes)",
                    properties.getBucket(), objectKey, pdfBytes.length);
            return objectKey;
        } catch (Exception ex) {
            log.warn("MinIO upload failed for {} ({}) — continuing with pgvector indexing",
                    originalFilename, ex.getMessage());
            return null;
        }
    }

    public void deleteObject(String bucket, String objectKey) {
        if (!properties.isEnabled() || bucket == null || objectKey == null || objectKey.isBlank()) {
            return;
        }
        try {
            MinioClient client = getOrCreateClient();
            client.removeObject(RemoveObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .build());
            log.info("Deleted MinIO object bucket={} key={}", bucket, objectKey);
        } catch (Exception ex) {
            log.warn("Failed to delete MinIO object {}: {}", objectKey, ex.getMessage());
        }
    }

    private MinioClient getOrCreateClient() {
        if (cachedClient == null) {
            synchronized (this) {
                if (cachedClient == null) {
                    cachedClient = MinioClient.builder()
                            .endpoint(properties.getEndpoint())
                            .credentials(properties.getAccessKey(), properties.getSecretKey())
                            .build();
                }
            }
        }
        return cachedClient;
    }

    private void ensureBucket(MinioClient client) throws Exception {
        boolean exists = client.bucketExists(BucketExistsArgs.builder()
                .bucket(properties.getBucket())
                .build());
        if (!exists) {
            client.makeBucket(MakeBucketArgs.builder()
                    .bucket(properties.getBucket())
                    .build());
        }
    }
}
