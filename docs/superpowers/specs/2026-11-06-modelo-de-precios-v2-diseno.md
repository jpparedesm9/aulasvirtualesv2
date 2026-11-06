# Modelo de precios v2: un solo eje, todo incluido con cupos (diseño)

Fecha: 2026-11-06 · Estado: **aprobada por el usuario (2026-11-06) con las opciones recomendadas de §8** · ADR: [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]] (enmienda a [[0060-modelo-de-negocio-dos-modos-de-institucion]]) · Sustituye la tabla de planes de `docs/superpowers/specs/2026-10-14-cobros-a-planes-de-plataforma-diseno.md` §1; el resto de A, B y C (PayPal, membresía, libro mayor, retiros, cupones) se conserva.

## 1. Problema

El modelo vigente (ADR-0060) tiene dos ejes de precio a la vez: tramos por usuarios registrados para la «institución cerrada» y un plan `COMMUNITY` de $20 con usuarios ilimitados para quien vende. Eso produce tres fallos:

1. **Es difícil de explicar.** Al usuario hay que contarle que si vende cursos entra en «otro modelo». Dos tablas de precios para un solo producto.
2. **Se canibaliza.** `COMMUNITY` ($20, ilimitado, con IA, alta manual permitida, membresía a $0 válida) es estrictamente mejor que `STANDARD` ($50) y `PRO` ($100). Cualquier institución con más de 20 usuarios lo elegirá y nunca venderá nada.
3. **No cubre los costos variables.** Desde octubre la plataforma incluye IA (coste por token), vídeo con transcripción y búsqueda (coste por hora y por GB) y reuniones nativas (coste por minuto y participante). Ninguno está acotado por plan: una institución de 20 usuarios en `BASIC` ($20) puede gastar más de eso en una sola semana de clases grabadas.

## 2. Principios

- **Un solo eje visible: el tamaño de la institución**, medido en usuarios activos al mes. Es lo único que el comprador tiene que responder.
- **Todo incluido con cupos mensuales.** Cada plan trae IA, vídeo, reuniones y grabación en cantidades proporcionales al tamaño. Los cupos son lo que hace rentable el plan; están dimensionados para que el coste en el peor caso (cupos agotados) no supere ~55 % del precio.
- **Vender cursos es una función, no un modo.** Disponible en todos los planes, incluido el gratuito. La plataforma cobra una comisión al retirar, que baja con el plan. Abrir o cerrar la inscripción pública es un interruptor de la institución, no un plan.
- **Nadie pierde acceso.** Agotar un cupo pausa esa función hasta el mes siguiente o hasta comprar un paquete; vencer un plan baja a Gratis sin desmatricular a nadie (como hoy).
- **Lo que no es sencillo de explicar no entra.** Sin prorrateos, sin precio por asiento extra, sin cupos distintos por rol.

## 3. Planes propuestos

Precios en USD, mensuales; anual con **dos meses gratis** (sustituye el «15 % de descuento», que la gente entiende peor).

| | Gratis | Básico | Pro | Campus | Universidad |
|---|---|---|---|---|---|
| **Precio / mes** | $0 | $25 | $59 | $169 | a medida (ref. $1 por estudiante activo/mes, anual) |
| **Usuarios activos / mes** | 30 | 100 | 300 | 1 000 | >1 000 |
| Vídeo almacenado | 2 GB | 25 GB | 100 GB | 300 GB | a medida |
| Subtítulos y búsqueda en vídeos | — | 3 h/mes | 10 h/mes | 30 h/mes | a medida |
| Consultas de IA / mes | 100 | 1 000 | 2 500 | 8 000 | a medida |
| Minutos de reunión / mes (por participante) | 300 | 2 000 | 5 000 | 12 000 | a medida |
| Minutos de grabación / mes | — | 200 | 600 | 1 500 | a medida |
| Vender cursos y membresías | sí | sí | sí | sí | sí |
| Comisión al retirar | 10 % | 8 % | 5 % | 3 % | negociada |
| Dominio propio | — | — | sí | sí | sí |
| Soporte | comunidad | correo | correo prioritario | gestor | gestor |

**Paquetes** (mismo precio en todos los planes, pago único, **no caducan**, se consumen después del cupo del mes):

| Paquete | Precio | Contenido |
|---|---|---|
| IA | $7 | 1 000 consultas |
| Reuniones | $6 | 1 000 minutos de reunión + 100 de grabación |

El almacenamiento no se vende por paquete: crece con el plan (o el superadmin lo amplía a mano, como hoy con `tenant_quota`).

### 3.1 Definiciones que ve el usuario

