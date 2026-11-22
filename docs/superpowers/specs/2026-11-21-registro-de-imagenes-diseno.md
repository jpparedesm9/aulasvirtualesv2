# Imagen del backend en un registro (GHCR): diseño

Fecha: 2026-11-21 · Estado: propuesta, pendiente de aprobación · Sigue a la ADR-0096 (despliegue por imágenes y respaldos automáticos)

## 1. Intención

Hoy la imagen del backend se compila **dentro del servidor de producción** (`docker compose build app`) o se copia a mano como
un `.tar`. Ninguna otra máquina puede obtener esa imagen. Eso ata el despliegue a un solo servidor, hace lento cada despliegue
(varios minutos de Maven) y obliga a tener el código fuente y espacio de compilación en producción.

Se quiere que la imagen viva en un **registro** y que el servidor **la descargue**. Es el primer paso del orden acordado el
2026-11-21 para llegar a un clúster y a una instalación simple: sirve aunque nunca haya clúster.

## 2. Objetivos, lo que queda fuera y lo que sería un fracaso

**Objetivos**

1. Publicar la imagen de una etiqueta con **un comando** desde la máquina del operador: `make release TAG=vX.Y.Z`.
2. `deploy.sh <etiqueta>` descarga esa imagen del registro por defecto, en vez de compilar.
3. El servidor comprueba, **antes del punto de no retorno**, que la imagen descargada corresponde al commit de la etiqueta y
   a la arquitectura del servidor.
4. `rollback.sh` descarga la imagen si ya no está en local (hoy se rinde y pide recompilar).
5. Compilar en el servidor y cargar un `.tar` siguen disponibles como salidas de emergencia.

**Fuera de alcance** (pasos posteriores o descartados por ahora)

- GitHub Actions u otra integración continua: la ADR-0096 la dejó «para después» y se respeta.
- Orquestador, varios nodos, Postgres fuera del compose, instalador de primera vez.
- Imágenes para varias arquitecturas, firma de imágenes, fijar la imagen por su resumen (*digest*).
- Partir el jar en capas para que cada versión suba solo unos megas (mejora útil, aparte).
- Imágenes del frontend (corre en Workers de Cloudflare).

**Sería un fracaso aunque funcione**

- Que un fallo del registro (caído, token caducado, imagen ausente) se descubra **después** de cambiar `APP_VERSION`.
- Que no se pueda volver a una versión anterior a este cambio (las desplegadas hasta que esto entre, cuyas imágenes solo
  existen en el servidor).
- Que se pueda desplegar una imagen cuyo contenido no es el de la etiqueta sin que nadie lo note.

## 3. Restricciones

- Sin integración continua: construye y sube una persona.
- El repositorio es `github.com/jpparedesm9/aulasvirtualesv2` (cuenta personal); el registro elegido por el usuario es **GHCR**.
  GHCR no cobra hoy almacenamiento ni tráfico de imágenes de contenedor (página de facturación de GitHub Packages, consultada
  el 2026-11-21; avisan con un mes si cambia).
- El servidor (CT 103) es `x86_64`; la máquina del operador es una Mac con Apple Silicon (`arm64`).
- Los scripts deben seguir siendo portables a bash 3.2 y probarse con el arnés de `infra/bin/test/` (un `docker` falso).
- El `.env` de producción vive fuera del clon (`/opt/aulasvirtuales-env/.env`); ningún secreto entra en archivos versionados.
- `rollback.sh` hace `git checkout -f` de la etiqueta destino y usa **el compose de esa etiqueta**: las etiquetas antiguas
  nombran la imagen `aulasvirtuales/backend:<etiqueta>` y eso no se puede cambiar hacia atrás.

## 4. Enfoques considerados

**A. El registro como transporte; el nombre local no cambia (elegido).** El servidor descarga
`ghcr.io/<cuenta>/<nombre>:<etiqueta>` y la reetiqueta como `aulasvirtuales/backend:<etiqueta>`, el nombre que ya usan el
compose, `rollback.sh` y la limpieza semanal. Es exactamente lo que hoy hace `--image` con un `.tar`. `compose.prod.yml` no
se toca; volver a una versión antigua funciona igual que hoy. Coste: cuando llegue un orquestador, el compose pasará a nombrar
el registro directamente; ese paso reescribe el compose de todos modos.

