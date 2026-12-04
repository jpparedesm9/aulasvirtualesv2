package cloud.aulasvirtuales.lms.media.internal.web;

import cloud.aulasvirtuales.lms.media.DocumentConversionRequest;
import cloud.aulasvirtuales.lms.media.DocumentConversionView;
import cloud.aulasvirtuales.lms.media.DocumentConversions;
import cloud.aulasvirtuales.lms.media.internal.documents.DocumentsConfig;
import cloud.aulasvirtuales.lms.media.internal.documents.DocumentsConfigProvider;
import cloud.aulasvirtuales.lms.media.internal.web.DocumentsDtos.DocumentTestDetail;
import cloud.aulasvirtuales.lms.media.internal.web.DocumentsDtos.DocumentTestList;
import cloud.aulasvirtuales.lms.media.internal.web.DocumentsDtos.DocumentTestSummary;
import cloud.aulasvirtuales.lms.media.internal.web.DocumentsDtos.ImageLink;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Class: PlatformDocumentTestsController
 *
 * "Test OCR" in the platform console: upload a file and see everything the conversion returned. A thin layer over
 * {@link DocumentConversions} with no institution; the tests are deleted after seven days.
 */
@RestController
@RequestMapping("/api/platform/documents/tests")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformDocumentTestsController {

    private static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    private static final int PREVIEW_BYTES = 200 * 1024;
    private static final int LIST_LIMIT = 50;
    private static final Duration LINK_TTL = Duration.ofMinutes(15);
    private static final String REFERENCE = "platform-test";

    private final DocumentConversions conversions;
    private final DocumentsConfigProvider config;
    private final ObjectStorage storage;

    public PlatformDocumentTestsController(DocumentConversions conversions, DocumentsConfigProvider config, ObjectStorage storage) {
        this.conversions = conversions;
        this.config = config;
        this.storage = storage;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public DocumentTestSummary create(@RequestParam("file") MultipartFile file, @RequestParam(value = "ocr", required = false) Boolean ocr) {
        if (file.getSize() > MAX_FILE_BYTES) throw new DomainException(ErrorCode.DOCUMENT_FILE_TOO_LARGE);
        return summary(conversions.request(new DocumentConversionRequest(file.getOriginalFilename(), file.getContentType(), file.getSize(),
                file, null, REFERENCE, ocr)));
    }

    @GetMapping
    public DocumentTestList list() {
        DocumentsConfig c = config.current();
        return new DocumentTestList(c.isConfigured(), c.ocrRequested(),
                conversions.list(null, LIST_LIMIT).stream().map(PlatformDocumentTestsController::summary).toList());
    }

    @GetMapping("/{id}")
    public DocumentTestDetail detail(@PathVariable UUID id) {
        DocumentConversionView v = require(id);
        if (!"READY".equals(v.status())) {
            return new DocumentTestDetail(summary(v), null, false, null, false, List.of(), v.warnings(), null, null);
        }
        String markdownKey = v.storagePrefix() + "document.md";
        String jsonKey = v.storagePrefix() + "document.json";
        Preview markdown = preview(markdownKey);
        Preview json = preview(jsonKey);
        String images = v.storagePrefix() + "images/";
        List<ImageLink> links = storage.listKeys(images).stream()
                .map(key -> new ImageLink(key.substring(images.length()), storage.presignGet(key, LINK_TTL))).toList();
        return new DocumentTestDetail(summary(v), markdown.text(), markdown.truncated(), json.text(), json.truncated(), links, v.warnings(),
                storage.presignGet(markdownKey, LINK_TTL, "attachment; filename=\"document.md\""),
                storage.presignGet(jsonKey, LINK_TTL, "attachment; filename=\"document.json\""));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        require(id);
        conversions.delete(id, null);
    }

    private DocumentConversionView require(UUID id) {
        return conversions.find(id, null).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    private record Preview(String text, boolean truncated) { }

    /** The first {@code PREVIEW_BYTES} of the object as UTF-8, without cutting a character in half. */
    private Preview preview(String key) {
        byte[] bytes;
        try (InputStream in = storage.read(key)) {
            bytes = in.readNBytes(PREVIEW_BYTES + 1);
        } catch (ObjectStorage.MissingObjectException e) {
            return new Preview(null, false);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        boolean truncated = bytes.length > PREVIEW_BYTES;
        int end = Math.min(bytes.length, PREVIEW_BYTES);
        while (truncated && end > 0 && (bytes[end] & 0xC0) == 0x80) end--;   // a continuation byte: its character starts earlier
        return new Preview(new String(bytes, 0, end, StandardCharsets.UTF_8), truncated);
    }

    private static DocumentTestSummary summary(DocumentConversionView v) {
        Long duration = v.finishedAt() == null ? null : Duration.between(v.createdAt(), v.finishedAt()).toMillis();
        return new DocumentTestSummary(v.id(), v.filename(), v.sizeBytes(), v.status(), v.ocr(), v.pages(), v.imageCount(), duration,
                v.errorCode(), v.errorMessage(), v.createdAt());
    }
}
