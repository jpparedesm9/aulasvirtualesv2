# Contribuir a Aulas Virtuales v2

Cada *pull request* y cada *push* a `main` ejecutan la CI de GitHub Actions (`.github/workflows/ci.yml`: backend, frontend, Worker de SCORM y scripts de infra, filtrados por carpeta; detalle en `docs/deploy.md` §6.5.7). Antes de abrir el PR sigue siendo útil `make check`; **no etiquetes** un commit cuya CI no esté en verde.

## Empezar

Solo necesitas Docker y git. `make up` levanta Postgres, backend y frontend con datos de ejemplo
(`infra/README.md`). Para trabajar con recarga en caliente usa el modo híbrido (`make infra` y arrancar backend y frontend
en tu máquina, `backend/README.md` y `frontend/README.md`).

## Flujo

1. Rama desde `main`: `feat/<tema>` para funciones, `fix/<tema>` para correcciones, `docs/<tema>` o `chore/<tema>` en
   los demás casos.
2. Commits pequeños en español con prefijo convencional y, si aplica, módulo: `feat(calendar): …`,
   `fix(infra): …`, `docs(memory): …`, `test(backend): …`, `refactor(frontend): …`.
3. Antes de abrir el *pull request*: **`make check`** (pruebas de backend y frontend, lint, typecheck y build del
   frontend, que incluye el presupuesto de bundle). Si no tienes JDK ni Node, `make test-docker` ejecuta las pruebas
   dentro de contenedores; el `lint`, el `typecheck` y el `build` siguen necesitando Node 24 (`make check`).
4. Fusión a `main`. **Por defecto se trabaja directo a `main`, sin *pull request***, para que la CI corra una sola vez (en `main`);
   un PR se abre solo si se pide. Con una rama de trabajo: `git fetch && git merge origin/main && git push origin HEAD:main`.
   Qué hacer cuando se pide «desplegar»: `memory/knowledge/como-desplegar.md`. Si se usa un PR, `git merge --no-ff feat/<tema>` conserva
   dónde empezó y terminó cada función. La CI corre sola en el *pull request* y en `main` (el resultado agregado es el job «CI en verde»); si una prueba falla en CI y
   pasa sola en tu máquina, no repitas hasta que pase: es una prueba inestable, arréglala (suele ser orden, reloj o
   estado compartido). Las pruebas e2e y la suite móvil (`make e2e-mobile`, Playwright) **no** están en la CI: córrelas
   antes de una versión.
5. Cuando el trabajo cambia lo que el proyecto sabe de sí mismo, actualiza la memoria (`memory/`, Obsidian):
   `context/estado-actual.md`, un ADR en `decisions/` por cada decisión relevante y `knowledge/aprendizajes.md`.

Reglas que no se negocian: el esquema de la base cambia **solo** con Flyway; las tablas con `tenant_id` se tocan
solo vía JPA (RLS); los mensajes de usuario van en los `messages*.properties` / archivos de i18n (es y en); ningún
secreto en el repositorio (`infra/.env.example` solo lleva valores ficticios o vacíos).

## Migraciones: la cabecera `-- compat:`

Desde **V40**, la primera línea de cada migración es exactamente una de estas dos:

```sql
-- compat: additive
-- compat: breaking
```

- `additive`: el backend de la versión anterior (N-1) sigue arrancando y funcionando contra el esquema nuevo
  (columnas o tablas nuevas, índices, constraints que el código viejo no viola).
- `breaking`: un backend N-1 deja de arrancar o falla contra el esquema nuevo (renombrar o borrar columnas,
  endurecer un `NOT NULL`, cambiar tipos, políticas RLS que el código viejo no cumple).

`MigrationHeaderTest` (corre en `make check`) falla si una migración nueva no la lleva. **Sin cabecera cuenta como
`breaking`**, y también una cabecera distinta de las dos válidas. Qué cambia en la práctica:

- `deploy.sh` lista las migraciones pendientes que no sean `additive` y pide confirmación antes de desplegar.
- `rollback.sh` se niega a volver a una versión anterior si la base ya tiene aplicada una migración `breaking` de la
  versión actual y remite a `restore.sh` con el respaldo `pre-deploy-<etiqueta>` (se pierden las escrituras desde ese
  respaldo).
- Una migración `breaking` **sube la `X`** de la etiqueta (ver más abajo) y su runbook en `docs/deploy.md` debe incluir el
  ensayo sobre una copia de la base.

**No se soportan** versiones no enteras (`V41_1__x.sql`, `V41.1__x.sql`) ni migraciones en subcarpetas del directorio de
migraciones: el análisis las trata siempre como `breaking` (fallar cerrado) y `deploy.sh` rechaza las subcarpetas. Mientras
exista una versión no entera, **cada despliegue pedirá confirmación**; usa siempre el siguiente número entero.

Una migración ya aplicada en producción no se edita nunca: se añade otra.

## Etiquetas de versión

Producción se despliega **por etiqueta** (`vX.Y.Z`), nunca por rama:

| Sube | Cuándo |
| --- | --- |
| `X` | hay al menos una migración `breaking` (volver atrás exige `restore.sh`) o un cambio incompatible de la API pública |
| `Y` | funciones nuevas y migraciones `additive` |
| `Z` | correcciones sin cambios de esquema |

```bash
git tag -a v1.4.0 -m "v1.4.0: reuniones, ..."   # etiqueta anotada sobre el commit de main que se despliega
git push origin v1.4.0                          # el servidor hace git fetch --tags (clon con deploy key de solo lectura)
```

**Desde el 2026-11-22 el camino normal es por GitHub Actions:** ejecuta `approve vX.Y.Z [minutos]` en el host (`/usr/local/sbin/av-deploy-ci.sh`), empuja `main`, empuja la etiqueta anotada, y el workflow publica la imagen y despliega (backend y Workers). Detalle en `docs/deploy.md` §6.5.6. Lo que sigue (empujar la etiqueta, `make release` y `deploy.sh` a mano) es el **camino de emergencia**.

Después de subir la etiqueta y **antes de desplegar**, publica la imagen del backend en el registro (desde tu máquina, con sesión iniciada en `ghcr.io`):

```bash
make release TAG=v1.4.0
```

El servidor descarga esa imagen en lugar de compilarla; si no está publicada, `deploy.sh` se detiene antes de tocar nada.

Cada etiqueta lleva su entrada en `CHANGELOG.md`: **una línea por módulo**. Despliegue: backend primero
(`make release TAG=vX.Y.Z` en tu máquina y `infra/bin/deploy.sh vX.Y.Z` en el servidor, `docs/deploy.md` §6.5) y los Workers de Cloudflare después
(`make deploy-workers` desde tu máquina; `WORKERS=media` añade el Worker de vídeo).