**B. El compose nombra el registro (`image: ${APP_IMAGE}:${APP_VERSION}`).** Deja el nombre «de clúster» desde ya. Pero
`rollback.sh` usa el compose de la etiqueta destino: al volver a una etiqueta antigua el nombre esperado es otro, y el script
tendría que averiguar el nombre según la etiqueta. Más cambios y más riesgo justo en el camino de vuelta atrás, a cambio de
algo que hoy no se usa.

**C. Integración continua que construye al etiquetar.** Lo más cómodo, pero contradice la decisión vigente. Queda preparado:
el día que exista, sustituye a `make release` sin tocar el servidor.

Elegido **A**: el cambio más pequeño que cumple los objetivos y no toca el camino de vuelta atrás.

## 5. Diseño

### 5.1 Nombre y configuración

- Variable nueva `IMAGE_REGISTRY_REPO` (por ejemplo `ghcr.io/jpparedesm9/aulasvirtualesv2-backend`), sin etiqueta.
  - En el servidor: una línea del `.env` de producción; la lee `deploy-lib.sh` con `env_value`. El compose no la usa.
  - En la máquina del operador: variable de entorno, con valor por defecto en el `Makefile`, que se puede sobrescribir
    (otra instalación, otro registro).
- El nombre local `aulasvirtuales/backend` (`IMAGE_REPO` en `deploy-lib.sh`) no cambia.

### 5.2 Publicar: `infra/bin/release.sh <etiqueta> [--force] [--dry-run]` y `make release TAG=…`

Corre en la máquina del operador. Convierte en comando el procedimiento manual de `docs/deploy.md` §6.5.1. En orden, y cada
paso aborta sin tocar el siguiente:

1. Valida la etiqueta (`valid_tag`), que existan `git` y `docker`, y que `IMAGE_REGISTRY_REPO` tenga valor.
2. `git fetch --tags origin` y comprueba que la etiqueta local y la de `origin` apuntan **al mismo commit**.
3. Si `docker manifest inspect <registro>:<etiqueta>` **responde**, la etiqueta ya está publicada y se niega (no se pisan);
   `--force` lo permite. Si **falla**, sigue adelante: desde fuera no se distingue «no existe» de «sin sesión» o «sin red», y
   en esos dos casos el `push` fallará por sí solo. El riesgo que queda (un fallo pasajero justo ahí y pisar una etiqueta
   publicada) es menor: la imagen nueva sale del mismo commit, comprobado en el paso 2, y el servidor vuelve a comprobarlo.
4. Crea una copia limpia y desechable de la etiqueta (`git worktree add --detach`), que se borra al salir pase lo que pase.
5. Construye para `linux/amd64` desde esa copia, con `--provenance=false --sbom=false` (un manifiesto simple, sin índice con
   atestaciones: lo que cualquier versión de Docker del servidor sabe leer), y con las marcas `org.opencontainers.image.revision=<commit>`,
   `org.opencontainers.image.version=<etiqueta>` y `org.opencontainers.image.source=<URL https del repositorio>` (derivada
   de `origin`; enlaza el paquete con el repositorio en GitHub).
6. Comprueba que la imagen construida es `amd64`.
7. `docker push` e imprime el resumen (*digest*) y el comando de despliegue.

`--dry-run` imprime los pasos sin ejecutar nada.

**Dockerfile del backend:** la etapa de compilación pasa a `FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk AS build`.
El jar no depende de la arquitectura: así Maven corre nativo en la Mac y solo la etapa final es `amd64`, en vez de compilar
todo bajo emulación. En el servidor (`amd64` sobre `amd64`) no cambia nada.

### 5.3 Desplegar: `deploy.sh <etiqueta> [--build | --image <tar>] [--yes] [--dry-run]`

El origen de la imagen pasa a ser uno de tres, excluyentes:

