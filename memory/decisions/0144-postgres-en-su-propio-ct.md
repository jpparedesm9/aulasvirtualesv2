---
tipo: adr
estado: aceptada
fecha: 2026-11-23
tags: [decision, infraestructura, postgres, proxmox, despliegue, base-de-datos]
---

# ADR-0144: Postgres en su propio CT (CT 117 `av-db`), fuera del servidor del backend

## Contexto
La base de datos de producción corría en un contenedor `postgres:17` dentro del compose del CT 103, junto a Caddy, `app` y `platform-app`. Eso la ata a un solo host: no se puede repartir el backend en varias máquinas, el apagado o la recreación del compose arrastra a la base, y la memoria de la base compite con la de las JVM. El dueño pidió, como acción inmediata, separarla en una máquina exclusiva, sin IP pública y conectada por una red interna del mismo servidor Proxmox. Nadie usaba el sistema, así que se aceptó una interrupción.

## Decisión (2026-11-23, a petición del usuario)
1. **Un CT exclusivo para Postgres:** CT 117 `av-db` (Debian 12, 8 núcleos, 16 GB, 60 GB de disco), PostgreSQL 17 de PGDG instalado en el sistema (no docker), misma collation `en_US.UTF-8`.
2. **Sin IP pública, red interna `vmbr100`** (`10.100.0.0/24`): base `10.100.0.2`, CT 103 `10.100.0.3` (segunda NIC), host `10.100.0.1`. El bridge no tiene puerto físico. El host hace NAT de salida solo para `apt`.
3. **Acceso mínimo:** `pg_hba.conf` solo acepta `10.100.0.3/32` con `scram-sha-256`; el socket local confía en `aulas` (solo dentro del CT).
4. **El compose de producción ya no define `postgres`.** `DB_URL`/`DB_MIGRATION_URL` por defecto apuntan a `${DB_HOST:-10.100.0.2}`. Se eliminaron el contenedor y el volumen `infra_pgdata` del CT 103 tras verificar la copia.
5. **Los scripts de `infra/bin` no cambian de interfaz:** `lib/common.sh` usa `lib/pg-ssh.sh` como `PG_EXEC` si existe `/etc/aulasvirtuales/db-ssh.env`; ejecuta el mismo comando dentro del CT 117 por SSH (llave exclusiva restringida a `from="10.100.0.3"`, huella fijada). Sin ese archivo (desarrollo, CI) se conserva `docker compose exec postgres`. Para los programadores el flujo es el mismo.
6. **Orden de arranque:** el CT 117 `order=1`, el CT 103 `order=2`.

## Consecuencias
- **Qué se verificó antes de borrar lo viejo:** mismas filas (5851 en 128 tablas), 92 políticas RLS, mismas ACL y marca RLS en 129 objetos, Flyway 64, `aulas_app` sin superusuario ni `BYPASSRLS`, y `backup.sh` + `restore-check.sh` correctos por la ruta nueva. Respaldo cifrado `pre-db-ct` a R2 antes del corte.
- **Un detalle de ACL:** `pg_dump` no emite los `REVOKE` contra los privilegios por defecto; hubo que revocar a mano `INSERT/UPDATE/DELETE` de `aulas_app` sobre `flyway_schema_history` (en el origen solo tenía `SELECT`). Si se repite una restauración en un cluster con `ALTER DEFAULT PRIVILEGES`, comparar ACL.
- **La base sigue siendo un punto único de fallo** (un CT, un disco). Lo que se gana es independencia: el backend puede reconstruirse o repartirse sin tocar la base. No hay réplica ni conmutación automática.
- El CT 117 **no está en ningún job de vzdump**; la base se respalda lógicamente cada 6 h a R2 con `backup.sh`. Añadirlo a un job es decisión del dueño del servidor.
- La versión de Postgres pasó de 17.11 a 17.12 (PGDG de Debian 12); es un volcado lógico, sin riesgo de formato. Las actualizaciones menores ahora son `apt-get upgrade` dentro del CT, ya no un cambio de imagen en el compose.
- Trampas de operación vistas: el bridge nuevo nació con `forwarding=0` (sin NAT) y `sshd` tardaba ~25 s por `pam_systemd` en un LXC sin privilegios; ambas corregidas y documentadas en [[aprendizajes]].

## Enfoques descartados
- **Dejar Postgres en docker dentro del CT 117:** añade una capa sin beneficio en un contenedor dedicado.
- **Exponer la base por una IP pública con firewall:** innecesario; la red interna basta y reduce la superficie.
- **Bajar `PG_EXEC` a `psql -h` desde el CT 103:** habría exigido cambiar la restauración (el volcado descifrado debe quedar en el host de la base para `pg_restore -j`); ejecutar dentro del CT 117 conserva todo igual.

Detalle operativo: `docs/deploy.md` §6.13. Siguiente paso posible (sin hacer): varias VMs de backend contra esta base, ver [[0141-despliegue-con-github-actions]] y el límite por instancia del `RateLimitFilter`.
