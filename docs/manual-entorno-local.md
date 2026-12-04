# Manual: levantar Aulas Virtuales en local con IntelliJ

Resultado: backend (Spring Boot) corriendo desde IntelliJ, frontend (Next.js) en una terminal, y PostgreSQL local con datos de ejemplo.
Tiempo estimado: 15 min la primera vez (descarga de dependencias).

## 1. Requisitos

| Herramienta | Versión | Comprobar |
|---|---|---|
| IntelliJ IDEA (Community o Ultimate) | reciente | — |
| JDK | **21** | `java -version` |
| Node.js | **24** (por `nvm`) | `node -v` |
| pnpm | 9 (lo activa `corepack`) | `pnpm -v` |
| Docker Desktop | cualquiera reciente | `docker --version` |
| git, curl, python3 | cualquiera | para el script de datos de ejemplo |

Node 24 con nvm:

```bash
nvm install 24
corepack enable
```

> Windows: ejecuta los comandos desde WSL o Git Bash (el script de datos de ejemplo es bash).

## 2. Obtener el código

```bash
git clone <url-del-repositorio> aulasvirtuales
cd aulasvirtuales
```

## 3. Base de datos (PostgreSQL 17 en Docker)

Desde la raíz del repositorio:

```bash
docker compose -f infra/compose.dev.yml up -d --wait postgres
```

Crea la base `aulas` en `localhost:5432` con dos roles (los crea solos, la primera vez):

| Rol | Contraseña | Uso |
|---|---|---|
| `aulas` | `aulas` | dueño del esquema; Flyway migra con él |
| `aulas_app` | `aulas_app` | el que usa la aplicación (sin superusuario, con RLS) |

Los datos persisten entre reinicios. Detener: `docker compose -f infra/compose.dev.yml down`. Borrar todo (¡pierdes los datos!): `... down -v`.

**Si el puerto 5432 está ocupado** (p. ej. ya tienes un Postgres instalado en tu equipo):

```bash
POSTGRES_PORT=55432 docker compose -f infra/compose.dev.yml up -d --wait postgres
```

y en el paso 5 añade la variable `DB_URL=jdbc:postgresql://localhost:55432/aulas` a la configuración de ejecución.

<details>
<summary>Alternativa: Postgres instalado en tu máquina, sin Docker</summary>

Necesita PostgreSQL 17 (con las extensiones `ltree` y `pgcrypto`, incluidas en el paquete *contrib*). Como superusuario (`psql -U postgres`):

```sql
CREATE ROLE aulas LOGIN SUPERUSER PASSWORD 'aulas';
CREATE DATABASE aulas OWNER aulas;
```

Después, crea el rol de la aplicación con el script del repositorio:

```bash
psql -U aulas -d aulas -f infra/postgres/init/01-app-role.sql
```

Equivale a lo que hace el contenedor; esta variante no se ha probado en este manual.

</details>

## 4. Abrir el proyecto en IntelliJ

1. `File > Open` y elige la **carpeta raíz** del repositorio.
2. Abre la ventana **Maven** (barra lateral derecha), pulsa **`+`** y selecciona `backend/pom.xml`. IntelliJ descarga las dependencias (la primera vez tarda).
3. `File > Project Structure > Project`: **SDK = 21** (si no aparece, `Add SDK > Download JDK`, versión 21). Language level: 21.

No instales Maven aparte: el proyecto usa el wrapper (`mvnw`).

## 5. Ejecutar el backend desde IntelliJ

Crea la configuración una sola vez: `Run > Edit Configurations > + > Application` (sirve en Community y en Ultimate).

| Campo | Valor |
|---|---|
| Name | `Backend` |
| JDK / módulo (`-cp`) | `21` / módulo **`backend`** |
| Main class | `cloud.aulasvirtuales.lms.BackendApplication` |
| Environment variables | `SPRING_PROFILES_ACTIVE=dev` |
| Working directory | `<raíz>/backend` |

Añade `DB_URL=jdbc:postgresql://localhost:55432/aulas` (separada por `;` de la anterior) **solo** si cambiaste el puerto en el paso 3.

