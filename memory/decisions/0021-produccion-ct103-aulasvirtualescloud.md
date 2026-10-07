---
tipo: adr
estado: aceptada
fecha: 2026-10-07
tags: [decision, infraestructura, produccion, proxmox, cloudflare]
---

# ADR-0021: Producción en un CT dedicado (CT 103 `AulasVirtualesCloud`) y frontend en Cloudflare Workers

## Contexto
El primer plan era alojar el backend en el CT 110 (`Filebaze`), que ya ejecuta nginx en 80/443, Postgres 16 y Redis. El compose de producción de este proyecto (`infra/docker-compose.prod.yml`) lleva su propio Caddy en 80/443 con TLS bajo demanda y Postgres 17: habría colisiones de puertos y de versión, y se mezclarían dos productos en el mismo contenedor.

## Decisión
- El backend, Postgres, MinIO y Caddy viven en un **CT exclusivo**: **CT 103 `AulasVirtualesCloud`** del Proxmox Hetzner (`94.130.223.29`). Ver [[infra-produccion]].
- El **frontend** va a Cloudflare Workers (OpenNext), según [[0018-frontend-bff-cloudflare]]; el Worker habla con el backend en `https://api.aulasvirtuales.cloud`.
- Los hosts de infraestructura (`api.`, `s3.`, `proxmox.`) quedan **excluidos** del wildcard del Worker con rutas sin script.

## Consecuencias
- Sin interferencia con Filebaze ni con otros CT; se puede dimensionar, respaldar y restaurar el CT por separado.
- Disco raíz de solo 20 GB: hay que vigilarlo (imágenes Docker, Postgres, MinIO) o ampliarlo antes de cargar datos reales ([[backlog]]).
- El CT no está en los jobs de vzdump del host: hay que añadirlo si se quiere respaldo ([[infra-produccion]]).
