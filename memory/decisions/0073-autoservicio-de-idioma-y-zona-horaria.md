---
tipo: adr
estado: aceptada
fecha: 2026-10-15
tags: [decision, perfil, zona-horaria, idioma, calendario, backend, frontend]
---

# ADR-0073 — Autoservicio de idioma y zona horaria: `PATCH /api/tenant/me/preferences`

## Contexto
Con [[0072-calendario-de-eventos-fase-1]] todas las fechas de la plataforma pasaron a pintarse en la zona del perfil (o en UTC si no hay). Solo `PATCH /api/tenant/users/{id}`, que exige `users:manage`, podía cambiar esa zona: alumnos y docentes veían las horas en la zona que les fijara un administrador o en UTC, sin poder corregirla, y el aviso «Fija tu zona horaria» del calendario se ocultaba a quien no tenía `users:manage` porque llevaba a un perfil de solo lectura (I1 mínimo de la revisión final). El backlog lo dejó como decisión pendiente del usuario; el 2026-10-15 el usuario pidió continuar con ese siguiente paso.

## Decisión
- **Ruta propia, no relajar la de administración:** `PATCH /api/tenant/me/preferences { locale?, timezone? }` en el módulo `identity`, solo para principales `USER` (otro tipo ⇒ 403), sin capability. Reutiliza `UserAccounts.update` con nombre y estado nulos, así que hereda las mismas reglas: campo omitido ⇒ sin cambio, zona en blanco ⇒ `UTC`, zona no IANA (`ZoneId.getAvailableZoneIds()`) ⇒ 422 `VALIDATION`, idioma fuera de `es|en` ⇒ 422. Responde `{ locale, timezone }` con la zona normalizada igual que `/api/auth/me`. Campos ajenos (`displayName`, `status`) se ignoran.
- **El nombre sigue siendo del administrador.** No se abre el nombre visible al autoservicio: es dato institucional (listas, certificados, foro) y no se pidió.
- **`/profile`:** quien no tiene `users:manage` ve el bloque «Idioma y zona horaria» (`PreferencesForm`, cargado aparte como los demás formularios) con sugerencias IANA (`<datalist>` de `Intl.supportedValuesOf('timeZone')`) y el botón «Usar la de este dispositivo». El administrador conserva su formulario completo. Cambiar el idioma sigue actualizando la cookie de la interfaz por `/bff/locale`.
- **Aviso de UTC para todos:** se retiró la prop `canEditProfile` de `CalendarTab`, `CalendarView`, `CourseView` y sus páginas; el aviso con enlace al perfil sale a cualquier usuario cuya zona sea `UTC`.

## Consecuencias
- Sin migración ni cambio de esquema: usa `app_user.locale` y `app_user.timezone`. Despliegue = backend y Workers, en ese orden (el formulario nuevo da 404 contra un backend viejo).
- El idioma no se valida contra los idiomas habilitados por la institución (tampoco lo hace la ruta de administración); el selector solo ofrece los habilitados.
- `isValidZone` del frontend admite offsets y alias que el backend rechaza: ese caso se ve como error general del formulario (422 sin campo), no en el campo.
- Pendientes en [[backlog]]; estado en [[estado-actual]]; aprendizaje en [[aprendizajes]].
