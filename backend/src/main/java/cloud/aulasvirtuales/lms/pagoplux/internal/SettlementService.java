package cloud.aulasvirtuales.lms.pagoplux.internal;

import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Casa los avisos con los pedidos y los liquida (spec §4.5). Por ahora solo el punto de entrada que llama el webhook: la correlación y
 * la liquidación llegan con la Task 7, que reemplaza este cuerpo.
 */
@Service
public class SettlementService {

    /** Un aviso nuevo acaba de guardarse ({@code pagoplux_event.id}). Aún no hace nada. */
    public void onEvent(UUID eventId) { }
}