- **Usuario activo:** cualquier persona (estudiante, docente o administrador) que inició sesión en los últimos 30 días. Una cuenta creada que nunca entra no cuenta. Un estudiante que terminó su curso y ya no entra deja de contar solo.
- **Consulta de IA:** un mensaje al asistente (de docente o estudiante) que la IA responde. La búsqueda semántica y la indexación no se cuentan.
- **Minuto de reunión:** un minuto de una persona dentro de una reunión. Una clase de 60 min con 20 personas son 1 200 minutos.
- **Minuto de grabación:** un minuto de reunión grabada.
- **Hora de subtítulos y búsqueda:** una hora de vídeo enviada a transcribir y analizar. Subir y reproducir vídeo no consume horas; solo cuenta contra el almacenamiento.

### 3.2 Qué pasa en los límites

| Situación | Comportamiento |
|---|---|
| Usuarios activos al 80 % del tope | Aviso al administrador (correo y banda en el panel). |
| Usuarios activos por encima del tope | Se bloquean altas nuevas, matrículas nuevas y la auto-inscripción pública hasta subir de plan. Nadie pierde acceso. Mismo código 409 `PLAN_LIMIT_REACHED` que hoy. |
| Cupo de IA agotado | El asistente responde «tu institución agotó las consultas de este mes» con enlace a paquetes; los paquetes se consumen antes de rechazar. |
| Minutos de reunión agotados | No se pueden iniciar reuniones nuevas; las que están en curso terminan con normalidad. El anfitrión ve el aviso al entrar. |
| Minutos de grabación agotados | La reunión se puede hacer, pero sin grabar (aviso al anfitrión). |
| Horas de transcripción agotadas | El botón «Transcribir» se desactiva con aviso; los vídeos se reproducen igual. |
| Almacenamiento lleno | No se pueden subir vídeos ni archivos nuevos (ya existe en `QuotaService`). |
| Plan vencido | Baja a Gratis: cupos de Gratis, nadie desmatriculado, contenido intacto (como hoy, ADR-0062). |

Los cupos se reinician el día 1 de cada mes calendario (más simple de explicar que «tu periodo de facturación»; la diferencia económica es irrelevante).

## 4. Economía unitaria

Supuestos de coste (verificar con las facturas reales del primer trimestre; todos son parámetros del portal):

| Recurso | Coste unitario supuesto | Fuente |
|---|---|---|
| Consulta de IA (~3 000 tokens, modelo de gama media) | $0,005 | `ai_call.cost_usd` real por institución |
| Minuto de reunión por participante | $0,002 | RealtimeKit (ADR-0095) |
| Minuto de grabación | $0,010 | RealtimeKit (ADR-0095) |
| Almacenamiento de vídeo | $0,015 por GB-mes | Cloudflare R2 |
| Transcripción y análisis | $0,19 por hora | servicio de vídeo (ADR-0084) |
| Codificación | $0,05 por hora (estimado) | servicio de vídeo propio |
| PayPal sobre la cuota | ~5,4 % + $0,30 | tarifa internacional |

Coste mensual **con todos los cupos agotados** (peor caso) frente al precio:

| Plan | IA | Reuniones + grabación | Vídeo (almacén + transcripción + codificación) | PayPal | Coste total | Precio | Coste / precio |
|---|---|---|---|---|---|---|---|
| Gratis | $0,50 | $0,60 | $0,03 | — | **$1,13** | $0 | coste de adquisición |
| Básico | $5,00 | $4,00 + $2,00 | $0,38 + $0,57 + $0,15 | $1,65 | **$13,75** | $25 | 55 % |
| Pro | $12,50 | $10,00 + $6,00 | $1,50 + $1,90 + $0,50 | $3,49 | **$35,89** | $59 | 61 % |
| Campus | $40,00 | $24,00 + $15,00 | $4,50 + $5,70 + $1,50 | $9,43 | **$100,13** | $169 | 59 % |

Con un uso realista del 30–40 % de los cupos, el margen bruto queda en torno al 75–80 %. El peor caso nunca pierde dinero. Un tenant gratuito cuesta como mucho ~$1 al mes; es un coste de adquisición aceptable y el cupo de IA de 100 consultas es el gancho para probar la plataforma.

Comparación con el mercado (noviembre 2026): Skool cobra $9 + 10 % o $99 + 2,9 % con miembros ilimitados pero sin reuniones nativas ni IA propia; Circle $89–$199 con 2 %–1 %; MoodleCloud $160/año hasta 50 usuarios sin IA, vídeo ni reuniones; Zoom cuesta $13+ por anfitrión. «Básico a $25 con reuniones, vídeo e IA incluidos» es una propuesta clara frente a cualquiera de ellos.

## 5. Cómo se explica en la página de precios

Titular: **«Elige el plan por el tamaño de tu institución. Todo lo demás viene incluido.»**

Subtítulo: «Aulas, comunidad, vídeo, reuniones en vivo e inteligencia artificial en todos los planes, con cupos mensuales generosos. ¿Vendes cursos? Hazlo en cualquier plan: solo cobramos una comisión cuando retiras tu dinero.»

