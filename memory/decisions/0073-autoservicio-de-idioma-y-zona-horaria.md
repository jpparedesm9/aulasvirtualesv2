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

## Ajustes tras la revisión independiente (2026-10-15, mismo día)
- **UTC elegido ≠ UTC sin fijar:** la columna es `NOT NULL DEFAULT 'UTC'`, así que no se distinguían sin migración. Elegir «UTC» a propósito se guarda como `Etc/UTC` (misma zona, ya fijada); en blanco sigue siendo `UTC`. `/profile` deja el campo vacío cuando la zona es `UTC`, para que guardar sin tocarla no la fije sin querer. El aviso del calendario (`timezone === 'UTC'`) desaparece para quien eligió.
- **Idioma habilitado por la institución:** `UserAccountService.update` (las dos rutas) rechaza con 422 un idioma que no esté en `supportedLocales` (vía `SecurityPolicies.supportedLocales()`).
- **Errores en su campo:** zona no IANA e idioma no habilitado responden `errors: [{ field, message }]`; el formulario los pinta bajo el campo.
- **Hidratación:** las sugerencias IANA (`TimezoneField`, compartido por los dos formularios) se pintan solo tras hidratar; la lista de Node y la del navegador no coinciden. La lista con respaldo pasa a `lib/i18n/timezone.ts`.
- **Cookie de idioma:** solo se toca si cambió el idioma del perfil; comparar con el de la interfaz devolvía al idioma del perfil a quien solo cambió la zona.
- Pruebas añadidas: cuenta de plataforma ⇒ 403; render de servidor sin sugerencias.

## Consecuencias
- Sin migración ni cambio de esquema: usa `app_user.locale` y `app_user.timezone`. Despliegue = backend y Workers, en ese orden (el formulario nuevo da 404 contra un backend viejo).
- Quien ya tenía `UTC` guardado a propósito antes de este cambio (indistinguible) sigue viendo el aviso hasta que vuelva a elegir.
- Crear un usuario (`create`, alta pública de membresía) no valida el idioma contra la institución; solo `update`.
- Pendientes en [[backlog]]; estado en [[estado-actual]]; aprendizaje en [[aprendizajes]].
