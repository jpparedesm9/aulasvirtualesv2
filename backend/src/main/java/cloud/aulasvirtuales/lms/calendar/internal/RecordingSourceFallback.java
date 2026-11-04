package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.ImportRequest;
import java.net.URI;
import org.springframework.stereotype.Component;

/**
 * Último recurso para traer una grabación que no está en la bandeja: bajarla de la URL firmada que da la API autenticada de RealtimeKit.
 * Existe como costura para las pruebas, que no pueden servir https; en producción delega en {@link Assets#importFromUrl}.
 */
interface RecordingSourceFallback {

    AssetView fetch(URI url, ImportRequest request);

    @Component
    class FromAssets implements RecordingSourceFallback {
        private final Assets assets;

        FromAssets(Assets assets) { this.assets = assets; }

        @Override
        public AssetView fetch(URI url, ImportRequest request) { return assets.importFromUrl(url, request); }
    }
}
