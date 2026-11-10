# Cobros: cancelación de suscripciones (proyecto 2 de 4) — diseño

Fecha: 2026-11-10 · Estado: pendiente de aprobación · Sigue a `docs/superpowers/specs/2026-11-09-cobros-dinero-correcto-diseno.md` (ADR-0104, desplegado como `v2.0.0`).

## 1. Por qué

El dueño del producto quiere que cancelar se comporte como en Amazon: se avisa de que la suscripción se cancela, no se vuelve a cobrar y el acceso se conserva hasta que venza lo ya pagado. La revisión del código (2026-11-10, sobre `main`) encontró que el núcleo ya existe, pero con huecos que cuestan dinero o confianza:

1. **Suspender a un usuario no corta su cobro.** `PATCH /api/tenant/users/{id}` cambia el estado y no avisa a nadie: PayPal sigue cobrando a una persona que no puede entrar.
2. **Suspender una institución no corta el cobro de su propio plan**, y el de sus miembros se cierra con retraso (barrido cada 6 h, 200 filas por pasada), sin avisarles.
3. **Quien cancela no puede arrepentirse.** El miembro no puede volver a suscribirse hasta que su periodo termine (409 y el índice `member_sub_one_open`); pierde el acceso unos días aunque quiera seguir pagando.
4. **Si PayPal falla al cancelar, la baja se pierde.** El miembro recibe un 502, no queda nada escrito y tiene que acordarse de reintentar; mientras tanto PayPal cobra.
5. **La institución no puede hacer nada por un miembro:** ni cancelarle el cobro ni reembolsarle. No hay ninguna llamada de reembolso a PayPal en el código; los reembolsos solo se registran cuando alguien los hace a mano en PayPal.
6. **Nadie sabe por qué se van.** No se guarda fecha, origen ni motivo de la baja, y la institución no recibe aviso cuando un miembro cancela (solo cuando expira).

No hay instituciones reales vendiendo: se puede corregir sin migrar datos.

Dos tipos de suscripción entran en este diseño, con las mismas reglas:

- **Membresía:** un miembro paga a una institución (módulo `membership`, tabla `member_subscription`).
- **Plan:** una institución paga a la plataforma (módulo `billing`, tabla `tenant_subscription`).

## 2. Objetivos

- Nunca se cobra a quien no puede entrar: suspender un usuario o una institución corta el cobro en el mismo acto.
- Una baja pedida nunca se pierde: queda registrada aunque PayPal falle, se reintenta sola y se ve mientras esté pendiente.
- Quien cancela conserva el acceso hasta el último día pagado y puede arrepentirse antes de ese día sin perder acceso.
- La institución puede cancelar el cobro de un miembro y, si quiere, devolverle el último pago, sin salir de la aplicación.
- Cada baja deja fecha, origen y motivo.

## 3. Fuera de alcance

- Pausar una suscripción.
- Reembolso prorrateado automático de los días no usados. El único reembolso que inicia la aplicación es el del último pago completo, y siempre lo decide una persona.
- Ofertas de retención, descuentos para quedarse o pasos extra antes de cancelar. **Antiobjetivo:** cancelar nunca debe costar más de dos clics ni esconderse.
- Eliminar usuarios o instituciones: hoy no existe ningún camino de borrado. Regla para cuando exista: debe cortar los cobros con la misma mecánica que la suspensión (§4.4 y §4.5).
- Curso de pago único (proyecto 3) y alta pública (proyecto 4).
- Cambios en el tratamiento del pago fallido (§4.8 describe lo que ya hay y se conserva).

## 4. Diseño

### 4.1 Regla común de una baja

Vale para las dos suscripciones y para cualquier origen (§4.2 a §4.5):

