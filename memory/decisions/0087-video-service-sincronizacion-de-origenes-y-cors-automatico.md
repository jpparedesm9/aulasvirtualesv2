---
tipo: adr
estado: aceptada
fecha: 2026-10-27
tags: [decision, video, media, video-service, cors, dominios]
---

# ADR-0087: Orígenes del proyecto sincronizados desde `tenant_domain` y `PutBucketCors` automático

## Contexto
El embed solo reproduce desde los orígenes permitidos del proyecto, y el bucket R2 necesita CORS para el `PUT` de subida desde cada institución, incluidos los dominios propios recién verificados. Parte de [[0084-proveedor-de-video-propio-video-service]].

## Decisión
- Lista deseada = `https://*.aulasvirtuales.cloud` + dominios propios **verificados**; el dominio base desnudo **no** se lista (es la landing, no una app de institución).
- `OriginsSync` la envía al servicio (`PUT allowedOrigins`, tope 50; el exceso se audita como `videoservice.origins.overflow` y se muestra en la consola) y reescribe el CORS del bucket con `PutBucketCors` **al arrancar** y cuando cambia el conjunto de dominios propios.
- Botón «Sincronizar orígenes ahora» y estado en `/console/settings/video-service`.

## Consecuencias
- `PutBucketCors` **reemplaza la configuración completa** del bucket: cualquier regla manual se pierde en el siguiente arranque (documentado en `docs/deploy.md` §33.1).
- Un dominio propio recién verificado no reproduce hasta la sincronización. Ver [[0008-despliegue-proveedor-video-service]].
