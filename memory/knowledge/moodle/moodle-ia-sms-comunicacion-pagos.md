---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, ia, sms, communication, matrix, payment, subsistemas]
---

# Moodle 5.0 - Subsistemas nuevos: IA, SMS, Communication y Pagos

Parte de [[moodle-00-mapa]]. Relacionadas: [[moodle-interoperabilidad-lti-oauth-estandares]], [[moodle-mensajeria-calendario-social]], [[moodle-admin-tools-catalogo]], [[moodle-arquitectura-core]].

> [!info] Patrón común
> Los cuatro subsistemas (`ai/`, `sms/`, `communication/`, `payment/`) siguen el mismo diseño introducido entre 4.0 y 4.5: un **núcleo con API + un tipo de plugin "proveedor/gateway"** que implementa una clase abstracta, configuración en BD (tabla con columna `config` JSON) y consumidores desacoplados. Es una buena plantilla de **puertos y adaptadores**.

## 1. Subsistema de IA (`ai/`)

Estructura real (`ai/`): `classes/` (núcleo), `provider/{openai,azureai,ollama}` (tipo `aiprovider_*`), `placement/{courseassist,editor}` (tipo `aiplacement_*`), `configure_providers.php`, `configure_actions.php`, `usage_report.php`, `policy_acceptance_report.php`.

### 1.1 Conceptos

| Concepto | Clase | Rol |
|---|---|---|
| **Action** | `core_ai\aiactions\base` y concretas | Lo que se pide: `generate_text`, `summarise_text`, `explain_text`, `generate_image` |
| **Response** | `aiactions\responses\response_*` | Resultado tipado: `success`, `errorcode`, `errormessage`, `model_used`, `timecreated` |
| **Provider** | `core_ai\provider` (abstracta) | Implementa acciones: `get_action_list()`, `add_authentication_headers()`, `is_provider_configured()`, `is_request_allowed()` |
| **Placement** | `core_ai\placement` | Dónde aparece la IA en la UI: `aiplacement_courseassist` (resumir/explicar texto en curso), `aiplacement_editor` (generar texto/imagen en el editor TinyMCE) |
| **Model** | `core_ai\aimodel\base` | Modelo concreto: openai `gpt-4o`, `o1`, `dall-e-3`, `gpt-image-1.5`; ollama `llama3.3` |
| **Manager** | `core_ai\manager` | `process_action()`, `get_providers_for_actions()`, `create/update/delete/enable/disable_provider_instance()`, `set_action_state()`, `user_policy_accepted()`, orden de proveedores |
| **Rate limiter** | `core_ai\rate_limiter` | Límites globales y por usuario (cache `ai_ratelimit`) |

Acciones por proveedor/placement:

| | generate_text | summarise_text | explain_text | generate_image |
|---|---|---|---|---|
| `aiprovider_openai` | si | si | si | si |
| `aiprovider_azureai` | si | si | si | si (procesadores `process_*`) |
| `aiprovider_ollama` (local) | si | si | si | no |
| `aiplacement_courseassist` | | si | si | |
| `aiplacement_editor` | si | | | si |

### 1.2 Flujo de `manager::process_action()`

1. Obtiene proveedores **habilitados** que soportan la acción, ordenados por prioridad (`sort_providers_by_order`).
2. Itera: llama al proveedor, **registra el resultado** en `ai_action_register` + tabla específica de la acción (`ai_action_generate_text`, `_summarise_text`, `_explain_text`, `_generate_image`) dentro de una **transacción delegada**.
3. Si uno tiene éxito, retorna; si todos fallan, devuelve el último error; si no hay ninguno: `errorcode -1` "No providers available".

Es decir: **fallback en cadena entre proveedores** con auditoría completa (usuario, contexto, proveedor, modelo, éxito, error, tiempos).

### 1.3 Tablas (`lib/db/install.xml`)

| Tabla | Campos |
|---|---|
| `ai_providers` | `name`, `provider` (clase), `enabled`, `config` (JSON), `actionconfig` (JSON) |
| `ai_action_register` | `actionname`, `actionid`, `success`, `userid`, `contextid`, `provider`, `errorcode`, `errormessage`, `timecreated`, `timecompleted`, `model` |
| `ai_action_generate_text` / `_summarise_text` / `_explain_text` / `_generate_image` | prompt/entrada, texto o imagen generada, tokens |
| `ai_policy_register` | `userid`, `contextid`, `timeaccepted` (aceptación obligatoria de la política de uso de IA) |

### 1.4 Gobernanza (muy relevante)