| Modo | Cuándo | Qué hace |
| --- | --- | --- |
| registro (por defecto) | siempre | descarga, comprueba y reetiqueta |
| `--build` | emergencia: registro caído | compila en el servidor, como hoy |
| `--image <tar>` | emergencia: sin red al registro | `docker load`, como hoy |

Cambios en el orden de pasos (el resto queda igual):

- **Comprobación previa (antes del respaldo, antes de tocar nada), solo en modo registro:**
  - si `IMAGE_REGISTRY_REPO` no está en el `.env`: aborta y dice que se defina o se use `--build` / `--image`;
  - `docker manifest inspect <registro>:<etiqueta>`: si falla, aborta y dice que falta `make release TAG=<etiqueta>` o que
    el servidor no ha iniciado sesión en el registro.
- **Paso «obtener la imagen»** (donde hoy está el build, antes del punto de no retorno):
  1. `docker pull <registro>:<etiqueta>`;
  2. comprobación (5.4);
  3. `docker tag <registro>:<etiqueta> aulasvirtuales/backend:<etiqueta>`;
  4. `docker rmi <registro>:<etiqueta>` para no dejar el alias (si falla, solo un aviso). La limpieza semanal sigue
     contando únicamente `aulasvirtuales/backend`.
- **`--image` no deja una imagen mala con el nombre bueno.** `docker load` puede pisar `aulasvirtuales/backend:<etiqueta>`
  antes de que se pueda comprobar nada. Por eso, antes de cargar, se anota el identificador de la imagen local de ese nombre
  (si existe); si la comprobación (5.4) falla, se restaura ese identificador o, si no había, se quita la etiqueta local.
- `--build` y `--image` juntos: error de uso.
- `--dry-run` describe el modo elegido.

Un fallo en cualquiera de estos pasos ocurre antes de escribir `APP_VERSION`: `on_exit` devuelve el árbol a la versión en
marcha, como ya hace hoy con un build fallido.

### 5.4 Comprobación de la imagen (función común en `deploy-lib.sh`)

- **Arquitectura, siempre** (los tres modos): la de la imagen debe coincidir con la del servidor (`uname -m`: `x86_64` →
  `amd64`, `aarch64` → `arm64`). Evita el `exec format error` después del punto de no retorno que hoy documenta §6.5.1.
- **Commit:** la marca `org.opencontainers.image.revision` debe ser el commit de la etiqueta (`git rev-parse <etiqueta>^{commit}`).
  - modo registro: obligatoria; ausente o distinta, aborta;
  - `--image`: si la marca existe y es distinta, aborta; si no existe (imágenes hechas con el procedimiento antiguo), avisa y sigue;
  - `--build`: no se comprueba (se acaba de compilar desde el árbol de la etiqueta).

### 5.5 Volver atrás: `rollback.sh`

Si `aulasvirtuales/backend:<destino>` no está en local:

- con `IMAGE_REGISTRY_REPO` definido: descarga, comprueba (5.4) y reetiqueta, **antes** del `git checkout` y de escribir
  `APP_VERSION`; si la descarga falla, aborta con el mensaje actual más la causa;
- sin la variable: el mensaje de hoy.

Si la imagen está en local no se usa la red, como hoy; pero **también se comprueba** antes de escribir `APP_VERSION`:
arquitectura siempre, y commit solo si la imagen trae la marca (las antiguas no la traen: se aceptan). Es una guarda de solo
lectura que evita descubrir una imagen equivocada después del punto de no retorno. Las versiones anteriores a este cambio siguen volviendo con su imagen
local; si la limpieza semanal ya la borró, la salida es `deploy.sh <etiqueta> --build`.

### 5.6 Credenciales (las crea el usuario; ningún script las crea ni las imprime)

- **Operador:** `docker login ghcr.io` con un token personal con permiso de **escribir** paquetes.
- **Servidor:** `docker login ghcr.io` como root con otro token, solo de **lectura** de paquetes. Queda en
  `/root/.docker/config.json` (modo 600). No entra en el respaldo de secretos: se regenera en un minuto.
- El paquete queda **privado** (valor por defecto en una cuenta personal).
- Al crearlos, confirmar en GitHub qué tipo de token admite el registro de contenedores (hasta donde se sabe, solo los
  «clásicos»).

