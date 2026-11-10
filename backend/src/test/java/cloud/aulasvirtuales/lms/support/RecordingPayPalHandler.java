package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * Manejador de suscripciones ajenas para las pruebas de billing: solo reclama los ids de PayPal «armados» (el resto, NOT_MINE, así
 * no interfiere con el manejador real de membresías) y registra eventos, reversiones, barridos y reintentos de bajas. Llamar a {@link #reset()} en cada prueba.
 */
@Component
public class RecordingPayPalHandler implements PayPalSubscriptionHandler {
    private final Set<String> armed = ConcurrentHashMap.newKeySet();
    private final List<Event> events = new CopyOnWriteArrayList<>();
    private final List<Reversal> reversals = new CopyOnWriteArrayList<>();
    private final AtomicInteger sweeps = new AtomicInteger();
    private final AtomicInteger cancelRetries = new AtomicInteger();

    public void reset() { armed.clear(); events.clear(); reversals.clear(); sweeps.set(0); cancelRetries.set(0); }
    public void arm(String paypalSubscriptionId) { armed.add(paypalSubscriptionId); }
    public List<Event> events() { return List.copyOf(events); }
    public List<Reversal> reversals() { return List.copyOf(reversals); }
    public int sweeps() { return sweeps.get(); }
    public int cancelRetries() { return cancelRetries.get(); }

    @Override
    public Result onEvent(Event event) {
        if (event.subscriptionId() == null || !armed.contains(event.subscriptionId())) return Result.NOT_MINE;
        events.add(event);
        return Result.handled("recorded");
    }

    @Override
    public String onPaymentReversed(Reversal reversal) {
        reversals.add(reversal);
        return null;
    }

    @Override
    public void sweep() { sweeps.incrementAndGet(); }

    @Override
    public void retryPendingCancels() { cancelRetries.incrementAndGet(); }
}
