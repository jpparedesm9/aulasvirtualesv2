---
tipo: adr
estado: aceptada
fecha: 2026-11-21
tags: [decision, cobros, checkout, pagoplux, facturacion, datos-personales, consentimiento, cifrado, secretbox, rls, migracion, ruc, privacidad]
---

# ADR-0137: perfiles de facturación guardados, con consentimiento y cifrados (V64)

**Enmienda la decisión «los datos personales del pagador no se guardan»** de la spec de PagoPlux (`docs/superpowers/specs/2026-11-18-pagoplux-diseno.md` §4.2, [[0125-pagoplux-procesador-principal-junto-a-paypal]]). El pedido (`payment_intent`) sigue sin guardarlos: solo el HMAC de la identificación. Lo nuevo es una tabla aparte, opcional y con consentimiento expreso. Spec `docs/superpowers/specs/2026-11-21-checkout-unico-y-perfiles-de-facturacion-diseno.md` §5.3 y §5.4; plan `docs/superpowers/plans/2026-11-21-checkout-unico-y-perfiles-de-facturacion.md`. Va con [[0136-checkout-unico-en-pagar]]. Rama `claude/checkout-unico-perfiles-facturacion`, commits `ed384286..e84cc00b` (20), **sin empujar, fusionar ni desplegar**. Migración **V64 aditiva**; ninguna variable nueva; despliegue en `docs/deploy.md` §57.

## Contexto

Cada compra con PagoPlux pedía los cinco datos del pagador (identificación, nombre, dirección, teléfono, correo); solo nombre, correo y cédula se prellenaban del usuario. El dueño pidió **no volver a teclearlos** en la recompra y admitir el **RUC de sociedades** y de entidades públicas (una institución no podía facturar a su nombre). Guardar dato personal exige consentimiento, aislamiento entre instituciones y un cifrado que no dependa de la base.

## Decisión

### Qué se guarda y qué nunca

- Tipo de identificación (`CEDULA` | `RUC`), identificación, nombre o razón social, dirección, teléfono y correo, más una **etiqueta** opcional (1 a 40) y la marca de **predeterminado**.
- **Nunca nada de la tarjeta.** El Paybox la pide en su propia ventana; la creación del pedido no cambia de contrato (el navegador sigue mandando `payer` con los datos del perfil elegido o del formulario).

### Ámbitos y quién los lee

| Ámbito | Para | Quién lee y escribe |
|---|---|---|
| `INSTITUTION` (`owner_user_id` nulo) | `PLAN`, `PACK` | quien tenga `billing:manage` en esa institución |
| `PERSONAL` (`owner_user_id` = el usuario) | `MEMBERSHIP` con sesión | solo ese usuario, en esa institución |

Un perfil de otra institución, o personal de otro usuario, responde **404** igual que uno inexistente. API en `billing` (`/api/tenant/billing-profiles`: `GET ?scope=`, `POST`, `PUT /{id}`, `DELETE /{id}`); al borrar el predeterminado lo hereda el más reciente. Se gestionan sin comprar nada desde «Datos de facturación guardados: N · Gestionar» en «Plan y pagos» (`INSTITUTION`) y en «Mi membresía» (`PERSONAL`, solo si hay alguno).

### Persistencia: `V64__billing_profile.sql` (`-- compat: additive`)

- Tabla `billing_profile`: `tenant_id` (cascada), `owner_user_id` (FK a `app_user`, cascada), `label`, **`data_enc`**, `is_default`, **`consent_at` y `consent_by`** (cuándo y quién aceptó guardar, obligatorios), `created_at`, `updated_at`, `updated_by`; índice `(tenant_id, owner_user_id)` y dos únicos parciales (un predeterminado para la institución y uno por usuario).
- **Cifrado:** los seis datos van juntos en un JSON sellado con `SecretBox` (AES-256-GCM con `SETTINGS_MASTER_KEY`, [[0069-secretbox-cifrado-de-datos-de-otros-modulos]]) con el contexto **`billing-profile:<institución>:<id>`**: un valor copiado a otra fila no se abre. Sin la clave maestra, guardar y editar responden 503 `BILLING_PROFILE_UNAVAILABLE` y **la lista vuelve VACÍA** con `canSave: false`: los perfiles existentes no se muestran (no se borran; reaparecen al volver la clave), así que una lista vacía no significa «sin perfiles». **Comprar sin guardar sigue siendo posible**.
- **RLS forzada** (`ENABLE` + `FORCE` + política `tenant_isolation`), **a diferencia del resto de tablas de cobros**, que son globales sin RLS: es dato personal de una institución. El almacén filtra además siempre por institución y dueño. `RlsInvariantTest` la exige.
- **Fuera del respaldo nativo** de la institución (`BackupFlowTest` la lista como excluida): va cifrada con una clave de la plataforma y restaurarla en otra instalación no la abriría.
- **Máximo 5 perfiles por ámbito** (409 `BILLING_PROFILE_LIMIT` al sexto), serializado con un bloqueo consultivo por ámbito.

### Consentimiento

