---
tipo: adr
estado: aceptada
fecha: 2026-11-21
tags: [decision, infraestructura, despliegue, docker, registro, ghcr, release]
---

# ADR-0139: La imagen del backend se publica en un registro y el servidor la descarga

## Contexto
Desde [[0096-despliegue-por-imagenes-y-respaldos-automaticos]] el backend se despliega por etiqueta con `infra/bin/deploy.sh`, pero la imagen `aulasvirtuales/backend:<etiqueta>` se **compila en el servidor** (CT 103) con `docker compose build app`, o se construye en la máquina del operador y se copia como `.tar` con `--image`. Compilar en el servidor lo sobrecarga y hace que el despliegue dependa de que Maven y Docker funcionen allí; el `.tar` es un procedimiento manual sin comprobaciones. Además la limpieza semanal conserva solo las tres últimas imágenes locales, así que volver a una versión más antigua obliga a compilar otra vez.

El usuario fijó el 2026-11-04 que no habrá GitHub Actions por ahora. La revisión de despliegue del 2026-11-21 (ver [[estado-actual]]) acordó el orden: (1) imagen en un registro, (2) instalador de primera vez, (3) Postgres fuera del compose, (4) orquestador. Esta decisión es el primer paso. Diseño completo: `docs/superpowers/specs/2026-11-21-registro-de-imagenes-diseno.md`; plan: `docs/superpowers/plans/2026-11-21-registro-de-imagenes.md`.

## Decisión
Enfoque **A: el registro es solo transporte** y el nombre local no cambia.

- `make release TAG=vX.Y.Z` (`infra/bin/release.sh`, en la máquina del operador) construye el backend para `linux/amd64` desde una copia limpia de la etiqueta, con `--provenance=false --sbom=false`, la marca propia `cloud.aulasvirtuales.revision` (el commit; la que comprueba el servidor) y las OCI `org.opencontainers.image.revision`, `.version` y `.source` (para que GHCR enlace el paquete), y lo sube a `IMAGE_REGISTRY_REPO:<etiqueta>` (GHCR, paquete privado). No pisa una etiqueta ya publicada salvo `--force`, y exige que la etiqueta sea el mismo commit en el clon y en `origin`.
- `deploy.sh <etiqueta>` descarga esa imagen, comprueba arquitectura y commit (la marca `cloud.aulasvirtuales.revision` es obligatoria en modo registro) y la reetiqueta como `aulasvirtuales/backend:<etiqueta>`. Todo fallo ocurre antes de escribir `APP_VERSION`. `--build` y `--image <tar>` quedan como salidas de emergencia.
- `rollback.sh` descarga la imagen si ya no está en local y comprueba la local antes del `git checkout` y de activar.
- **La marca de commit que se comprueba es propia del proyecto** (enmienda tras la revisión final, 2026-11-21): con `org.opencontainers.image.revision` la regla «sin marca = imagen antigua, se acepta» descansaba en que la imagen base no la trajera; si la base la añadiera, toda imagen hecha con `--build` o con el `.tar` la heredaría y `rollback.sh` y `--image` rechazarían las dos salidas de emergencia a la vez, por una causa externa.
- `deploy.sh --image` toma una foto de todas las etiquetas locales antes de `docker load` y, si la imagen cargada no sirve, devuelve la etiqueta pisada a su id anterior (o la quita si no existía): el `.tar` equivocado de una emergencia puede traer el nombre de la versión en marcha o de la de `.previous`.
- `backend/Dockerfile`: la etapa de compilación usa `FROM --platform=$BUILDPLATFORM` para que Maven corra nativo en una Mac con Apple Silicon.

### Enfoques descartados
- **B. El compose nombra el registro** (`image: ${APP_IMAGE}:${APP_VERSION}`). `rollback.sh` usa el compose de la etiqueta destino: al volver a una etiqueta antigua el nombre esperado sería otro. Más cambios y más riesgo justo en el camino de vuelta atrás, a cambio de algo que hoy no se usa.
- **C. Integración continua que construye al etiquetar.** Contradice la decisión vigente de no usar GitHub Actions. Queda preparado: el día que exista, sustituye a `make release` sin tocar el servidor.

## Consecuencias
- El servidor ya no compila; el despliegue es más corto y no depende de Maven allí.
- Hace falta un registro y dos tokens de GitHub (escritura en la máquina del operador, solo lectura en el servidor) y `IMAGE_REGISTRY_REPO` en el `.env` de producción. Ningún script crea tokens, ejecuta `docker login` ni imprime credenciales.
- **El primer despliegue de la versión que trae este cambio todavía compila en el servidor**, porque corre el `deploy.sh` de la etiqueta anterior; lo mismo tras un `rollback.sh` a una versión anterior a este cambio. El registro se usa desde el despliegue siguiente. Esa compilación es además **la primera ejecución real del `Dockerfile` nuevo** (`FROM --platform=$BUILDPLATFORM`); si fallara, el `deploy.sh` antiguo aborta en el build, antes del punto de no retorno.
- Cuando llegue un orquestador, el compose pasará a nombrar el registro directamente; ese paso reescribe el compose de todos modos.
- La publicación hay que hacerla a mano antes de cada despliegue; olvidarla se detecta antes de tocar nada (`deploy.sh` comprueba el registro antes del respaldo).

## No verificado

> [!success] Actualización 2026-11-21 (noche)
> La puesta en marcha se hizo: ensayo real de compilación en la Mac, tokens y sesiones en GHCR, `v2.17.0` y `v2.16.0` publicadas y comprobadas, `pull` de prueba en el servidor con el mismo resumen. Los dos primeros puntos de abajo ya no aplican. Primer despliegue: `v2.18.0` el 2026-11-22 02:15 UTC, correcto (compiló todavía en el servidor, como estaba previsto). El primer despliegue que **descarga** del registro será la versión siguiente. Ver [[estado-actual]] y [[infra-produccion]].

- **Nada se ha ejecutado contra GHCR ni contra el servidor.** Todas las pruebas (`deploy_test.sh`, `release_test.sh`) usan un `docker` y un `git` falsos.
- **El ensayo real de compilación no se pudo hacer el 2026-11-21:** el Docker Desktop de la máquina del operador no resolvía imágenes de Docker Hub (`resolve image config for docker.io/docker/dockerfile:1` se quedó colgado; el equipo sí llegaba al registro). `FROM --platform=$BUILDPLATFORM` y las banderas `--provenance=false --sbom=false --load` no han corrido nunca de verdad. Es el primer paso del usuario, antes del primer `make release` real (`docs/deploy.md` §6.5.5); además de `java -version`, el ensayo arranca una vez la imagen `amd64` (`docker run --rm --platform linux/amd64 av-release-ensayo:local`), porque `java -version` no ejercita el jar.
- **El cambio del `Dockerfile` se ejecuta por primera vez de verdad EN EL SERVIDOR**, en el primer despliegue de la versión que trae este cambio (corre el `deploy.sh` antiguo, que compila el `Dockerfile` nuevo). Si esa compilación fallara, aborta antes del punto de no retorno.
- No se ha confirmado qué tipo de token admite GHCR para paquetes (se cree que solo los «clásicos»): lo confirma el usuario al crearlos.
- Que las dos versiones de Docker (la de la máquina del operador y la del CT 103) se entiendan con el manifiesto publicado: lo cubre el ensayo sin riesgo de §6.5.5.
