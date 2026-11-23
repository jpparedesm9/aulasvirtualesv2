# infra/bin: respaldos y restauración

Scripts de operación del servidor de producción (Proxmox CT con Docker). Todo es bash
portable; las pruebas se ejecutan sin instalar nada con `bash infra/bin/test/in-docker.sh`.

Aquí van los respaldos y la restauración. El despliegue por etiqueta (`deploy.sh`, `rollback.sh`) está en `infra/README.md` y en `docs/deploy.md` §6.5.

| Script | Para qué |
| --- | --- |
| `backup.sh <etiqueta>` | Volcado de la base `aulas`, cifrado con age, manifest y secretos; sube a R2 y rota lo local. |
| `restore.sh <ruta-o-nombre> [--yes-database aulas]` | Restaura un dump como `aulas` (la anterior queda como `aulas_old_<fecha>`). |
| `restore-check.sh [ruta-o-nombre]` | Prueba semanal: restaura el último dump en una base desechable y la compara con producción. |
| `status.sh` | Estado del servidor; sale con 1 y avisa a Healthchecks si el disco supera el 75 % o el último respaldo tiene más de 8 h. |
| `install-cron.sh` | Instala las tareas programadas en `/etc/cron.d/aulasvirtuales`. |

## Modelo de claves (léelo antes de configurar)

- **Clave del usuario** (`AGE_RECIPIENT`): la mitad privada se guarda **solo en el gestor de
  contraseñas**. Nunca va al servidor. Con ella se descifra todo, incluida la restauración real.
- **Clave de verificación** (`AGE_RECIPIENT_CHECK`, opcional pero necesaria para que cron
  verifique los respaldos): la mitad privada vive en el servidor, en
  `/etc/aulasvirtuales/age-check.key` (modo 600), y solo la usa `restore-check.sh`. El **dump**
  se cifra a las dos claves; los **secretos** (`secrets-<fecha>.tar.age`, que contienen el `.env`
  con `SETTINGS_MASTER_KEY`) se cifran **solo a la clave del usuario**. Un atacante que robe el
  servidor puede leer los dumps, no los secretos. Es un compromiso asumido: quien controle el
  servidor ya tiene acceso a la base y al token de R2, así que la confidencialidad frente a un
  servidor comprometido nunca la dio el cifrado. Lo que sí garantiza la clave del usuario es que
  las copias de los secretos que hay en el bucket no se puedan descifrar con nada que esté en el
  servidor, y que la restauración real no dependa de él.
- `SETTINGS_MASTER_KEY` y la clave privada del usuario existen **solo en el gestor de
  contraseñas** (más el `.env` del servidor, en el caso de la primera). Sin ellas un respaldo de
  la base no sirve para recuperar los ajustes cifrados: guárdalas allí antes de depender de esto.

## Puesta en marcha (una vez, como root en el servidor)

1. Instala las herramientas:

   ```bash
   apt install age rclone
   ```

2. Genera la clave de verificación en el servidor y guarda su parte pública:

   ```bash
   install -d -m 700 /etc/aulasvirtuales
   age-keygen -o /etc/aulasvirtuales/age-check.key
   chmod 600 /etc/aulasvirtuales/age-check.key
   age-keygen -y /etc/aulasvirtuales/age-check.key   # imprime age1...: va en AGE_RECIPIENT_CHECK
   ```

3. Genera **en tu máquina** (no en el servidor) la clave del usuario con `age-keygen -o clave.txt`,
   guarda el archivo completo en el gestor de contraseñas y copia solo la línea `age1...` pública
   a `AGE_RECIPIENT`. Borra `clave.txt` de disco.

4. Configura el remoto de rclone llamado `r2` (Cloudflare R2, S3 compatible):

   ```bash
   rclone config        # nuevo remoto «r2», tipo s3, proveedor Cloudflare, endpoint de la cuenta
   rclone lsd r2:       # comprueba que lista el bucket
   ```