1. **Primero se registra la intención, después se llama a PayPal.** La baja queda escrita (fecha, origen, motivo, quién) y la suscripción marcada como «no se renueva» antes de hablar con PayPal y fuera de cualquier transacción de base de datos, como hoy.
2. **Si PayPal confirma**, la baja queda confirmada. Si no confirma (error, tiempo agotado), queda **pendiente de confirmar**: el usuario ve su baja como hecha, y un proceso de fondo reintenta hasta lograrlo. El primer reintento ocurre como muy tarde a los **15 minutos**; no basta el barrido de 6 h.
3. **Un cobro que llegue con la baja ya pedida se devuelve entero y solo.** Se prometió «no se te volverá a cobrar»: si PayPal cobra antes de que la cancelación se confirme, la aplicación reembolsa ese cobro completo en PayPal, no extiende el periodo y lo muestra al superadministrador en el portal (§4.7) hasta que el reembolso quede hecho.
   - **Qué cobro cuenta:** el que PayPal ejecutó **después** del momento en que se pidió la baja (se compara la hora del cobro que da PayPal con la hora registrada de la petición, no la hora de llegada del webhook). Un cobro ejecutado antes de la petición es legítimo aunque su aviso llegue después: se conserva, el periodo se extiende y la baja vale para el fin de ese periodo nuevo.
   - **Quién lo paga:** la plataforma. El fallo es de la plataforma, no de la institución: el saldo de la institución queda exactamente como si ese cobro no hubiera existido (el cobro no llega a su libro mayor, o entra y sale completo: queda a criterio de quien lo construye), y la tarifa que PayPal no devuelve la absorbe la plataforma. No se comprueba el saldo de la institución y este reembolso nunca se bloquea.
4. **El acceso sigue hasta el fin del periodo pagado**, sin días de gracia. Si no hay periodo pagado por delante (suscripción gratuita o manual, o periodo ya vencido), la baja es inmediata, como hoy.
5. **Origen de la baja**, uno de: el propio miembro o institución, un administrador de la institución, suspensión del usuario, suspensión de la institución, PayPal (cancelada desde la cuenta de PayPal), la plataforma.

Una baja pendiente de confirmar se muestra a la institución (en su lista de miembros) y al superadministrador (en el portal, §4.7), no al miembro.

### 4.2 El miembro cancela

- En «Mi membresía» siempre se ve: plan, precio, fecha del próximo cobro y el botón **«Cancelar suscripción»**.
- El diálogo dice qué pasa («No se te volverá a cobrar. Conservas el acceso hasta el {fecha}.») y ofrece un **motivo opcional**: una lista corta (precio, no la uso, el contenido no es lo que esperaba, problemas técnicos, otro) y un texto libre de hasta 500 caracteres. Confirmar es el segundo y último clic; el motivo nunca bloquea.
- Tras confirmar: aviso en pantalla y correo con la fecha de fin (el correo ya existe). La institución recibe un aviso nuevo, «un miembro canceló», con el motivo; se puede silenciar como los demás avisos de membresía.
- Cancelar desde la cuenta de PayPal produce lo mismo (ya ocurre hoy); se registra con origen PayPal y sin motivo.

### 4.3 Arrepentirse: «Mantener mi suscripción»

Mientras queden días pagados de una suscripción cancelada, el miembro ve **«Mantener mi suscripción»** en lugar del botón de cancelar.

- **Restricción de PayPal:** una suscripción cancelada no se puede revivir. Mantenerla significa crear una suscripción nueva en PayPal cuyo **primer cobro es el día en que termina el periodo ya pagado**; el miembro tiene que aprobarla en PayPal. No es un solo clic, y la pantalla lo dice antes de salir hacia PayPal.
- El precio es el de la oferta vigente ese día; si cambió respecto al que pagaba, se muestra antes de continuar. Si la institución ya no ofrece la membresía, no hay botón.
- No hay hueco de acceso: la suscripción cancelada sigue vigente hasta su último día y la nueva toma el relevo ese día. No se cobra nada dos veces por los mismos días.
- Si el miembro no termina la aprobación en PayPal, no pasa nada: sigue cancelada con su fecha de fin (la suscripción a medias se descarta a las 24 h, como hoy).
- Antes de que la nueva empiece puede cancelarla también; vuelve al estado «cancelada, acceso hasta {fecha}».
- No consume un cupo de usuario nuevo: el miembro ya es usuario de la institución.

