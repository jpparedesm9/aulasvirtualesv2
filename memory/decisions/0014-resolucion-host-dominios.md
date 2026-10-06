---
tipo: adr
estado: propuesta
fecha: 2026-10-06
tags: [decision, arquitectura, multitenant, dns, tls]
---

# ADR-0014: Tenant por `Host`, slug obligatorio, dominio propio verificado por TXT y TLS bajo demanda

## Contexto
Cada institución entra por `slug.aulasvirtuales.cloud` o por su propio dominio. El backend no guarda estado en disco y debe funcionar detrás de Caddy (servidor único) o de un balanceador/Cloudflare (Cloud Run).

## Decisión
- El `Host` normalizado (minúsculas, sin puerto) resuelve el tenant contra `tenant_domain` (caché 60 s). Hosts de plataforma (`aulasvirtuales.cloud`, `www`) → contexto PLATFORM.
- El **slug siempre es obligatorio** en el registro: identificador interno y acceso de respaldo verificado automáticamente. El dominio propio es opcional y nace `PENDING`.
- Verificación de dominio propio por registro `TXT _aulasvirtuales-verify.<dominio>` = `av-verify=<token>`; solo dominios `VERIFIED` resuelven tenant y pueden ser primarios.
- TLS: wildcard por DNS-01 para `*.aulasvirtuales.cloud`; dominios propios con certificado bajo demanda, autorizado por `GET /internal/tls/allow?domain=` (200 solo para base/verificados). El mismo endpoint sirve a Cloudflare for SaaS o Certificate Manager.

## Consecuencias
Registro autoservicio sin intervención manual; la institución nunca pierde acceso aunque su DNS falle; nada de certificados en disco del backend. Coste: dependencia de DNS para verificar; el índice único de `hostname` evita robos de dominio entre tenants.

Relacionado: [[0013-multitenancy-rls]] · [[0007-api-rest-contrato]] · [[decisions/README|ADR]]
