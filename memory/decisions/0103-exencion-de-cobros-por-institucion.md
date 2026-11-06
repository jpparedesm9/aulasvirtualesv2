---
tipo: adr
estado: aceptada
fecha: 2026-11-06
tags: [decision, cobros, exencion, on-premise, portal-superadmin]
---

# ADR-0103: Exención de cobros por institución (todas las funciones sin suscripción)

## Contexto
La plataforma también se desplegará en servidores de algunos clientes (on-premise) y en esos casos no se cobra. Ya existía el interruptor global `app.billing.enforce-plan=false` (ADR-0062), que apaga los límites para toda la instalación, pero no había manera de que el superadministrador eximiera a **una** institución concreta dentro de una instalación que sí cobra al resto (un acuerdo institucional, una prueba larga, una organización aliada).

## Decisión
- Tabla global `billing_exemption (tenant_id PK, note, created_by, created_at)` (V42). El superadministrador la activa o la quita en el portal (Cobros › institución › «Exenta de cobros», con motivo) mediante `PUT /api/platform/billing/tenants/{id}/exemption`; se audita (`billing.exemption.update`).
- `EntitlementService` la consulta antes que nada: una institución exenta recibe `exempt=true`, sin tope de usuarios, IA y venta habilitadas, todos los cupos sin límite, `videoBytesLimit` nulo y comisión 0, **con o sin suscripción** (si la tiene, se muestra su estado y fin). El uso se sigue midiendo (sirve para dimensionar).
- La institución exenta ve en «Plan y uso» una banda «Tu institución tiene todas las funciones activas» y no ve planes, cupones ni paquetes. En la lista del portal lleva la insignia «Exenta».
- Para una instalación entera que no cobra sigue valiendo `APP_BILLING_ENFORCE_PLAN=false` (más `APP_BILLING_ENFORCE_QUOTAS=false`, el valor por defecto): la exención por institución es la versión por inquilino.

## Alternativas descartadas
- Plan «ilimitado» gratuito asignado a mano: ensucia el catálogo y la institución seguiría viendo planes y pagos.
- Bandera en `tenant`: el módulo de cobros debe ser dueño del dato (tablas de dinero globales, fuera del respaldo de la institución, como `billing_plan`).

## Consecuencias
- Un despliegue mixto (SaaS con algunos clientes exentos) no necesita configuración por servidor.
- La comisión al retirar de una institución exenta es 0 % (sus ventas no pagan comisión).
- Pruebas: `PlatformBillingControllerTest.exemptionLiftsEveryLimitWithoutASubscriptionAndIsReversible`, `EntitlementServiceTest.exemptTenantHasEverythingUnlimitedWithoutASubscription`.

Relacionado: [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]] · [[0062-derecho-derivado-tope-de-usuarios-y-puerta-de-ia]]