- **Política de uso**: cada usuario debe aceptar antes de usar IA (`user_policy_accepted`, caché `ai_policy`; informe `policy_acceptance_report.php`).
- Acciones habilitables por proveedor y por **instancia/contexto** (`is_action_enabled`, `set_action_state`).
- Credenciales por proveedor: openai usa `apikey` (+ `orgid`) en cabecera Authorization; azureai exige `apikey` y `endpoint` (header `api-key`); ollama exige solo `endpoint`.
- Informe de uso: `ai/usage_report.php` (con datasource Report Builder, `ai/classes/reportbuilder`).
- Hooks para extender (`ai/classes/hook`), tests con `ai/provider/openai/classes/test`.

> [!tip] Diseño a copiar
> `Action` (qué) separado de `Provider` (quién) y de `Placement` (dónde), con registro de auditoría y política. No hay "chat" libre: son acciones acotadas de producto.

## 2. SMS (`sms/`)

| Pieza | Detalle |
|---|---|
| Núcleo | `core_sms\manager` (`send`, `send_message`, `get_possible_gateways_for_message`, `get_gateway_for_message`, `enable_gateway`, `save_message`), `message`, `message_status`, `status`, `description` |
| Gateway abstracto | `core_sms\gateway`: `send(message): message`, `can_send()`, `get_send_priority()`, `update_message_status(es)`, `truncate_message()` |
| Gateways reales | `smsgateway_aws` (Amazon SNS), `smsgateway_modica` |
| Tablas | `sms_gateways` (`name`, `gateway`, `enabled`, `config`), `sms_messages` (`recipientnumber`, `content`, `component`, `messagetype`, `recipientuserid`, `issensitive`, `gatewayid`, `status`, `timecreated`) |
| Tareas | `sms/classes/task` (reintentos y actualización de estado) |
| Consumidores | factor MFA `admin/tool/mfa/factor/sms`, canal de mensajería `message/output/sms` |

Selección de gateway por prioridad (`get_send_priority`) y `issensitive` para no persistir contenido de OTP.

## 3. Communication API (`communication/`)

Sincroniza **salas de chat externas** con cursos/grupos/actividades.

| Pieza | Detalle |
|---|---|
| API | `core_communication\api::load_by_instance(context, component, instancetype, instanceid)`; `create_and_configure_room`, `update_room`, `delete_room`, `add_members_to_room`, `update_room_membership`, `remove_members_from_room` (con parámetro `$queue` para tarea asíncrona) |
| Proveedores (`communication/provider/`) | `communication_matrix` (Matrix/Synapse), `communication_customlink` (enlace a sala externa) |
| Interfaces | `communication_provider`, `room_chat_provider`, `user_provider`, `room_user_provider`, `form_provider`, `synchronise_provider` |
| Tablas | `communication` (`contextid`, `instanceid`, `component`, `instancetype`, `provider`, `roomname`, `avatarfilename`, `active`, `avatarsynced`), `communication_user` (`commid`, `userid`, `synced`, `deleted`), `communication_customlink` |
| Matrix | `matrix_client.php` (HTTP al homeserver), `matrix_room.php`, `matrix_user_manager.php` (mapea usuarios Moodle a MXID), `matrix_constants.php`; ajustes de servidor y token de aplicación |
| Hooks | `hook_listener.php` reacciona a altas/bajas de matrículas para actualizar membresía de sala |

> [!warning] Experimental
> En 5.0 sigue habilitándose con `enablecommunicationsubsystem`; Matrix exige servidor Synapse propio con `access_token` administrativo. Poca adopción.

## 4. Pagos (`payment/`)

Subsistema introducido en 3.11. Separa **quien vende** (componente "payable") de **quien cobra** (gateway).

| Pieza | Detalle |
|---|---|
| Cuentas | `core_payment\account` (tabla `payment_accounts`: `name`, `idnumber`, `contextid`, `enabled`, `archived`) - una cuenta agrupa gateways |
| Gateways por cuenta | `payment_gateways` (`accountid`, `gateway`, `enabled`, `config` JSON) |
| Pagos | `payments` (`component`, `paymentarea`, `itemid`, `userid`, `amount`, `currency`, `accountid`, `gateway`) |
| Gateway abstracto | `core_payment\gateway`: `get_supported_currencies()`, `add_configuration_to_gateway_form()`, `validate_gateway_form()` |
| Gateways reales | **solo `paygw_paypal`** (`payment/gateway/paypal`, con PayPal Checkout/REST y `paypal_helper.php`) |
| Contrato de vendedor | `\core_payment\local\callback\service_provider`: `get_payable()` (coste + moneda + cuenta), `get_success_url()`, `deliver_order()` |
| Helper | `core_payment\helper`: `get_available_gateways`, `get_rounded_cost`, `save_payment`, `deliver_order`, `get_gateway_surcharge` |
| Consumidor real | `enrol_fee` (matrícula de pago): `enrol/fee/classes/payment/service_provider.php` |
| Legado | `enrol/paypal` (IPN antiguo, `ipn.php`) |