Pulsa **Run**. Está listo cuando la consola muestra `Started BackendApplication` y esto responde:

```bash
curl http://localhost:8080/actuator/health/readiness
# {"status":"UP"}
```

Al arrancar, Flyway crea todo el esquema automáticamente (no ejecutes SQL a mano).

## 6. Frontend

En la terminal de IntelliJ (`Alt+F12`), desde la raíz:

```bash
cd frontend
nvm use          # lee .nvmrc → Node 24
cp .env.example .env
pnpm install
pnpm dev
```

Listo cuando muestra `Ready` en `http://localhost:3000`. El `.env` copiado ya apunta al backend en `localhost:8080` y trae el token de desarrollo correcto: no lo toques.
Si tu backend no usa el puerto 8080, cambia `API_BASE_URL` en `frontend/.env`.

## 7. Datos de ejemplo

Con el backend en marcha, desde la raíz del repositorio:

```bash
infra/dev/seed.sh
```

Es idempotente (puedes repetirlo). Crea la institución «Instituto Demo» con un curso de ejemplo. Entra en **http://demo.localhost:3000** (los navegadores resuelven `*.localhost` solos):

| Rol | Usuario | Contraseña |
|---|---|---|
| Administrador | `admin@demo.test` | `AdminClave123!` |
| Docente | `docente` | `UserClave123!` |
| Estudiantes | `est1`, `est2` | `UserClave123!` |

Para una institución propia: `http://localhost:3000/register`, y luego entra por `http://<slug>.localhost:3000/login`.

## 8. Comprobar que todo funciona

- [ ] `http://localhost:8080/actuator/health/readiness` → `UP`
- [ ] `http://demo.localhost:3000` carga y permite iniciar sesión como administrador
- [ ] Swagger de la API: `http://localhost:8080/swagger-ui.html`

## 9. Pruebas

```bash
cd backend && ./mvnw verify          # necesita Docker (Testcontainers levanta su propia base)
cd frontend && pnpm test
```

Antes de integrar cambios: `make check` desde la raíz.

## 10. Problemas frecuentes

| Síntoma | Causa y solución |
|---|---|
| `port is already allocated` al levantar Postgres | Otro Postgres usa el 5432. Usa `POSTGRES_PORT` (paso 3) y `DB_URL`. |
| `Port 8080 was already in use` | Libera el 8080, o añade `PORT=8082` al backend y `API_BASE_URL=http://localhost:8082` en `frontend/.env`. |
| El backend se niega a arrancar por RLS / rol superusuario | La app se conectó con un rol privilegiado. Debe usar `aulas_app` (es el valor por defecto: no definas `DB_USER`). Con un volumen antiguo: `docker compose -f infra/compose.dev.yml down -v` y repite el paso 3. |
| `password authentication failed for user "aulas_app"` | La base se creó sin el script de roles. Mismo remedio: `down -v` y vuelve a levantar. |
| `pnpm` falla o `Unsupported engine` | Node no es 24. Ejecuta `nvm use` dentro de `frontend/`. |
| `Cannot resolve symbol` / Java 21 no reconocido en IntelliJ | Paso 4.3: SDK del proyecto en 21 y `Maven > Reload All Projects`. |
| Las sesiones se cierran al reiniciar el backend | Normal en desarrollo: la clave JWT es efímera. Vuelve a iniciar sesión. |
| Subir archivos o logos falla con `STORAGE_NOT_CONFIGURED` | Normal: en local no hay almacenamiento S3. Solo afecta a las subidas. |
| `demo.localhost` no abre | Usa Chrome, Firefox o Edge. En Safari añade `127.0.0.1 demo.localhost` a `/etc/hosts`. |

## 11. Apagar

Detén `Backend` en IntelliJ y `Ctrl+C` en el frontend. La base queda guardada; para apagarla: `docker compose -f infra/compose.dev.yml down`.

## Alternativa sin IntelliJ ni JDK/Node

`make up` levanta todo en Docker (Postgres + backend + frontend + datos de ejemplo). Compite por los puertos 8080 y 3000: no lo mezcles con los pasos 5 y 6. Detalles en el `README.md` de la raíz.