Para el **plan de la institución** ya se puede volver a contratar con el periodo ya pagado respetado. Se añade el botón **«Mantener mi plan»** en «Plan y uso» cuando el plan está cancelado, que contrata el mismo plan y periodicidad a partir del fin del periodo. Corrección obligada: mantener el mismo plan nunca se trata como subida de plan ni genera crédito (hoy `isUpgrade` devuelve verdadero para cualquier destino sin tope de usuarios, aunque sea el mismo plan).

### 4.4 La institución suspende a un miembro o le cancela el cobro

**Suspender a un usuario con membresía de pago corta su cobro siempre**, lo pida quien lo pida y por el camino que sea (interfaz o API), siguiendo §4.1 con origen «suspensión». El periodo pagado no se toca:

- Si la institución **levanta la suspensión** antes del fin del periodo, el usuario vuelve a entrar hasta esa fecha. El cobro **no** se reanuda; si quiere seguir, usa «Mantener mi suscripción».
- El usuario recibe un correo: su suscripción se canceló y no habrá más cobros.

En la interfaz, al suspender a un usuario que paga, el diálogo avisa («Este miembro tiene una suscripción activa. Se cancelará su cobro.») y ofrece la casilla **«Reembolsar el último pago»**.

**Cancelar el cobro sin suspender** (el caso «me lo pidió por correo»): en la lista de miembros, acción «Cancelar suscripción» con la misma casilla de reembolso y una nota opcional. Requiere el permiso que hoy da acceso a ingresos y miembros (`membership:manage`) y queda en la auditoría de la institución.

**Reembolso del último pago** (decisión de la institución, nunca automático):

- Es el último cobro completo de esa suscripción, entero. La aplicación lo ejecuta en PayPal: hace falta una llamada de reembolso que hoy no existe.
- **Cuándo se ofrece:** solo mientras el periodo que ese cobro pagó siga en curso y el cobro no esté ya reembolsado, ni en todo ni en parte. Vale también para un miembro que ya canceló y conserva acceso. No se ofrece con el periodo vencido (incluidos los días de gracia de un pago fallido): sería devolver un periodo ya disfrutado.
- **Permiso:** reembolsar exige `membership:manage`, también dentro del diálogo de suspender; quien solo puede gestionar usuarios suspende (y con ello corta el cobro) pero no ve la casilla. El cambio de estado del usuario por API no lleva ninguna opción de reembolso: el reembolso solo existe en la operación de cancelar la suscripción de un miembro.
- **Con reembolso, el acceso termina en ese momento**: se devolvió el periodo. Sin reembolso, sigue hasta el fin del periodo.
- Sale del saldo de la institución con las reglas de ADR-0104: se debita el importe bruto, se le devuelve la comisión de la plataforma y **la tarifa del procesador no se recupera** (PayPal no la devuelve). El diálogo muestra la cifra exacta que se descontará antes de confirmar.
- Solo se permite si el saldo total de la institución (incluido lo retenido) cubre ese descuento. Si no, la casilla aparece desactivada con la explicación; el superadministrador puede resolverlo a mano (reembolso en PayPal y ajuste del libro mayor, que ya existen).
- El libro mayor recibe el reembolso exactamente una vez, llegue antes la respuesta de PayPal o su webhook.
- Si PayPal rechaza el reembolso (por ejemplo, cobro de más de 180 días), la cancelación del cobro sigue adelante y el administrador ve que el reembolso no se hizo.

### 4.5 La plataforma suspende una institución

En el mismo acto, no en el siguiente barrido:

- Se cancela en PayPal **el plan de la institución** (hoy sigue cobrando) con origen «suspensión de la institución». El plan pagado se conserva hasta su fecha de fin por si se reactiva; el cobro no se reanuda solo.
- Se cancelan en PayPal **las membresías de todos sus miembros**, con el mismo origen. Con muchas membresías puede tardar: debe completarse sin intervención en menos de una hora para mil membresías, y lo que falle queda pendiente de confirmar (§4.1). Cada miembro recibe un correo: la institución está suspendida y no se le cobrará más.
- El periodo pagado de cada miembro se conserva: si la institución se reactiva antes de esa fecha, vuelven a entrar hasta entonces. (Hoy sus suscripciones se cierran del todo y sin aviso.)
- Los reembolsos a miembros de una institución suspendida los decide el superadministrador a mano.

