package com.vms.storage;

import com.vms.entity.Visitor;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
public class VisitorAttachments {
    private final FileStorage storage;

    public VisitorAttachments(FileStorage storage) {
        this.storage = storage;
    }

    public record Attachment(byte[] bytes, String contentType) {}
    public record Uploads(Attachment photo, Attachment proof) {}

    public Uploads prepare(MultipartFile photo, MultipartFile proof) throws IOException {
        if (photo == null || photo.isEmpty()) throw invalid("Visitor photo is required");
        Attachment document = null;
        if (proof != null && !proof.isEmpty()) {
            byte[] bytes = proof.getBytes();
            if ("application/pdf".equals(proof.getContentType())) {
                if (bytes.length < 5 || !new String(bytes, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
                    throw invalid("ID proof must be a valid PDF or image");
                }
                document = new Attachment(bytes, "application/pdf");
            } else {
                document = image(bytes);
            }
        }
        return new Uploads(image(photo.getBytes()), document);
    }

    private Attachment image(byte[] bytes) throws IOException {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalid("Provide a valid JPEG or PNG image");
            var reader = readers.next();
            try {
                String format = reader.getFormatName();
                if (!"JPEG".equalsIgnoreCase(format) && !"PNG".equalsIgnoreCase(format)) {
                    throw invalid("Only JPEG and PNG images are supported");
                }
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > 20_000_000) {
                    throw invalid("Image exceeds supported dimensions");
                }
                double scale = Math.min(1, 1600.0 / Math.max(width, height));
                var compressed = new BufferedImage(Math.max(1, (int) (width * scale)),
                        Math.max(1, (int) (height * scale)), BufferedImage.TYPE_INT_RGB);
                var graphics = compressed.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    var read = reader.getDefaultReadParam();
                    int subsample = Math.max(1, Math.max(width, height) / 1600);
                    read.setSourceSubsampling(subsample, subsample, 0, 0);
                    graphics.drawImage(reader.read(0, read), 0, 0, compressed.getWidth(), compressed.getHeight(), Color.WHITE, null);
                } finally {
                    graphics.dispose();
                }
                var output = new ByteArrayOutputStream();
                ImageIO.write(compressed, "JPEG", output);
                return new Attachment(output.toByteArray(), "image/jpeg");
            } catch (IOException ex) {
                throw invalid("Could not decode the visitor image");
            } finally {
                reader.dispose();
            }
        }
    }

    public void write(Visitor visit, Uploads uploads) {
        visit.setPhotoKey(upload(uploads.photo()));
        visit.setPhotoContentType(uploads.photo().contentType());
        if (uploads.proof() != null) {
            visit.setIdProofKey(upload(uploads.proof()));
            visit.setIdProofContentType(uploads.proof().contentType());
        }
    }

    private String upload(Attachment attachment) {
        String key = UUID.randomUUID() + ("application/pdf".equals(attachment.contentType()) ? ".pdf" : ".jpg");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    try {
                        storage.delete(key);
                    } catch (IOException ex) {
                        LoggerFactory.getLogger(VisitorAttachments.class).warn("Could not clean up rolled back attachment {}", key);
                    }
                }
            }
        });
        try {
            storage.put(key, attachment.bytes(), attachment.contentType());
            return key;
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Attachment storage is unavailable. Registration was not saved.");
        }
    }

    public Optional<Attachment> read(Visitor visit, boolean proof) {
        String key = proof ? visit.getIdProofKey() : visit.getPhotoKey();
        String type = proof ? visit.getIdProofContentType() : visit.getPhotoContentType();
        byte[] previous = proof ? visit.getIdProofData() : visit.getPhotoData();
        String legacy = proof ? visit.getIdProofPath() : visit.getPhotoPath();
        try {
            if (key != null) {
                return storage.get(key).map(bytes -> new Attachment(bytes, key.endsWith(".pdf") ? "application/pdf" : "image/jpeg"));
            }
            if (previous != null && previous.length > 0) return Optional.of(new Attachment(previous, legacyType(type, proof, legacy)));
            return storage.legacy(legacy).map(bytes -> new Attachment(bytes, legacyType(type, proof, legacy)));
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Attachment storage is unavailable");
        }
    }

    private String legacyType(String type, boolean proof, String path) {
        if ("image/png".equals(type) || "image/jpeg".equals(type) || "image/webp".equals(type)
                || "image/gif".equals(type) || "application/pdf".equals(type)) return type;
        if (path != null && path.toLowerCase(java.util.Locale.ROOT).endsWith(".png")) return "image/png";
        return proof ? "application/octet-stream" : "image/jpeg";
    }

    private ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
