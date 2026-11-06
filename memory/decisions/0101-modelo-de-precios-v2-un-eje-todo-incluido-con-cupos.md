---
tipo: adr
estado: aceptada
fecha: 2026-11-06
tags: [decision, cobros, planes, precios, negocio, ia, video, reuniones]
---

# ADR-0101: Modelo de precios v2, un solo eje (usuarios activos), todo incluido con cupos

Enmienda a [[0060-modelo-de-negocio-dos-modos-de-institucion]]. Diseño completo en `docs/superpowers/specs/2026-11-06-modelo-de-precios-v2-diseno.md`.

## Contexto
El modelo de ADR-0060 tiene dos ejes a la vez (tramos por usuarios registrados y plan `COMMUNITY` ilimitado para quien vende). Es difícil de explicar («si vendes cursos es otro modelo»), se canibaliza (`COMMUNITY` a $20 ilimitado con IA y alta manual es mejor que `STANDARD` $50 y `PRO` $100, así que nadie con más de 20 usuarios pagaría los tramos) y no acota los costes variables que llegaron después: IA por token ([[0032-gateway-ia-un-solo-punto-de-entrada]]), transcripción y almacenamiento de vídeo ([[0084-proveedor-de-video-propio-video-service]]) y reuniones por minuto y participante ([[0095-reuniones-realtimekit-grabadas-a-r2]]). Una clase grabada de 60 min con 20 personas cuesta ~$3; `BASIC` cobra $20 al mes.

## Decisión
- **Un solo eje visible: usuarios activos al mes** (inicio de sesión en 30 días, cualquier rol). Planes Gratis 30 / Básico $25 100 / Pro $59 300 / Campus $169 1 000 / Universidad a medida por estudiante al año.
- **Todo incluido con cupos mensuales** por plan: consultas de IA, minutos de reunión por participante, minutos de grabación, horas de transcripción y GB de vídeo. Dimensionados para que el coste en el peor caso (cupos agotados) no supere ~60 % del precio; a uso realista el margen bruto ronda 75–80 %.
- **Vender cursos es una función de todos los planes**, no un modo: comisión al retirar 10 / 8 / 5 / 3 % según plan. Abrir la inscripción pública es un interruptor de la institución. **El plan `COMMUNITY` desaparece.**
- **Paquetes** de pago único que no caducan (IA $7 por 1 000 consultas; reuniones $6 por 1 000 min + 100 de grabación) con PayPal Orders; se consumen después del cupo del mes.
- **Agotar un cupo pausa esa función**, nunca quita acceso; vencer baja a Gratis como hoy ([[0062-derecho-derivado-tope-de-usuarios-y-puerta-de-ia]]). Cupos por mes calendario.
- Anual con dos meses gratis en lugar de «15 % de descuento».
- Implementación: V41 (`billing_plan` con cupos y comisión, `tenant_usage_month`, `tenant_credit`, `billing_addon_pack`), `Entitlement` con cupos, medición en el gateway de IA, webhooks de RealtimeKit y `knowledge/request`, `UserSlotGuard` por activos, indicador `app.billing.enforce-quotas` para medir antes de imponer. Planes antiguos ocultos y vigentes para quien los tiene.

## Implementación (2026-11-06)
Migración **V42** (`billing_plan` con cupos y comisión; `billing_exemption`, `tenant_usage_month`, `tenant_credit`, `billing_addon_pack`, `tenant_pack_order`, `event_meeting_join`, `event_recording.billed_seconds`), `Entitlement` v2 con `Quotas`, `UsageMeter` (API pública) con desborde a créditos, `PackService` con PayPal Orders, puertas en IA, reuniones, transcripción y almacenamiento bajo `app.billing.enforce-quotas` (por defecto `false`: solo se mide). Frontend: «Plan y uso», portal (exención, uso, créditos, cupos por plan, meses gratis) y sección pública de precios. Desviaciones respecto a la spec en el plan `docs/superpowers/plans/2026-11-06-modelo-de-precios-v2.md`. Despliegue en `docs/deploy.md` §36.

## Alternativas descartadas
- Mantener dos modos y solo subir `COMMUNITY` de precio: sigue siendo dos modelos que explicar y no acota IA, vídeo ni reuniones.
- Precio por asiento registrado (como hoy): castiga al personal y a las cuentas dormidas; los activos se alinean con el valor y con el coste.
- Cobro por uso puro (céntimos por consulta o minuto): rentable pero ilegible para una institución educativa que presupuesta al año.
- Cupos ilimitados «con uso justo»: imposible de defender frente a una institución que graba todas sus clases.
- Paquetes que caducan a fin de mes: más simples de modelar pero generan quejas; el coste de honrar créditos es nulo.

## Consecuencias
- Un solo precio que explicar y una sola pregunta en la página de precios. Vender deja de requerir cambiar de plan.
- La plataforma mide por fin IA, reuniones y vídeo por institución y mes, y el portal muestra coste real contra precio.
- Las instituciones `COMMUNITY` actuales pierden el ilimitado (aviso con 60 días y cupón).
- **Decisiones del usuario (2026-11-06), con la opción recomendada en cada punto de la spec §8:** (1) precios tal como se proponen ($25 / $59 / $169, Gratis $0); (2) IA en Gratis con 100 consultas al mes; (3) nombres Gratis / Básico / Pro / Campus / Universidad; (4) pasarela local tratada como requisito previo del lanzamiento, fuera de esta spec; (5) Universidad se vende con contrato fuera de la plataforma (plan a medida `MANUAL`) hasta tener el primer cliente.
- El modelo queda aprobado; la implementación sigue el plan de trabajo de la spec §9 (pendiente de escribir el plan de tareas). Lo primero que se entrega es la herramienta de prueba: cupones por correo ([[0102-cupones-de-invitacion-por-correo]]).

Relacionado: [[0061-paypal-subscriptions-y-webhook]] · [[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]] · [[0068-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]]
