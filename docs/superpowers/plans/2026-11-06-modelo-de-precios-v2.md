# Modelo de precios v2 — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Un solo eje de precio (usuarios activos al mes), todo incluido con cupos mensuales de IA, reuniones, grabación, transcripción y vídeo; venta de cursos en todos los planes con comisión por plan; paquetes que no caducan; exención total por institución para despliegues en los que no se cobra; migración de los clientes actuales sin cortes.

**Architecture:** Todo vive en el módulo `billing` salvo los puntos de medición (eventos del gateway de IA, reuniones y grabaciones en `calendar`, transcripción y almacenamiento en `material`), que llaman a la API pública `billing.UsageMeter` y leen `billing.Entitlements`. Una migración **V42** aditiva añade los cupos al plan, la exención, el contador mensual, los créditos, el catálogo de paquetes y las entradas a reuniones. Indicador `app.billing.enforce-quotas` (por defecto `false`): primero se mide, después se impone.

**Spec:** `docs/superpowers/specs/2026-11-06-modelo-de-precios-v2-diseno.md` · ADR [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]] · exención: [[0103-exencion-de-cobros-por-institucion]]

## Global Constraints

- Migración **V42** con primera línea `-- compat: additive`. Solo `ALTER TABLE … ADD COLUMN`, `CREATE TABLE`, `UPDATE` de siembra e índices. Las tablas de dinero son globales sin RLS (como `billing_coupon`); `event_meeting_join` sí lleva RLS forzada (vive en `calendar`).
- `ModularityTest` verde: `billing` no importa `ai`, `calendar`, `material` ni `media`. La medición entra por `billing.UsageMeter` (API pública) y por el evento `ai.AiChatCompleted` que `billing` escucha.
- Los cupones y el canje al registro (V41) no cambian.
- Con `app.billing.enforce-quotas=false` **nada nuevo limita**: las reuniones siguen gobernadas por el interruptor manual `tenant_quota.meetings_enabled`, el almacenamiento por `tenant_quota`/ajustes, y la IA por el plan como hoy; solo se mide. Con `true` rigen los cupos del plan y las reuniones se habilitan solas si el plan trae minutos.
- `app.billing.enforce-plan=false` (ya existente) sigue siendo el interruptor global para instalaciones on-premise que no cobran; la exención por institución es la versión por inquilino administrada por el superadmin.
- Precio anual = mensual × (12 − `billing.annual_free_months`), por defecto 2 meses gratis; `annualDiscountPct` queda derivado para compatibilidad.
- Copia en `frontend/messages/es.json` y `en.json`; sin colores literales; estados en texto.
- Pruebas backend con Postgres local: `mvn -q test -Dtest=<Clase> -Dtest.external-db=jdbc:postgresql://127.0.0.1:5432/aulas_test` desde `backend/`. Frontend: Node 24 (`export PATH=/opt/node24/bin:$PATH`), `pnpm exec vitest run <ruta>`, `pnpm exec tsc --noEmit`, `pnpm exec eslint <ruta>`.

## Tasks

### Task 1 — Datos y planes (V42)
- [x] `V42__pricing_v2.sql`: columnas de cupos y comisión en `billing_plan` (`ai_calls_month`, `meeting_minutes_month`, `recording_minutes_month`, `transcription_minutes_month`, `video_gb`, `commission_pct`, `custom_domain`); siembra: FREE 30 activos y cupos; BASIC $25/100; PRO $59/300; CAMPUS nuevo $169/1 000; STANDARD y COMMUNITY inactivos con cupos heredados; `billing_exemption`; `tenant_usage_month`; `tenant_credit`; `billing_addon_pack` (+ siembra AI_1000 $7, MEET_1000 $6); `tenant_pack_order`; `billing_payment.kind` admite `ADDON_PACK`; `event_meeting_join` con RLS; `event_recording.billed_seconds`.
- [x] `BillingPlanStore.Plan` y `PlanCatalogService.PriceView` con los campos nuevos; `PlanCreate/PlanUpdate/PlanView` del portal; ajuste `billing.annual_free_months`.

### Task 2 — Derecho v2, exención, uso y créditos
- [x] `Entitlement` con `exempt`, `Quotas` (IA, reuniones, grabación, transcripción), `videoBytesLimit`, `commissionPct`, `quotasEnforced`; constructor de compatibilidad de 9 argumentos.
- [x] `EntitlementService`: exención primero; usuarios activos (30 días o creados en 30 días); `aiEnabled` con cupo; `sellingEnabled` universal; cupos por plan + créditos − uso del mes.
- [x] `UsageMeter` (API pública) + `UsageStore` (incremento atómico con desborde a créditos) + `CreditStore` + `ExemptionStore`.
- [x] `BillingTerms.commissionPct(tenantId)`; `WithdrawalSettings.current(tenantId)` lo usa.
- [x] Pruebas: `EntitlementServiceTest` (nuevos valores de FREE, exención, cupos y créditos), `UsageMeterTest`.