### 4.6 La institución cancela su plan

Igual que §4.2: «Cancelar plan» en «Plan y uso» con motivo opcional (lista: precio, no lo usamos, nos falta una función, cambiamos de plataforma, otro), acceso al plan hasta el fin del periodo y después plan Gratis. Ya funciona así; se añaden el motivo, el registro de la baja y la regla de §4.1.

Al pasar a Gratis no se borra nada ni se desactiva a nadie: si la institución supera el tope de usuarios de Gratis, solo deja de poder añadir más (comportamiento actual). Las membresías de sus miembros siguen cobrándose: la venta está permitida en todos los planes, con la comisión de Gratis.

### 4.7 Lo que se ve

- **Miembro, «Mi membresía»:** plan, precio, próximo cobro o «Termina el {fecha}», y un solo botón según el estado: «Cancelar suscripción» o «Mantener mi suscripción».
- **Institución, lista de miembros** (hoy en Ingresos): estado del cobro de cada miembro, uno de: activa · cancelada, termina el {fecha} · pago fallido · baja pendiente de confirmar. Con origen y motivo de la baja cuando existan, y la acción «Cancelar suscripción». Un resumen de motivos de baja del periodo (cuántas por cada motivo).
- **Institución, lista de usuarios:** el diálogo de suspender de §4.4.
- **Institución, «Plan y uso»:** «Cancelar plan» o «Mantener mi plan».
- **Portal del superadministrador:** una lista de bajas pendientes de confirmar en PayPal (membresías y planes) con su antigüedad, los cobros posteriores a una baja aún sin reembolsar, y el motivo de baja en el detalle de cobros de cada institución. Una baja pendiente más de 24 h aparece destacada.

Todos los textos en español e inglés.

### 4.8 Pago fallido (se conserva lo que hay)

Cuando PayPal avisa de un cobro fallido o suspende la suscripción, pasa a «pago fallido»: el miembro o la institución conserva el acceso hasta el fin del periodo más los días de gracia configurados (7 por defecto), ve un aviso para actualizar su pago y recibe un correo. Si PayPal recupera el cobro, vuelve a activa; si se rinde, expira y se le avisa. Nada de esto cambia.

## 5. Datos

- En `member_subscription` y `tenant_subscription`: cuándo se pidió la baja, origen, motivo (código de lista y texto libre), quién la pidió, nota del administrador y cuándo la confirmó PayPal (vacío = pendiente). Todo nulo para las filas existentes.
- «Mantener mi suscripción» necesita que un miembro tenga a la vez una suscripción cancelada aún vigente y su sucesora; el índice `member_sub_one_open` hoy lo impide. Debe seguir siendo imposible tener dos suscripciones que cobren a la vez al mismo miembro en la misma institución.
- Una migración nueva (V45; fue V44 hasta integrar `main`, que ya tenía `V44__theme_catalog_contrast.sql`). Si un backend anterior sigue funcionando contra el esquema nuevo, se etiqueta `additive`; si no, `breaking`, con las consecuencias de `CONTRIBUTING.md`.

## 6. Restricciones

- PayPal nunca dentro de una transacción de base de datos; toda operación es idempotente ante webhooks o reintentos repetidos.
- Reglas de módulos (`ModularityTest`): `identity` y `tenancy` no pueden depender de `membership` ni de `billing`; `billing` no puede depender de `membership`. Las reacciones entre módulos se hacen como hoy: eventos publicados tras confirmar la transacción o interfaces de servicio.
- Cortar el cobro al suspender no puede depender de la interfaz: debe ocurrir aunque el cambio de estado llegue por API.
- El libro mayor es de solo añadir y cada reembolso se asienta una vez (claves de ADR-0104).
- Dinero y suscripciones siguen en tablas globales con filtro explícito por institución.
- Auditoría: toda baja o reembolso iniciado por un administrador o por la plataforma queda auditado con quién y por qué.

## 7. Queda a criterio de quien lo construye

