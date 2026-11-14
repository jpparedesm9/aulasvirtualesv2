package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.material.ExtraFileUsage;
import org.springframework.stereotype.Component;

/** Lo descomprimido de los paquetes SCORM ({@code READY} y en proceso) cuenta en la cuota de archivos; el {@code .zip} cuenta como asset. */
@Component
class ScormFileUsage implements ExtraFileUsage {
    private final PackageStore store;

    ScormFileUsage(PackageStore store) {
        this.store = store;
    }

    @Override
    public long bytesInUse() {
        return store.unzippedBytesInUse();
    }
}