5. Crea `/etc/default/aulasvirtuales-backup` (`chmod 600`, propietario root). Las tareas lo
   cargan con `set -a`, así que basta con `VARIABLE=valor`:

   ```bash
   AGE_RECIPIENT=age1...                 # clave pública del usuario
   AGE_RECIPIENT_CHECK=age1...           # clave pública de verificación (paso 2)
   BACKUP_REMOTE=r2:aulasvirtuales-backups
   SECRETS_FILES="/opt/aulasvirtuales-env/.env /opt/aulasvirtuales-env/deploy_key"
   KEEP_LOCAL=1                          # respaldos normales en local
   # KEEP_PREDEPLOY=3                    # pre-deploy-* en local (defecto 3)
   # BACKUP_LOCK_WAIT=3600               # espera a otro respaldo en curso (candado /run/lock/aulasvirtuales-backup.lock)
   HC_BACKUP_URL=https://hc-ping.com/<uuid-respaldo>
   HC_RESTORECHECK_URL=https://hc-ping.com/<uuid-restore-check>
   HC_STATUS_URL=https://hc-ping.com/<uuid-status>
   ```

   Cada ruta de `SECRETS_FILES` debe existir (`backup.sh` falla si falta una): el directorio
   `/opt/aulasvirtuales-env`, el `.env` y la `deploy_key` se crean en `docs/deploy.md` §6.12,
   pasos 1 y 2, **antes** de este paso. No pongas `COMPOSE_FILE` ni `ENV_FILE` aquí: los valores
   por defecto son los definitivos y `deploy.sh` carga este mismo archivo.

   Define `AGE_RECIPIENT_CHECK` **antes del primer respaldo**: un dump hecho sin ella no lo puede
   descifrar `restore-check.sh`.

6. Primer respaldo a mano, y comprobación en el bucket:

   ```bash
   set -a; . /etc/default/aulasvirtuales-backup; set +a
   /opt/aulasvirtuales/infra/bin/backup.sh manual
   rclone ls r2:aulasvirtuales-backups     # <fecha>-manual.dump.age, .manifest.json y secrets-<fecha>.tar.age
   ```

   Descarga el dump a tu máquina y comprueba que lo descifras con la clave del usuario, y haz lo
   propio con `restore-check.sh`:

   ```bash
   AGE_IDENTITY_FILE=/etc/aulasvirtuales/age-check.key /opt/aulasvirtuales/infra/bin/restore-check.sh
   ```

7. Instala las tareas programadas y revisa el resultado:

   ```bash
   /opt/aulasvirtuales/infra/bin/install-cron.sh
   cat /etc/cron.d/aulasvirtuales
   ```

   | Tarea | Cuándo |
   | --- | --- |
   | `backup.sh scheduled` | cada 6 h, minuto 17 |
   | `restore-check.sh` (con `AGE_IDENTITY_FILE=/etc/aulasvirtuales/age-check.key`) | domingos 03:30 |
   | `status.sh` | todos los días 07:00 |
   | `docker image prune` + borrado de imágenes `aulasvirtuales/backend` salvo las 3 últimas | domingos 04:15 |

   `install-cron.sh` es idempotente: ejecútalo de nuevo tras mover el repositorio o cambiar
   rutas. La salida de las tareas va a `/var/log/aulasvirtuales-backup.log` (rota ese archivo con
   logrotate si crece).

8. Crea en el panel de R2 las **reglas de ciclo de vida** del bucket `aulasvirtuales-backups`
   (Settings → Object lifecycle rules). El servidor **no borra nada remoto**: estas reglas son
   *toda* la retención remota. Las reglas de R2 solo saben de **antigüedad** y, opcionalmente, de
   **prefijo** del nombre; los objetos se llaman `<fecha>-<etiqueta>.dump.age`,
   `<fecha>-<etiqueta>.manifest.json` y `secrets-<fecha>.tar.age`, así que bastan dos reglas:

   | Prefijo | Qué cubre | Borrar a los |
   | --- | --- | --- |
   | `20` | dumps, manifests y `pre-deploy-*` (todos empiezan por la fecha `20AAMMDD…`) | **N días, con N ≥ 35** (p. ej. 60) |
   | `secrets-` | `secrets-<fecha>.tar.age` | 180 días |

   - **N no puede ser menor que el Bucket Lock (35 días):** una regla más corta no borra nada
     (el objeto sigue bloqueado) y el bucket crece sin que nadie lo note.
   - **No crees una regla sin prefijo** que borre «todo a los N días»: alcanzaría también a los
     secretos (que deben durar más que los dumps).
   - **Los 14 diarios + 8 semanales + 6 mensuales del diseño son un objetivo, no algo
     implementado:** una regla por antigüedad no puede conservar «uno por semana» y los
     `pre-deploy-*` no se pueden tratar aparte (la etiqueta va tras la fecha, no es prefijo). Una
     retención por tipo exigiría prefijos por directorio (`scheduled/`, `pre-deploy/`,
     `secrets/`): queda como mejora pendiente; hoy `restore.sh` rechaza nombres remotos con `/`.

