---
tipo: adr
estado: propuesta
fecha: 2026-10-06
tags: [decision, moodle, api]
---

# ADR-0007: API REST con OpenAPI, tokens OAuth2/OIDC y errores HTTP semánticos

## Contexto
El web service clásico de Moodle responde 200 incluso en error, filtra `debuginfo`, no pagina de forma uniforme y pierde parámetros sin error; la REST v2 solo tiene 5 operaciones, autentica por cookie y no protege CSRF por sesskey ([[moodle-ejecucion-api-webservices]], [[moodle-ejecucion-rest-v2-openapi]]).

## Decisión
REST+OpenAPI generada, autenticación OAuth2/OIDC (JWT) con scopes, errores 401/403/404/422 con cuerpo estándar (RFC 9457), paginación obligatoria con límites, lotes atómicos, idempotencia en POST críticos y contrato probado con tests de contrato. LTI 1.3 como adaptador de integración (plataforma/herramienta), validado con una herramienta de prueba como la usada en el laboratorio.

## Consecuencias
API predecible para Next.js y apps móviles; coste: diseñar bien recursos en lugar de portar 754 funciones.

Relacionado: [[moodle-requisitos-verificados-y-cobertura]] · [[moodle-sintesis-nueva-plataforma]] · [[decisions/README|ADR]]
