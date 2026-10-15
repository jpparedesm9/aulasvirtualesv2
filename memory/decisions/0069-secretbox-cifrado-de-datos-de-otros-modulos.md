---
tipo: adr
estado: aceptada
fecha: 2026-10-14
tags: [decision, cobros, retiros, cifrado]
---

# ADR-0069 — `SecretBox`: cifrado de datos de otros módulos

## Contexto
La primitiva de cifrado de los ajustes de plataforma (`SettingsCipher`, AES-256-GCM con `SETTINGS_MASTER_KEY`) era interna del módulo `settings`, y Spring Modulith prohíbe usarla desde otro. Los retiros ([[0068-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]]) necesitan cifrar datos bancarios por solicitud. Además, el débito de un retiro debía contar como disponible de inmediato (ver [[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]]).

## Decisión
- Se publica `settings.SecretBox` (`available()`, `seal(context, bytes)`, `open(context, blob)`), con implementación `SecretBoxImpl` sobre el mismo `SettingsCipher` y la misma clave: no hay criptografía nueva.
- El AAD lleva el prefijo `secretbox:` para que un blob de otro módulo no se confunda con un ajuste. El módulo que sella aporta el contexto: `withdrawal` usa institución **y** retiro, así un cifrado no se puede trasplantar a otra fila ni a otra institución.
- Quien usa `SecretBox` comprueba `available()` antes de sellar y traduce «sin clave» a un error de dominio (`WITHDRAWAL_UNAVAILABLE`, 503), porque `seal()` sin clave lanza `IllegalStateException`.
- Los débitos de retiro (`WITHDRAWAL`, `COMMISSION`) y la devolución de una solicitud llevan `available_at` en la época (1970): así cuentan como disponibles para cualquier transacción concurrente, sea cual sea su `now()`.

## Alternativas descartadas
- Copiar `SettingsCipher` en `withdrawal` (dos implementaciones de criptografía que mantener).
- Otra clave maestra para retiros (más operación; la clave de ajustes ya es obligatoria en la aplicación).
- Exponer `SettingsCipher` directamente (sin separar el espacio de AAD).

## Consecuencias
- Rotar o cambiar `SETTINGS_MASTER_KEY` deja ilegibles los destinos ya guardados; no hay rotación de claves. Un cambio de clave exige antes resolver o pagar las solicitudes con datos cifrados.
- Cualquier módulo futuro que cifre datos usa `SecretBox` con su propio contexto; la clave sigue siendo única.

Relacionado: [[0068-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]] · [[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]] · [[0061-paypal-subscriptions-y-webhook]]