- Nombres de columnas, de estados internos y de endpoints; forma de representar «pendiente de confirmar» y la sucesora.
- Mecanismo del reintento rápido (tarea propia o ampliar una existente) y de la cancelación masiva al suspender una institución.
- Si el reembolso se asienta al responder PayPal o al llegar su webhook, siempre que sea una sola vez.
- Dónde vive exactamente cada elemento de interfaz dentro de las páginas nombradas en §4.7.
- Textos concretos, respetando lo que cada uno debe comunicar.

## 8. Pruebas mínimas

1. El miembro cancela y PayPal responde bien: no se renueva, acceso hasta el fin del periodo, motivo guardado, aviso a la institución.
2. El miembro cancela y PayPal falla: la baja queda registrada y pendiente, el miembro la ve como hecha, el reintento la confirma.
3. Llega un cobro ejecutado después de pedir la baja y sin confirmar: se reembolsa entero, el periodo no se extiende y el saldo de la institución queda igual que antes del cobro. Un cobro ejecutado antes de la petición cuyo aviso llega después se conserva y extiende el periodo.
4. «Mantener mi suscripción»: sin hueco de acceso, primer cobro el día de fin del periodo, nunca dos suscripciones cobrando; abandonar la aprobación deja todo como estaba; cancelar la sucesora antes de que empiece.
5. Suspender a un usuario que paga, por API y sin interfaz: su cobro se cancela; al levantar la suspensión dentro del periodo vuelve a tener acceso y no se le cobra.
6. Cancelación por el administrador con reembolso: acceso terminado en el acto, saldo descontado en la cifra mostrada, un solo asiento aunque lleguen respuesta y webhook; saldo insuficiente lo impide; sin `membership:manage` o con el periodo vencido no se ofrece; reembolso rechazado por PayPal no impide la cancelación.
7. Suspender una institución: su plan y todas sus membresías dejan de cobrarse; los fallos quedan pendientes y se reintentan; al reactivarla dentro del periodo los miembros recuperan el acceso.
8. «Mantener mi plan» con el mismo plan sin tope de usuarios: no se trata como subida ni da crédito.
9. Cancelación desde PayPal: mismo resultado que §4.2 con origen PayPal.
10. Baja de una suscripción gratuita o manual, o con el periodo ya vencido: inmediata.

Además, antes de producción y contra el sandbox de PayPal: cancelar, reembolsar una venta de suscripción y aprobar una suscripción con inicio futuro.

## 9. Documentación al terminar

ADR nuevo en `memory/decisions/`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/tasks/backlog.md`, sección nueva en `docs/deploy.md` y entrada en `CHANGELOG.md`.

## 10. Decisiones del autor (no dictadas por el dueño del producto)

El dueño fijó: comportamiento tipo Amazon (aviso, sin más cobros, acceso hasta el fin de lo pagado) y aprobó, propuestas por el autor, las reglas de suspensión, reembolso opcional a criterio de la institución, motivo opcional, cancelación por el administrador, vista de estados y baja pendiente con reintento. Son decisión del autor, tomadas al escribir:

1. «Mantener mi suscripción» exige aprobar de nuevo en PayPal (se le había descrito como un solo clic; PayPal no permite revivir una suscripción cancelada). Alternativa descartada: suspender en PayPal en vez de cancelar y reactivar después; permite un clic, pero la fecha del siguiente cobro tras reactivar no está verificada y es dinero.
2. Un cobro que llegue con la baja pedida se reembolsa solo (§4.1, punto 3).
3. Con reembolso del último pago el acceso termina en el acto.
4. El reembolso exige saldo suficiente de la institución.
5. Primer reintento de una baja pendiente en 15 minutos como máximo; destacada en el portal a las 24 h.
6. Al suspender una institución, sus miembros conservan el periodo pagado y reciben un correo.
7. Eliminar usuarios o instituciones queda fuera porque hoy no existe.
8. Listas de motivos de §4.2 y §4.6.
9. El reembolso automático de §4.1 lo paga la plataforma (incluida la tarifa del procesador) y se decide por la hora del cobro en PayPal frente a la hora de la petición.
10. El reembolso del último pago solo se ofrece con su periodo en curso y exige `membership:manage`; suspender por API nunca reembolsa.