Tres preguntas frecuentes, y no más:
1. **¿Qué es un usuario activo?** Quien inicia sesión en el mes. Cuentas dormidas no cuentan.
2. **¿Qué pasa si agoto un cupo?** Esa función se pausa hasta el mes siguiente, o compras un paquete que no caduca. Nunca pierdes acceso a tu contenido.
3. **¿Qué pasa si crezco o dejo de pagar?** Si creces, subes de plan cuando quieras y aplica al instante. Si dejas de pagar, bajas a Gratis y nadie pierde su cuenta.

## 6. Cambios en el producto

Todo se apoya en lo que ya existe: `billing_plan` parametrizable, `Entitlements` como única puerta (ADR-0062), `ai_call` con `tenant_id` y `cost_usd`, `tenant_quota`, `last_login_at`, `membership_offer`, webhooks de RealtimeKit y del servicio de vídeo.

### 6.1 Datos (migración V41 `billing_plans_v2`)

- `billing_plan`: `kind` pasa a `('FREE','PAID','CUSTOM')` (`COMMUNITY` desaparece; `TIERED` → `PAID`). Columnas nuevas: `max_active_users int` (sustituye el significado de `max_users`), `ai_calls_month int`, `meeting_minutes_month int`, `recording_minutes_month int`, `transcription_hours_month numeric(6,1)`, `video_gb int`, `commission_pct numeric(5,2)`, `custom_domain boolean`. `max_users` se mantiene una versión para los planes antiguos y se retira después.
- Siembra de Gratis, Básico, Pro y Campus con los valores de §3. Los planes actuales (`BASIC`, `STANDARD`, `PRO`, `COMMUNITY`) quedan `active=false`: **ocultos para nuevos, vigentes para quien los tiene** (§7).
- `tenant_usage_month (tenant_id, month date, ai_calls int, meeting_minutes int, recording_minutes int, transcription_seconds int, updated_at)`: contador por institución y mes calendario. Global, sin RLS, fuera del respaldo de la institución (como `ai_call`).
- `tenant_credit (id, tenant_id, kind AI|MEETING|RECORDING, units int, source PAYPAL_ORDER|MANUAL, order_id, created_at)`: paquetes comprados; el saldo es la suma menos lo consumido (`tenant_credit_use`).
- `billing_addon_pack (code, name, kind, units, bonus_kind, bonus_units, price_cents, active)`: catálogo de paquetes editable desde el portal.

### 6.2 Derecho (`billing.Entitlements`)

`Entitlement` gana `Quota ai, meetings, recording, transcription, videoBytes` con `limit`, `used`, `credits`, `remaining`, y `maxActiveUsers`/`activeUsers`. Métodos nuevos: `requireAiCall()`, `requireMeetingMinutes(int estimate)`, `requireRecording()`, `requireTranscription(Duration)`. `requireAi()` existente pasa a comprobar también el saldo. `sellingEnabled` es `true` para todo plan en vigor, Gratis incluido. La caché de 30 s se conserva; el uso se lee en fresco solo al llegar al 90 %.

### 6.3 Medición

- **IA:** el gateway ya escribe `ai_call`; en la misma transacción incrementa `tenant_usage_month.ai_calls` cuando `slot IN (TEACHER, STUDENT)`, `outcome='OK'` y `from_cache=false`. Al agotar el cupo consume `tenant_credit` AI. Las respuestas desde caché no cuentan (incentivo a la caché, ADR-0034).
- **Reuniones:** los webhooks de RealtimeKit (`participantLeft`, `meeting.ended`) traen las duraciones; el módulo `calendar` suma minutos por participante y minutos de grabación. La puerta se evalúa al **crear la reunión perezosa** (ADR-0095): sin saldo no se crea. `tenant_quota.meetings_enabled` pasa a derivarse del plan (interruptor manual del superadmin solo como anulación).
- **Vídeo:** `tenant_quota.video_bytes_limit` en `NULL` significa «el del plan» (hoy significa «sin límite»; migrar los `NULL` actuales a límite explícito del plan). Las horas de transcripción se suman al pedir `knowledge/request` con la duración del vídeo.
- **Usuarios activos:** `SELECT count(*) FROM app_user WHERE status='ACTIVE' AND last_login_at >= now() - interval '30 days'`. `UserSlotGuard` lo usa en lugar de contar registrados; se aplica también a la auto-inscripción pública (`/unirse`).

### 6.4 Venta y comisión

- `membership_offer` deja de depender del tipo de plan; la institución abre o cierra la membresía desde su panel en cualquier plan (interruptor «Inscripción pública»).
- `withdrawal` lee `commission_pct` del plan vigente **en el momento de la solicitud**; `billing.withdrawal_commission_pct` queda como valor por defecto para planes sin columna.