### 5.7 Transición del servidor actual (una vez)

1. El usuario crea los dos tokens e inicia sesión en su máquina y en el servidor.
2. Se añade `IMAGE_REGISTRY_REPO=…` al `.env` de producción.
3. **Ensayo sin riesgo, antes de depender del registro.** Se publica la versión que esté en marcha
   (`make release TAG=<versión en marcha>`) y, en el servidor, se ejecutan a mano `docker manifest inspect` y `docker pull`
   de esa imagen. No despliega nada y confirma que las dos versiones de Docker se entienden y que los tokens sirven. De paso
   la versión en marcha y, con otro `make release`, la de `.previous` quedan en el registro: `rollback.sh` podrá bajarlas
   cuando la limpieza semanal borre las locales. Con el Dockerfile antiguo esas dos compilaciones van bajo emulación (lentas).
4. **El primer despliegue de la versión que trae este cambio todavía compila en el servidor.** `deploy.sh` se ejecuta desde
   el clon, que en ese momento está en la etiqueta anterior: corre el script antiguo. El registro se usa a partir del
   despliegue siguiente. Lo mismo ocurre tras un `rollback.sh` a una versión anterior a este cambio: el árbol vuelve a tener
   los scripts antiguos y el despliegue siguiente compila otra vez. El runbook lo dice expresamente.

### 5.8 Pruebas (arnés `infra/bin/test/`, sin red ni Docker real)

`docker` falso ampliado con `pull`, `push`, `manifest`, `rmi` y con `image inspect` que devuelve arquitectura y marca de
commit controlables. Escenarios mínimos:

- despliegue por defecto: `manifest` antes del respaldo; `pull`, comprobación y `tag` antes de escribir `APP_VERSION`; ningún `build`;
- sin `IMAGE_REGISTRY_REPO` y sin bandera: aborta sin tocar nada (ni respaldo ni `checkout`);
- imagen ausente en el registro: ídem;
- commit distinto, marca ausente y arquitectura distinta: abortan antes de `APP_VERSION` y el árbol vuelve a la versión en marcha;
- `--build`: compila y no descarga; `--image`: como hoy, más la comprobación de arquitectura; ambas a la vez: error de uso;
- `rollback.sh` con imagen local ausente: descarga y reetiqueta antes del `checkout`; sin la variable: mensaje de hoy;
- `rollback.sh` con imagen local de otra arquitectura: aborta sin escribir `APP_VERSION`; sin marca de commit: sigue;
- `--image` con comprobación fallida: la etiqueta local vuelve a la imagen que tenía, o desaparece si no había;
- `release.sh` (archivo de pruebas nuevo): etiqueta local distinta de `origin` aborta; etiqueta ya publicada aborta salvo
  `--force`; camino feliz en orden construir → comprobar → subir; la copia desechable se borra también si falla.

Los escenarios existentes que hoy esperan un `build` se adaptan (decisión del plan: darles la variable y esperar `pull`, o
pasarles `--build`), sin perder ninguna de sus comprobaciones.

### 5.9 Documentación y memoria

`docs/deploy.md` §6.5 (pasos 2 y 5), §6.5.1 (pasa a «Publicar la imagen»; el `.tar` queda como emergencia) y una subsección
de puesta en marcha del registro; `infra/README.md`; `CONTRIBUTING.md` (publicar antes de desplegar); `infra/.env.example`;
`CHANGELOG.md`; ADR nueva (número libre: en otras ramas ya existen hasta la 0138, así que **0139**) y `memory/`.

## 6. Decisiones tomadas por quien escribe (revisables)

1. Enfoque A (registro como transporte).
2. Sin integración continua; `make release` desde la máquina del operador.
3. Las etiquetas publicadas no se pisan salvo `--force`.
4. La comprobación de commit es obligatoria en modo registro.
5. `--platform=$BUILDPLATFORM` en la etapa de compilación del Dockerfile.
6. El token del servidor no entra en el respaldo de secretos.
7. Nombre propuesto del paquete: `ghcr.io/jpparedesm9/aulasvirtualesv2-backend`.
8. Tras la revisión independiente: `--provenance=false`; fallo de `manifest inspect` al publicar = «no publicada»;
   restaurar la etiqueta local si `--image` falla la comprobación; `rollback.sh` comprueba también la imagen local;
   ensayo manual y publicación de las versiones ya desplegadas en la transición.
