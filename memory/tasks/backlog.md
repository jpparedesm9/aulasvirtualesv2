---
tipo: backlog
actualizado: 2026-10-06
tags: [tarea, backlog]
---

# Backlog

Cada tarea es una nota `tasks/NNNN-titulo.md` con properties `tipo: tarea`, `estado`, `fecha`, `tags`. Ver la vista en [[dashboard.base|Dashboard]].

## Ejecutar el plan de la base backend
- ✅ Tareas 1–14 de `docs/superpowers/plans/2026-10-06-base-plataforma-multitenant.md` (ejecutadas; ver [[estado-actual]]).

## Ideas iniciales
- Definir alcance del MVP ([[objetivos]]).
- ✅ Crear estructura monorepo (backend Spring Boot, frontend Next.js).

- Revisar y aceptar/rechazar ADR 0001–0005 (ver [[moodle-sintesis-nueva-plataforma]]).
- Definir contrato `ActivityType` y bus de eventos ([[moodle-actividad-como-plugin]]).
- ✅ Diseñar DDL de identity/access/catalog/enrollment (identity y access hechos; catalog y enrollment pendientes) a partir de [[moodle-contextos-roles-capabilities]] y [[moodle-matricula-enrol]].
- Convertir las historias de [[moodle-flujos-funcionales-por-rol]] en épicas del MVP.
- Portar los casos dorados verificados a JUnit ([[moodle-validacion-calificaciones-casos-dorados]], [[moodle-validacion-permisos-restricciones-finalizacion]]).
- Montar escenario de carga reproducible (k6/Gatling) con la mezcla de [[moodle-prueba-carga-capacidad]].
- Revisar ADR 0006–0009 y decidir qué trampas de Moodle se copian o se corrigen.
- Integrar `golden/*.json` en la suite JUnit/Vitest ([[moodle-golden-fixtures-guia]]) y decidir el modo por defecto (ADR 0011).
- Fijar presupuesto de bundle y pruebas a11y en CI (ADR 0010).
- Revisión legal de reutilización de ideas/fixtures (ADR 0012).
- Estudios pendientes (ver huecos en [[moodle-requisitos-verificados-y-cobertura]]): carga real de Moodle, plugins de terceros, Moodle 5.1+.

## Antes de desplegar en Cloud Run (hallazgo de la revisión final: resuelto)
- RESUELTO (Task 2 frontend-base): `forward-headers-strategy=none` + `TrustedProxyResolver` (token del BFF / `trusted-hops`) interpretan XFF y Host; histórico: IP de cliente para `RateLimitFilter`/`refresh_token.ip`: `ForwardedHeaderFilter` (strategy `framework`) elimina `X-Forwarded-For` y expone el valor controlable por el cliente en `getRemoteAddr()`. Opciones: `server.forward-headers-strategy=native` + `server.tomcat.remoteip.trusted-proxies` (RemoteIpValve, derecha→izquierda) o capturar la cabecera cruda en un atributo antes de ese filtro; añadir test MockMvc de cadena completa (`spoof1, C` y `spoof2, C` comparten bucket). Hasta entonces, desplegar solo tras Caddy (compose), que reescribe XFF.

## Siguiente fase (tras la base backend)
- Frontend Next.js: shell multi-tenant por host, login, selector de tema con tokens de `GET /api/public/theme`, i18n con next-intl; aplicar CSP ([[0016-temas-tokens]]).
- Dominio: `catalog` (categorías, cursos, secciones) y `enrollment` sobre `scope_node` niveles 40/50 ([[0003-permisos-roles-contextos]]).
- Auth: segundo `AuthMethod` (OIDC) y MFA; `tenant_auth_method` queda sin uso hasta el segundo `AuthMethod`.
- Operación: Redis para `RateLimitFilter` y caches cuando haya >5 instancias; adaptador SMTP/API real para `EmailSender` y envío de correo asíncrono (`@Async`); pin de imágenes Docker.
- Limpieza programada: barrido de assets `PENDING` (> 24 h) y de `refresh_token` expirados.
- Anti-abuso en registro: expiración de dominios `PENDING` (anti-squatting) y verificación de email del admin.

Volver a [[00-index]] · [[estado-actual]]