### Task 3 — Puntos de medición y puertas
- [x] IA: `ai.AiChatCompleted` publicado por el gateway tras un chat OK; `billing` lo cuenta. Búsqueda semántica del foro y búsqueda en vídeos cuentan una consulta por búsqueda.
- [x] Reuniones: `event_meeting_join` al entrar; al `meeting.ended` (o al limpiar un evento en curso) se suman minutos × participantes; `MeetingService.join` exige cupo cuando se imponen; `meetingsEnabled` deriva del plan cuando se imponen.
- [x] Grabación: al `UPLOADED` con duración se suman minutos una sola vez (`billed_seconds`).
- [x] Transcripción: `requestVideoTranscription` exige cupo y suma la duración del vídeo.
- [x] Vídeo: `QuotaService.current()` usa el límite del plan cuando se imponen y no hay anulación.
- [x] Pruebas de cada punto (foro, vídeo, reuniones, grabaciones, transcripción, cuota).

### Task 4 — Portal del superadmin
- [x] Exención: `GET/PUT /api/platform/billing/tenants/{id}/exemption`; `TenantSubscriptionRow.exempt`; uso del mes y créditos en `TenantBillingDetail`; alta manual de créditos (`POST /tenants/{id}/credits`).
- [x] Editor de planes con cupos, comisión y dominio propio; ajustes con «meses gratis del anual».
- [x] Frontend: `tenant-billing-view` (interruptor «Exenta de cobros», tarjeta de uso, créditos manuales), `plans-view` (campos nuevos), `subscriptions-view` (insignia Exenta).

### Task 5 — Institución: «Plan y uso» y paquetes
- [x] `GET /api/tenant/billing` con `entitlement` v2, `credits`, `packs`; `POST /packs/{code}/checkout` (PayPal Orders v2), `POST /packs/return`, webhook `PAYMENT.CAPTURE.COMPLETED` idempotente; `billing_payment` kind `ADDON_PACK`.
- [x] `FakePayPal` con `/v2/checkout/orders` y captura; `PackFlowTest`.
- [x] Frontend `billing-view`: banda de exención, tarjeta «Uso de este mes» (QuotaBars), tarjeta «Paquetes» con compra y retorno `?pack=return`, tarjetas de plan con cupos y comisión; `plan-grid`; aviso de grabación en la sala cuando no quedan minutos.

### Task 6 — Precios públicos, documentación y cierre
- [x] `PublicPlans` con cupos, comisión y `annualFreeMonths`; `pricing-section` con la copia de la spec §5 (titular, subtítulo, tres preguntas) y las cantidades por plan.
- [x] `docs/deploy.md` §36 (V42, `APP_BILLING_ENFORCE_QUOTAS`, humo, activar cupos tras medir); CHANGELOG; ADR-0103 (exención); memoria.
- [ ] Suites completas backend y frontend; fusión en `main`.

## Desviaciones respecto a la spec (implementación 2026-11-06)

- **Planes:** en lugar de códigos nuevos con los viejos ocultos, `BASIC` y `PRO` se **actualizan en su sitio** (nombre, precio, tope y cupos; sus ids de PayPal se anulan y las suscripciones aprobadas conservan su precio) y se añade `CAMPUS`; `STANDARD` y `COMMUNITY` quedan ocultos con los cupos del plan equivalente y **la comisión global** (no la del plan nuevo), para no cambiar las condiciones de quien ya los contrató.
- **Comisión de Gratis:** sigue el ajuste global (`billing.withdrawal_commission_pct`, 10 % por defecto) en lugar de un 10 % fijo, para que el superadmin pueda moverla.
- **Reuniones:** los minutos se miden al `meeting.ended` como duración real × personas que entraron (registradas en `event_meeting_join`), acotada a la planificada más 2 h; sin aviso de inicio no se mide. Los eventos «en curso» sin aviso de fin se miden con la duración planificada al limpiarlos.
- **Grabación:** el cupo es un aviso (la sala muestra «no se puede grabar» al anfitrión); RealtimeKit no consulta antes de grabar.
- **Transcripción:** el cupo se expresa en minutos y se descuenta la duración del vídeo al pedir la transcripción.
- **Chat de IA:** el gateway publica `AiChatCompleted` y `billing` lo cuenta; hoy no hay consumidor de chat, así que las consultas medidas son las búsquedas semánticas (foro y vídeos).
- **`Quota` en el frontend:** el backend serializa `limit`, `used`, `fromCredits` y `credits`; lo derivado se calcula en el cliente (`quotaRemaining`, `quotaExhausted`).
