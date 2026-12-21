package rupp.co.weather.features.ai.service;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.ListObjectsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.ObjectWriteResponse;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.Result;
import io.minio.messages.Item;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import rupp.co.weather.features.ai.config.MinioProperties;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * S3-compatible MinIO object storage for uploaded & scraped enterprise PDF knowledge documents.
 * Gracefully no-ops when app.storage.minio.enabled=false.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MinioStorageService {

    public record UploadResult(String objectKey, String etag) {}
    public record MinioPdfObject(String objectKey, String etag, long sizeBytes) {}

    private final MinioProperties properties;
    private volatile MinioClient cachedClient;

    public boolean isEnabled() {
        return properties.isEnabled();
    }

    public String getBucket() {
        return properties.getBucket();
    }

    public UploadResult uploadPdf(String originalFilename, byte[] pdfBytes) {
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
                ObjectWriteResponse resp = client.putObject(PutObjectArgs.builder()
                        .bucket(properties.getBucket())
                        .object(objectKey)
                        .stream(stream, pdfBytes.length, -1)
                        .contentType("application/pdf")
                        .build());
                String etag = normalizeEtag(resp.etag());
                log.info("Stored PDF in MinIO bucket={} key={} etag={} ({} bytes)",
                        properties.getBucket(), objectKey, etag, pdfBytes.length);
                return new UploadResult(objectKey, etag);
            }
        } catch (Exception ex) {
            log.warn("MinIO upload failed for {} ({}) — continuing with pgvector indexing",
                    originalFilename, ex.getMessage());
            return null;
        }
    }

    public List<MinioPdfObject> listPdfObjects() {
        if (!properties.isEnabled()) {
            return List.of();
        }
        List<MinioPdfObject> pdfs = new ArrayList<>();
        try {
            MinioClient client = getOrCreateClient();
            ensureBucket(client);
            Iterable<Result<Item>> results = client.listObjects(ListObjectsArgs.builder()
                    .bucket(properties.getBucket())
                    .recursive(true)
                    .build());
            for (Result<Item> result : results) {
                Item item = result.get();
                if (item.isDir()) {
                    continue;
                }
                String key = item.objectName();
                if (key != null && key.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                    pdfs.add(new MinioPdfObject(key, normalizeEtag(item.etag()), item.size()));
                }
            }
        } catch (Exception ex) {
            log.warn("Failed to list PDFs from MinIO bucket {}: {}", properties.getBucket(), ex.getMessage());
        }
        return pdfs;
    }

    public byte[] downloadObject(String bucket, String objectKey) {
        if (!properties.isEnabled() || bucket == null || objectKey == null) {
            return null;
        }
        try {
            MinioClient client = getOrCreateClient();
            try (InputStream is = client.getObject(GetObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .build())) {
                return is.readAllBytes();
            }
        } catch (Exception ex) {
            log.warn("Failed to download MinIO object {}/{}: {}", bucket, objectKey, ex.getMessage());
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

    private String normalizeEtag(String etag) {
        return etag == null ? null : etag.replace("\"", "").trim();
    }
}
