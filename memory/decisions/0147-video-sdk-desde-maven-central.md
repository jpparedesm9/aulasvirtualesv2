---
tipo: adr
estado: aceptada
fecha: 2026-12-02
tags: [decision, video, video-service, sdk, maven-central, build, docker]
---

# ADR-0147: El SDK de vídeo se descarga de Maven Central (0.6.0)

## Contexto
Desde [[0091-video-service-cliente-es-el-sdk-oficial]] el SDK `com.kiwikoders.video:video-sdk` viajaba vendorizado en `backend/libs-repo` (un repositorio Maven `file://` versionado), porque no estaba en ningún registro público y el build de Docker no tiene credenciales. Iba en la 0.3.1. El 2026-12-02 VideoProcessor publicó la **0.6.0 en Maven Central** con licencia Apache-2.0 (ADR-0082 de VideoProcessor).

## Decisión
1. El `pom.xml` declara `video-sdk` **0.6.0** y lo resuelve de Maven Central, sin `<repositories>` ni token.
2. Se borran `backend/libs-repo` y la línea `COPY libs-repo libs-repo` del `Dockerfile`.
3. Sin cambios de código: de 0.3.1 a 0.6.0 el SDK solo añade (API de documentos en 0.4.0, opciones de documentos en 0.5.0, `queue`, presets, `warnings` y reintentos de `429` hasta 60 s en 0.6.0). AV construye el cliente con `maxRetries(0)`, así que los reintentos nuevos no le aplican; no usa `switch` exhaustivo sobre `WebhookEvent`, así que los subtipos de documentos de 0.4.0 no rompen la compilación.

## Verificado (2026-12-02)
- La 0.6.0 se resuelve de `central` (`_remote.repositories`) y su SHA-1 coincide con la publicada en `repo1.maven.org`.
- Compilan el código y las pruebas; 337 pruebas de vídeo y medios en verde (incluidas `VideoSdkVectorsTest`, el flujo de subida y los errores de [[0146-video-service-errores-de-computehub]]).
- La imagen del backend se construye sin `libs-repo` y lleva `/app/lib/video-sdk-0.6.0.jar`.

## Consecuencias
- Actualizar el SDK es cambiar un número en el `pom.xml`.
- El build de Docker necesita salida a Maven Central (como para el resto de dependencias).
- Siguiente paso: generar la clave y el proyecto desde ComputeHub en vez del panel retirado.
