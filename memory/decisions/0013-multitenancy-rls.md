---
tipo: adr
estado: propuesta
fecha: 2026-10-06
tags: [decision, arquitectura, multitenant, postgresql]
---

# ADR-0013: Multi-tenancy por fila con Row Level Security forzada y `@TenantId`

## Contexto
Varias instituciones comparten una sola base de datos y el backend corre en N instancias stateless (servidor único hoy, Cloud Run mañana). Moodle es single-tenant y no ofrece modelo que copiar ([[moodle-arquitectura-core]]). Opciones: esquema por tenant (migraciones × N, pool por esquema), BD por tenant (coste operativo), o columna `tenant_id` compartida.

## Decisión
Columna `tenant_id uuid` en toda tabla de tenant, con `ENABLE` + `FORCE ROW LEVEL SECURITY` y política `tenant_id = app_current_tenant()` (función sobre `current_setting('app.tenant_id')`). La aplicación fija la variable por conexión mediante un `MultiTenantConnectionProvider` de Hibernate y marca las entidades con `@TenantId`, de modo que el filtro se aplica dos veces: en el ORM y en la BD. `TenantContext` (ThreadLocal) + `runAs` con `REQUIRES_NEW` para cambiar de tenant. Tablas globales (`tenant`, `tenant_domain`, `platform_user`, `theme`, `capability`) sin RLS.

## Consecuencias
Un error en una consulta no puede filtrar datos de otra institución (la BD lo impide); migraciones únicas; acceso a tablas de tenant solo vía JPA (un `JdbcClient` directo ve cero filas). Coste: disciplina transaccional y pruebas de aislamiento obligatorias. Detalle en `docs/superpowers/specs/2026-10-06-base-plataforma-multitenant-diseno.md` §3.

Relacionado: [[0002-modelo-datos-postgresql]] · [[0014-resolucion-host-dominios]] · [[decisions/README|ADR]]