9. Se implementa a partir de `origin/main` (el `main` local de esta máquina está 85 commits por detrás; los archivos de
   `infra/bin`, el compose, el Dockerfile y el `Makefile` no cambiaron entre ambos).

## 7. Lo que queda para quien implemente

- Reparto exacto de funciones entre `deploy.sh`, `rollback.sh` y `deploy-lib.sh`, y textos de los mensajes.
- Cómo adaptar los escenarios existentes del arnés.
- Forma de derivar la URL `https` del repositorio a partir de `origin`.
- Si `release.sh` reutiliza `lib/common.sh` (corre fuera del servidor: no debe depender de rutas de producción).

## 8. Enmiendas tras la revisión final (2026-11-21)

La revisión final de la rama (veredicto «fusionar con arreglos») cambió dos puntos del diseño. Lo de arriba se deja como
se escribió; donde choca, mandan estas enmiendas.

### 8.1 La marca de commit que se comprueba es propia del proyecto (enmienda a 5.2 y 5.4)

- **Qué cambia:** la comprobación de commit de 5.4 lee la marca **`cloud.aulasvirtuales.revision`**, no
  `org.opencontainers.image.revision`. `release.sh` (5.2, paso 5) pone `cloud.aulasvirtuales.revision=<commit>` **además**
  de las tres marcas OCI, que se conservan (`image.source` es la que enlaza el paquete con el repositorio en GHCR). El
  procedimiento manual del `.tar` (`docs/deploy.md` §6.5.1) también pone la marca propia con `--label`.
- **Motivo:** la regla `lenient` de 5.4 («sin marca = imagen antigua, se acepta») descansaba en que la imagen base no
  trajera `org.opencontainers.image.revision`. La imagen del backend ya hereda otras marcas OCI de la base
  (`created`, `description`, `title`, `version`); si la base añadiera `revision`, toda imagen hecha con `--build` o con el
  `.tar` heredaría el commit de la base, `rollback.sh` rechazaría esas imágenes locales y `--image` abortaría: las dos
  salidas de emergencia caerían a la vez por una causa ajena al proyecto. Una marca con el prefijo del proyecto solo la
  pone `release.sh` (o el operador, a propósito).
- La etiqueta se resuelve siempre como `refs/tags/<etiqueta>^{commit}` (no `<etiqueta>^{commit}`), en el servidor y en
  `release.sh`, para que una rama u otra referencia del mismo nombre no cambie el commit esperado.

### 8.2 `--image` restaura cualquier etiqueta que `docker load` haya pisado (enmienda a 5.3)

- **Qué cambia:** el punto «`--image` no deja una imagen mala con el nombre bueno» de 5.3 anotaba solo el identificador de
  `aulasvirtuales/backend:<etiqueta>`. Ahora, **antes** de `docker load`, se toma una foto de **todas** las referencias
  locales con su id (`docker images --no-trunc --format '{{.Repository}}:{{.Tag}} {{.ID}}'`). Si la comprobación falla:
  si la referencia cargada estaba en la foto, se le devuelve su id con `docker tag <id> <referencia>`; si no estaba, se
  quita con `docker rmi <referencia>` (un id sin nombre que ya existía no se toca). El error dice qué referencia se
  restauró o se quitó. Es el único mecanismo: sustituye al anterior.
- **Motivo:** el `.tar` lleva incrustado el nombre con el que se guardó. Con un archivo equivocado en una emergencia (p. ej.
  en marcha `v0.0.1`, se despliega `v0.0.2` y el `.tar` es `aulasvirtuales/backend:v0.0.1`), `docker load` pisaba esa
  otra etiqueta y la rama de fallo la borraba, aunque fuera la versión en marcha o el destino de `.previous`.