- La casilla «Guardar estos datos para futuras compras» **nunca nace marcada, en ningún flujo**; guardar un perfil nuevo exige que la persona la marque. El `POST` sin `consent: true` es 422 `consent`. El texto dice quién los verá (quienes administran los cobros de la institución, o «Solo tú los verás» en `PERSONAL`), que se pueden editar o borrar y que no se guarda nada de la tarjeta.
- En el alta pública de membresía (sin sesión) no hay casilla: «Solo se usan para este pago».
- Si guardar falla, **el pago sigue** con los datos tecleados, solo esa vez, y no se reintenta el guardado en ese checkout.
- Edición en línea en el checkout **sin botones «Guardar cambios» ni «Borrar»**: la edición se guarda con el clic de pagar (la pantalla lo dice junto al formulario), «Usar otros datos» permite pagar solo esa vez y borrar vive en el gestor.

### Filas que ya no se descifran

Tras **rotar `SETTINGS_MASTER_KEY`** los perfiles guardados dejan de abrirse. Antes eran invisibles, no se podían borrar y seguían contando para el tope (409 para siempre, contra la promesa «puedes borrarlos cuando quieras»). Ahora la lista los devuelve como **marcadores `readable: false`** (sin datos; conservan id, etiqueta, predeterminado y fecha), el gestor los muestra como «No se pueden leer» con solo «Borrar», el checkout no los ofrece pero los cuenta para el tope (nunca ofrece un guardado que el servidor rechazaría), y un `PUT` los reescribe con la clave actual. Un solo `WARN` por lectura, con ids.

### Mismas reglas de forma que el pago

`PayerRules` (topes y saneado, extraídos de `IntentService` al módulo `pagoplux`) y **las mismas anotaciones de Bean Validation** en `PayerData` que en el cuerpo del pago (`@NotBlank`, `@Size` con las constantes de `PayerRules`, `@Email`), validadas con el `Validator` en el servicio de perfiles; una prueba de paridad compara las anotaciones campo a campo. Así un perfil guardado no puede fallar luego al pagar por su forma. Los rechazos nombran el campo (`payer.<campo>`, `label`, `consent`), **nunca el valor**. Lo que se guarda es lo ya saneado y normalizado, y es lo que el checkout envía después.

### Identificación ecuatoriana (`EcuadorId`, pública en `pagoplux`, y `ecuador-id.ts`)

| Tipo | Forma | Verificador |
|---|---|---|
| Cédula | 10 dígitos, provincia 01–24 o 30, tercer dígito 0–5 | módulo 10 |
| RUC persona natural | cédula + establecimiento ≠ `000` (antes solo `001`) | el de la cédula |
| RUC sociedad privada | 13 dígitos, tercer dígito 9, establecimiento ≠ `000` | módulo 11, coeficientes 4 3 2 7 6 5 4 3 2 |
| RUC entidad pública | 13 dígitos, tercer dígito 6, establecimiento ≠ `0000` | módulo 11, coeficientes 3 2 7 6 5 4 3 2 |

Un valor de verificador 10 nunca es válido (vectores en las dos suites). El tipo elegido debe coincidir con el reconocido (422 `payer.identification`). Sale activado, sin interruptor.

## Alternativas descartadas

- **Seguir sin guardar** (spec de PagoPlux §4.2): mantiene los cinco campos en cada compra, justo lo que el dueño pidió quitar.
- **Ocultar las filas ilegibles** (lo que hizo la primera versión): imborrables y contando para el tope tras una rotación.
- **Tipo «Pasaporte» para extranjeros:** pendiente de que PagoPlux confirme si su Paybox y el aviso lo admiten; mientras, la pista lleva a PayPal.

## Consecuencias y límites conocidos

1. **Aviso del SRI:** algunos RUC nuevos pueden no cumplir el dígito verificador. Si aparece un caso real, la validación de sociedades se relaja a solo la forma con un cambio de código (no hay ajuste de plataforma).
2. **Coincidencia de identificación en la liquidación sin probar con RUC de sociedad:** `require-identification-match` exige que la identificación del aviso de PagoPlux coincida con la del pedido; si PagoPlux devuelve otra cosa para un RUC de sociedad, el pago cae en «en revisión» (no se pierde, se concilia en la bandeja). Con el sandbox rechazando todo, tampoco está probada con cédula. Se prueba con los dos antes de activar PagoPlux en producción.
3. **Rotar la clave maestra deja ilegibles los perfiles** (ver arriba y `docs/deploy.md` §6.10 y §57): quedan como «No se pueden leer» para borrarlos, o se borran sus filas como parte de la rotación.
4. El permiso de `INSTITUTION` se comprueba en el controlador, no en el servicio.
5. **Un `PUT` conserva el `consent_at` y el `consent_by` originales**, y **el texto del consentimiento que vio la persona no se guarda ni se versiona**: solo consta el hecho, el momento y quién aceptó.
6. Para el dueño, sin decidir: retención o borrado de los perfiles de institución cuando un administrador se va; efecto de una restauración nativa sobre `billing_profile` (está fuera del respaldo).

Relacionado: [[0136-checkout-unico-en-pagar]] · [[0125-pagoplux-procesador-principal-junto-a-paypal]] · [[0069-secretbox-cifrado-de-datos-de-otros-modulos]] · [[0068-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]] · [[pagoplux-estudio-de-integracion]] · [[estado-actual]] · [[aprendizajes]]
