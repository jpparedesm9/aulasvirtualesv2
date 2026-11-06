package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.ai.AiChatCompleted;
import cloud.aulasvirtuales.lms.billing.UsageMeter;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Cuenta como consulta de IA cada chat completado por el gateway (las búsquedas semánticas se cuentan en su módulo). */
@Component
class UsageEvents {
    private final UsageMeter meter;

    UsageEvents(UsageMeter meter) { this.meter = meter; }

    @EventListener
    void onChat(AiChatCompleted e) { meter.addAiCalls(e.tenantId(), 1); }
}