Flujo: usuario pulsa "Pagar" en `enrol_fee` -> modal lista gateways de la cuenta (`gateways_modal_link_params`) -> gateway crea pedido en PayPal vía WS (`paygw_paypal_create_transaction_complete`) -> `helper::save_payment` -> `helper::deliver_order()` llama a `service_provider::deliver_order` -> matricula al usuario.

> [!warning] Importante
> En 5.0 **no hay Stripe** ni otros gateways en el core: solo PayPal (existen plugins comunitarios). No hay modelo de carrito, factura, impuestos, suscripciones ni reembolsos.

## 5. Comparativa

| Subsistema | Abstracción | Config | Auditoría | Fallback |
|---|---|---|---|---|
| IA | `core_ai\provider` | `ai_providers.config` | `ai_action_register` | cadena de proveedores |
| SMS | `core_sms\gateway` | `sms_gateways.config` | `sms_messages.status` | prioridad por mensaje |
| Communication | `communication_provider` | `communication` | `communication_user.synced` | cola de tareas |
| Pagos | `core_payment\gateway` | `payment_gateways.config` | `payments` | selección manual por usuario |

## Lecciones para la nueva plataforma

- **Replicar el patrón puerto/adaptador**: interfaz `AiProvider` (Spring Bean por proveedor, `@ConditionalOnProperty`) con `supports(Action)` y orden configurable; configuración en tabla `ai_providers(config jsonb)` cifrando las claves (Spring `TextEncryptor`/KMS); usar Spring AI como adaptador si se desea.
- **IA como "acciones acotadas"**: `summarise`, `explain`, `generate_text`, `generate_image` más un registro de uso por usuario/curso/modelo/tokens/coste. Añadir desde el inicio: política de aceptación, límites por usuario/curso (Bucket4j/Redis), flag por curso y auditoría; soportar Ollama/vLLM para datos sensibles.
- **Fallback en cadena y transacción de auditoría** de `manager::process_action` es sencillo y sólido; replicar con Resilience4j (circuit breaker) y escribir `ai_action_register` en la misma transacción que el resultado.
- **Pagos**: Moodle quedó corto (solo PayPal, sin carrito). Para una plataforma comercial implementar Stripe (Checkout + webhooks idempotentes) y un modelo `order`/`payment`/`refund`; conservar la idea de `payable` (`component`, `paymentarea`, `itemid`) como interfaz que el catálogo de cursos implementa, y `deliver_order` como evento de dominio (`PaymentCompleted`).
- **SMS** solo si hay MFA/OTP o avisos críticos; delegar en proveedor (Twilio/SNS) detrás de interfaz `SmsGateway` con prioridad y `issensitive` para no guardar OTP.
- **Communication/Matrix**: opcional. Priorizar integración con Teams/Slack/WhatsApp según mercado o chat propio (WebSocket/STOMP en Spring); si se hace, copiar el modelo `room` + `membership` sincronizado por cola y reaccionando a eventos de matrícula.
- **Evitar**: acoplar la UI a un proveedor concreto; guardar secretos en columnas sin cifrar; subsistemas sin modelo de reintento (usar colas: tabla `outbox` + `@Scheduled`/Spring Batch o RabbitMQ).
- **Frontend Next.js**: el "placement" se traduce a componentes React que llaman a `/api/v1/ai/actions/{name}` con contexto (curso/actividad), mostrando consentimiento de política en primer uso.

## Rutas clave en el código

- `ai/classes/manager.php`, `provider.php`, `placement.php`, `rate_limiter.php`, `aiactions/*`, `aimodel/base.php`; `ai/provider/openai|azureai|ollama/classes/`; `ai/placement/courseassist|editor/`
- `sms/classes/manager.php`, `gateway.php`, `message.php`; `sms/gateway/aws/`, `sms/gateway/modica/`
- `communication/classes/api.php`, `processor.php`, `communication_provider.php`; `communication/provider/matrix/classes/`, `communication/provider/customlink/`
- `payment/classes/gateway.php`, `helper.php`, `account.php`, `local/callback/`; `payment/gateway/paypal/classes/`; `enrol/fee/classes/payment/service_provider.php`
- `lib/db/install.xml` (tablas `ai_*`, `sms_*`, `communication*`, `payment_*`, `payments`)