9. Crea en Healthchecks.io un chequeo por URL con periodo coherente: respaldo (6 h + margen),
   restore-check (7 días + margen) y status (1 día + margen).

## Restaurar

```bash
# Desde un archivo local (ruta completa) o por nombre en el remoto (con BACKUP_REMOTE cargada:
#   set -a; . /etc/default/aulasvirtuales-backup; set +a); la identidad (clave privada) llega por stdin:
STOP_SERVICES=1 /opt/aulasvirtuales/infra/bin/restore.sh <fecha>-manual.dump.age --yes-database aulas
# Se pega la clave privada del usuario (o AGE_IDENTITY_FILE=ruta) y se termina con Ctrl-D.
```

El script restaura primero en `aulas_restoring`; solo si sale bien cambia los nombres. Al terminar
imprime `app_version` y `flyway_version`: arranca esa etiqueta de la aplicación.

### Si una restauración se interrumpe a mitad del cambio de nombres

El script intenta dejar todo como estaba (reabre conexiones y, si hace falta, devuelve el nombre
`aulas`). Si lo mataron con `kill -9` o se cayó el servidor, revisa a mano (con `app` y
`platform-app` parados):

```bash
# producción: la base vive en el CT 117 (docs/deploy.md §6.13); desde el CT 103 `lib/pg-ssh.sh` ejecuta el comando allí
/opt/aulasvirtuales/infra/bin/lib/pg-ssh.sh psql -U aulas -d postgres -c \
  "SELECT datname, datallowconn FROM pg_database WHERE datname LIKE 'aulas%'"
```

- **Una base `aulas*` con `datallowconn = f`**: vuelve a permitir conexiones.

  ```sql
  ALTER DATABASE aulas WITH ALLOW_CONNECTIONS true;
  -- y lo mismo con la aulas_old_<fecha> que figure con f:
  ALTER DATABASE aulas_old_20261104 WITH ALLOW_CONNECTIONS true;
  ```

- **No existe `aulas`** pero sí `aulas_old_<fecha>` (y quizá `aulas_restoring`): la anterior sigue
  intacta; devuélvele el nombre y reabre conexiones.

  ```sql
  ALTER DATABASE aulas_old_20261104 RENAME TO aulas;
  ALTER DATABASE aulas WITH ALLOW_CONNECTIONS true;
  ```

- **Existe `aulas_restoring` y `aulas` es la base antigua**: es la copia restaurada completa
  (horas de trabajo). Para terminar el cambio:

  ```sql
  ALTER DATABASE aulas RENAME TO aulas_old_manual;
  ALTER DATABASE aulas_restoring RENAME TO aulas;
  ```

- **Sobran `aulas_old_*`**: son copias de seguridad de restauraciones anteriores. Cuando la
  restauración esté comprobada, bórralas tú con `DROP DATABASE aulas_old_<fecha>;` (los scripts no
  borran nada por ti). `aulas_restoring` o `aulas_restorecheck` huérfanas se pueden borrar con
  `DROP DATABASE ... WITH (FORCE)` si ya no las necesitas.

## Pruebas

```bash
bash infra/bin/test/in-docker.sh   # alpine desechable con age, rclone, psql y python3; usa el Docker local
```

El arnés levanta un postgres:17 desechable, cifra con claves age desechables y usa un directorio
como «remoto». No toca nada del anfitrión.
