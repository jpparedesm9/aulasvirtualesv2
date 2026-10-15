package cloud.aulasvirtuales.lms.storage.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Una línea al arrancar para saber si los vídeos S3 salen por el Worker del borde o por GET prefirmado (nunca la clave). */
@Component
public class EdgeDeliveryStartupLogger {

    private static final Logger log = LoggerFactory.getLogger(EdgeDeliveryStartupLogger.class);

    private final EdgeDeliveryProperties edge;

    public EdgeDeliveryStartupLogger(EdgeDeliveryProperties edge) {
        this.edge = edge;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (edge.enabled()) log.info("Entrega de vídeo por el borde activa en {}", edge.baseUrl());
        else log.info("Entrega de vídeo por el borde inactiva (GET prefirmado de R2)");
    }
}
