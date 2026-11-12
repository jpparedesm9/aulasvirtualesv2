package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.ImportRequest;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.internal.repo.AssetRepository;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Year;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

/** Bytes que genera el servidor (el PDF de un certificado): {@code store} los guarda como asset READY y {@code open} los devuelve. */
@Import(ServerStoredAssetTest.MemoryStorage.class)
class ServerStoredAssetTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    static final byte[] PDF = "%PDF-1.7\n%âãÏÓ\n1 0 obj\n<<>>\nendobj\ntrailer\n<<>>\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1);

    @Autowired Assets assets;
    @Autowired AssetRepository repo;
    @Autowired InMemoryObjectStorage storage;
    @Autowired TestFixtures fixtures;
    @Autowired Materials materials;

    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void seed() { t = fixtures.provision("sstore"); }

    <T> T as(Supplier<T> action) { return TenantContext.runAs(t.tenantId(), action); }

    ImportRequest certificate(String contentType, UploadRequest.Visibility visibility) {
        return new ImportRequest("Certificado de Ana Pérez.pdf", contentType, AssetPurpose.CERTIFICATE, visibility, null);
    }

    ImportRequest certificate() { return certificate("application/pdf", UploadRequest.Visibility.PRIVATE); }

    static ErrorCode code(Throwable e) { return ((DomainException) e).code(); }

    static byte[] read(InputStream in) {
        try (in) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void storeCreatesReadyPrivateCertificateAndOpenReturnsTheSameBytes() {
        AssetView v = as(() -> assets.store(PDF, certificate()));

        assertThat(v.status()).isEqualTo("READY");
        assertThat(v.visibility()).isEqualTo("PRIVATE");
        assertThat(v.purpose()).isEqualTo("CERTIFICATE");
        assertThat(v.contentType()).isEqualTo("application/pdf");
        assertThat(v.sizeBytes()).isEqualTo(PDF.length);
        assertThat(v.url()).isNull();
        assertThat(v.originalFilename()).isEqualTo("Certificado_de_Ana_P_rez.pdf");
        String key = as(() -> repo.findById(v.id()).orElseThrow().getStorageKey());
        assertThat(key).matches("^t/" + t.tenantId() + "/prv/" + Year.now() + "/" + v.id() + "$");
        assertThat(storage.bytes(key)).isEqualTo(PDF);
        assertThat(storage.contentType(key)).isEqualTo("application/pdf");

        assertThat(as(() -> read(assets.open(v.id())))).isEqualTo(PDF);
    }

    @Test
    void nonPdfContentIs422AndStoresNothing() {
        int objects = storage.count();
        long rows = as(() -> repo.count());

        assertThatThrownBy(() -> as(() -> assets.store(PDF, certificate("image/png", UploadRequest.Visibility.PRIVATE))))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
        assertThatThrownBy(() -> as(() -> assets.store(png, certificate())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        assertThatThrownBy(() -> as(() -> assets.store(PDF, certificate("application/pdf", UploadRequest.Visibility.PUBLIC))))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        assertThatThrownBy(() -> as(() -> assets.store(new byte[0], certificate())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));

        assertThat(storage.count()).isEqualTo(objects);
        assertThat(as(() -> repo.count())).isEqualTo(rows);
    }

    @Test
    void certificatesCannotBeUploadedOnlyStoredByTheServer() {
        assertThatThrownBy(() -> as(() -> assets.requestUpload(new UploadRequest("c.pdf", "application/pdf", PDF.length,
                UploadRequest.Visibility.PRIVATE, AssetPurpose.CERTIFICATE), t.adminUserId())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
    }

    @Test
    void certificateIsCappedAtFiveMegabytes() {
        assertThat(assets.maxUploadBytes(AssetPurpose.CERTIFICATE)).isEqualTo(5L * 1024 * 1024);
        byte[] big = Arrays.copyOf(PDF, 5 * 1024 * 1024 + 1);
        int objects = storage.count();

        assertThatThrownBy(() -> as(() -> assets.store(big, certificate())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        assertThat(storage.count()).isEqualTo(objects);
    }

    @Test
    void certificatesDoNotCountInTheFileQuota() {
        long before = as(() -> materials.quota().fileBytesUsed());

        as(() -> assets.store(PDF, certificate()));

        assertThat(as(() -> materials.quota().fileBytesUsed())).isEqualTo(before);
        assertThat(as(() -> assets.readyBytes(AssetPurpose.CERTIFICATE))).isEqualTo(PDF.length);
    }

    @Test
    void openIs404ForMissingPendingOrForeignAssets() {
        assertThatThrownBy(() -> as(() -> assets.open(UUID.randomUUID())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.NOT_FOUND));

        UUID pending = as(() -> assets.requestUpload(new UploadRequest("guia.pdf", "application/pdf", 3, UploadRequest.Visibility.PRIVATE,
                AssetPurpose.COURSE_MATERIAL), t.adminUserId()).assetId());
        assertThatThrownBy(() -> as(() -> assets.open(pending)))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.NOT_FOUND));

        AssetView mine = as(() -> assets.store(PDF, certificate()));
        TestFixtures.ProvisionedTenant other = fixtures.provision("sstore2");
        assertThatThrownBy(() -> TenantContext.runAs(other.tenantId(), () -> assets.open(mine.id())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.NOT_FOUND));
    }

    /** La fila está pero el objeto no (un respaldo restaurado sin archivos): el mismo 404, no un error del almacén. */
    @Test
    void openIs404WhenTheObjectIsGone() {
        AssetView v = as(() -> assets.store(PDF, certificate()));
        storage.delete(as(() -> repo.findById(v.id()).orElseThrow().getStorageKey()));
        assertThatThrownBy(() -> as(() -> assets.open(v.id())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.NOT_FOUND));
    }
}
