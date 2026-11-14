package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.scorm.ScormTestZips;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** En la cuota de archivos de la institución cuentan el {@code .zip} (asset {@code SCORM_PACKAGE}) y lo descomprimido. */
class ScormQuotaTest extends ScormTestSupport {

    @Autowired Materials materials;

    private long used() {
        return asTenant(() -> materials.quota().fileBytesUsed());
    }

    @Test
    void zipAndUnzippedBytesBothCount() throws Exception {
        long before = used();
        Path zip = ScormTestZips.zip("una-12");
        long zipBytes = Files.size(zip);
        UUID pkg = newPackage(scormItem(), zip, true);
        assertThat(used()).isEqualTo(before + zipBytes);   // en proceso, antes de descomprimir: solo el .zip

        asTenant(() -> jobs.processPending(Instant.now()));

        long unzipped = row(pkg).unzippedBytes();
        assertThat(unzipped).isPositive();
        assertThat(used()).isEqualTo(before + zipBytes + unzipped);

        // un paquete que falla no deja nada descomprimido en la cuota (su .zip sí cuenta hasta el barrido)
        Path bad = ScormTestZips.notAZip();
        newPackage(scormItem(), bad, true);
        asTenant(() -> jobs.processPending(Instant.now()));
        assertThat(used()).isEqualTo(before + zipBytes + unzipped + Files.size(bad));
    }
}