### 6.5 Paquetes (compra única)

Nuevo flujo PayPal **Orders** (no Subscriptions) en `billing`: `POST /api/billing/packs/{code}/checkout` → aprobación → captura → fila `tenant_credit`. Mismo `RestClient`, mismo webhook (`PAYMENT.CAPTURE.COMPLETED`), idempotente por `order_id`. El superadmin puede acreditar paquetes a mano (`source=MANUAL`).

### 6.6 Portal del superadmin

- Edición de cupos y comisión por plan; catálogo de paquetes.
- Vista «Uso por institución»: consumo del mes contra cupo y **coste real** (`sum(ai_call.cost_usd)`, minutos × tarifa) contra precio; alerta cuando el coste de una institución supera el 70 % de su cuota.
- Parámetros de coste unitario (§4) para que la alerta siga a las facturas reales.

### 6.7 Frontend de la institución

- Página «Plan y uso» (hoy «Plan»): barras por cupo, usuarios activos, saldo de paquetes, botón de compra de paquete y de cambio de plan.
- Avisos al 80 % y 100 % (banda + correo a los administradores por `notification`).
- Mensajes de agotamiento en el asistente de IA, en la entrada a la reunión, en «Transcribir» y en la subida.

### 6.8 Página pública de precios

Rediseño con la tabla de §3 y el texto de §5. Sin mención a «modos».

## 7. Migración de los clientes actuales

> **Implementado (2026-11-06) con una desviación:** `BASIC` y `PRO` se actualizan en su sitio y se añade `CAMPUS`; `STANDARD` y `COMMUNITY` quedan ocultos con cupos heredados y la comisión global. Detalle en el plan `docs/superpowers/plans/2026-11-06-modelo-de-precios-v2.md` («Desviaciones»).

- Las suscripciones vigentes conservan plan y precio (PayPal no cambia) hasta que la institución cambie de plan por su cuenta. Se les asignan los cupos del plan nuevo más cercano por precio (`BASIC` $20 → cupos de Básico; `STANDARD` $50 → Pro; `PRO` $100 → Campus; `COMMUNITY` $20 → Básico).
- `COMMUNITY` pierde el «ilimitado»: 100 activos como Básico. Dado que hoy hay muy pocas instituciones, se les avisa por correo con 60 días y un cupón de un mes de Pro para suavizar el cambio.
- Los `NULL` de `tenant_quota.video_bytes_limit` se convierten en el límite del plan antes de activar la puerta.
- Indicador `app.billing.enforce-quotas` (como `enforce-plan`): desplegar primero midiendo sin imponer, revisar una o dos semanas de `tenant_usage_month` contra los cupos y recién entonces imponer.

## 8. Decisiones abiertas para el usuario

> **Resueltas el 2026-11-06:** el usuario aceptó la propuesta completa con la opción recomendada en cada punto (precios de §3, IA en Gratis, nombres propuestos, pasarela local como requisito previo fuera de esta spec, Universidad con contrato fuera de la plataforma). La primera entrega es la herramienta de prueba: cupones por correo ([[0102-cupones-de-invitacion-por-correo]]).

1. **Precios exactos** de §3. Los propuestos salen de la economía unitaria y de los referentes; se pueden mover ±20 % sin romper el margen.
2. **IA en Gratis**: se propone sí (100 consultas) porque es el gancho. La alternativa es «solo con plan de pago» como hoy.
3. **Nombres**: Gratis / Básico / Pro / Campus / Universidad. «Campus» sugiere colegio o instituto; alternativa «Institución».
4. **Pasarela local** (Payphone, Kushki, PlacetoPay o transferencia con activación manual): no es parte de esta spec pero condiciona la salida al mercado en Ecuador más que cualquier precio. Se recomienda tratarla como requisito previo del lanzamiento.
5. **Universidad por estudiante al año**: ¿se vende con contrato fuera de la plataforma (como hoy el plan a medida `MANUAL`) o se modela en el portal con precio por asiento? Se propone fuera, hasta tener el primer cliente.

## 9. Plan de trabajo sugerido

1. Decidir §8 y aprobar esta spec → ADR-0101 pasa a aceptada.
2. Tarea 1: V41 + planes nuevos + planes viejos ocultos + `tenant_usage_month` (solo medir, `enforce-quotas=false`).
3. Tarea 2: medición de IA, reuniones y transcripción; vista de uso en el portal.
4. Tarea 3: `Entitlement` con cupos, usuarios activos y comisión por plan; `sellingEnabled` universal; interruptor de inscripción pública.
5. Tarea 4: página «Plan y uso», avisos, mensajes de agotamiento.
6. Tarea 5: paquetes con PayPal Orders.
7. Tarea 6: página pública de precios y migración de clientes (§7); activar `enforce-quotas`.
