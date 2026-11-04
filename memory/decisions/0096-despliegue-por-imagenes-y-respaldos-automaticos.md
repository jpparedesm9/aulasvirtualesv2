---
tipo: adr
estado: aceptada
fecha: 2026-11-04
tags: [decision, infraestructura, despliegue, docker, respaldos, desarrollo, operacion, minio]
---

# ADR-0096: Docker para programadores, despliegue por `git` sin MinIO y respaldos automáticos fuera del servidor

## Contexto
Un programador nuevo necesita JDK 21, Node 24, pnpm y Docker, tres terminales y sin datos de ejemplo para ver la plataforma; el compose de desarrollo solo levanta Postgres y MinIO. El backend se despliega subiendo el código fuente por `tar | ssh` al CT 103 ([[0021-produccion-ct103-aulasvirtualescloud]]) y compilándolo allí; los Workers, desde la Mac del operador. No hay imagen anterior a la que volver ni respaldo programado: el único `pg_dump` es manual, previo a cada migración y vive en el mismo disco de 20 GB que la base. El CT no está en los `vzdump` del host y `SETTINGS_MASTER_KEY` no tiene copia fuera del servidor. El `tar` causó dos incidentes (2026-10-12, 2026-11-04) por archivos retirados que seguían en el servidor.

El usuario fijó dos límites el 2026-11-04: **sin GitHub Actions por ahora** (el eje es que cualquier programador clone, levante con Docker, pruebe y suba; otros hacen `pull`) y **sin MinIO en ningún entorno** (el almacenamiento es siempre S3 externo; producción usa R2 desde el 2026-10-07 y los tests de integración ya no lo necesitan). Diagnóstico completo e inventario de MinIO en `docs/superpowers/specs/2026-11-04-despliegue-docker-y-respaldos-diseno.md` §2 y §4.5.

## Decisión (aceptada el 2026-11-04 con las opciones recomendadas de la spec §9; plan `docs/superpowers/plans/2026-11-04-docker-dev-despliegue-y-respaldos.md`)
1. **Probar es un comando.** `compose.dev.yml` con dos perfiles: «completo» (Postgres + backend + frontend construidos con los Dockerfiles; sin JDK ni Node en la máquina) e «híbrido» (solo Postgres; código local con recarga). `make seed` crea la institución `demo` por API. `make check` (suites, lint, typecheck, presupuesto de bundle) es la puerta antes de un *pull request*; sin CI la disciplina es humana.
2. **Almacenamiento siempre S3 externo; MinIO desaparece** de compose, Caddyfile, `.env.example`, perfil `dev`, E2E, READMEs y comentarios. Sin credenciales la plataforma arranca «sin almacenamiento configurado»; quien necesite archivos usa un bucket R2 de desarrollo con credenciales repartidas fuera del repositorio. `docker-compose.prod.yml` (servidor único con MinIO) se retira: la única topología es Cloudflare + CT.
3. **`git` es el canal; el servidor es un «puller».** Clon con deploy key de solo lectura en el CT; `deploy.sh <etiqueta>` hace `git checkout -f`, respaldo previo, aviso de migraciones `breaking` (cabecera `-- compat:` obligatoria desde V40, validada por `MigrationHeaderTest`), construye la imagen **en el servidor** (deuda aceptada al dejar la CI para después) y la etiqueta, arranca una réplica para migrar, espera salud y hace el humo. `rollback.sh` vuelve a la imagen local anterior y se niega si hubo una migración `breaking`. El despliegue lo dispara una persona por SSH; los Workers, `make deploy-workers` desde su máquina.
4. **Respaldos automáticos, cifrados y fuera:** `pg_dump -Fc` cada 6 h desde un contenedor `db-backup` **como `aulas`** (superusuario del contenedor: con RLS forzada un rol sin `BYPASSRLS` no puede volcar), cifrado con `age` (clave privada solo en el gestor de contraseñas) y subido a un bucket R2 `aulasvirtuales-backups` con token limitado, Bucket Lock y ciclo de vida; `vzdump` semanal del CT al Storage Box como segunda copia; secretos (`.env`, deploy key, `Caddyfile.api`) cifrados junto al dump.
5. **Restauración probada:** `restore-check.sh` semanal sobre una base temporal y restauración completa trimestral con cronómetro (RTO medido). Objetivos: RPO 6 h, RTO < 1 h.
6. **Avisos:** latidos de respaldo y comprobación externa de `api.`, `testing.` y `admin.`; rotación de logs de Docker; alerta de disco.

## Consecuencias
- Piezas nuevas: `Makefile`, `compose.dev.yml`, `compose.prod.yml`, scripts de `infra/bin/`, `seed.sh`, `infra/README.md`, `CONTRIBUTING.md`. Desaparecen MinIO, el compose de servidor único, el `tar`, el bucle `pgrep` y el `pg_dump` de memoria.
- Se **acepta** compilar en el servidor hasta que exista CI (entonces `deploy.sh` cambia `build` por `pull`); exige ampliar el disco del CT 103.
- Acciones previas del usuario: copiar `SETTINGS_MASTER_KEY` y la clave `age` al gestor de contraseñas, ampliar el disco, añadir el CT al `vzdump`, crear el bucket R2 de desarrollo con su CORS.
- Las tres pruebas E2E que suben archivos (`material-flows`, `material-video-s3`, subida de imagen de `site-home`) se saltan sin `E2E_STORAGE_ORIGINS` y corren contra el bucket de desarrollo cuando está.
- **La eliminación de MinIO ya está hecha en la rama `claude/docker-deployment-planning-65aa72` (2026-11-04, sin commitear):** compose dev solo con Postgres, `docker-compose.prod.yml` + `infra/caddy/Caddyfile` + `infra/caddy/Dockerfile` retirados, perfil `dev` sin bloque `storage`, `.env.example` con `S3_*` vacías, E2E con `hasStorage`, READMEs y `docs/deploy.md` §0.5 y §1 reescritos. El resto está planificado y sin implementar.
- Los runbooks por módulo de `docs/deploy.md` dejan de repetir el procedimiento genérico; §0–§6 se reescriben. Specs y planes anteriores que nombran MinIO no se reescriben (históricos).
- El plan desvía tres detalles de la spec: `pg_dump` por `docker compose exec` en vez de un contenedor `db-backup`, cabecera `-- compat:` obligatoria solo desde V40 (ausente = `breaking`) y `name: infra` fijado en el compose de producción.
- Seguimientos: CI/CD, archivo continuo de WAL, staging, recarga en caliente dentro de Docker, ShedLock, métricas. Decisiones abiertas en la spec §9.
- Estado en [[estado-actual]]. Sigue a [[0021-produccion-ct103-aulasvirtualescloud]] y [[0017-almacenamiento-s3]]; se apoya en [[0024-respaldo-nativo-institucion]] (los respaldos por institución no sustituyen al de la plataforma).
