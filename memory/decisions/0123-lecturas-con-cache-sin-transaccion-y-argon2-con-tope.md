---
tipo: adr
estado: aceptada
fecha: 2026-11-16
tags: [decision, rendimiento, backend, pool, hikari, cache, permisos, tenancy, argon2, concurrencia]
---

# ADR-0123: las lecturas con caché no abren transacción, los permisos se cachean por persona y Argon2 corre sin conexión y con tope

## Contexto

La [[rendimiento-backend-auditoria]] señaló que el techo de concurrencia es el pool de 8 conexiones por réplica y que se gastaba en trabajo que no es de base de datos. El usuario pidió implementar el bloque del «camino caliente» (2026-11-16, «Sí, camino caliente»). Las pruebas escritas antes del arreglo lo midieron (Hibernate `Statistics`):

- `TenantResolver.resolveHost` y `byId`, con la caché caliente: **una conexión tomada por llamada** (20 llamadas, 20 conexiones). El filtro lo ejecuta en cada petición.
- `PermissionService.has` con la decisión en caché: una conexión por llamada (hay 35 `@PreAuthorize("@perm.has…")`).
- `capabilitiesOf` (lo que carga `/api/auth/me` en cada navegación), con todo en caché: **40 sentencias**; con la caché fría, cuatro consultas por capacidad.
- Cualquier cambio de rol (cada matrícula asigna uno) vaciaba la caché de decisiones de **todas** las instituciones.
- `UserAccountService.verifyPassword` calculaba Argon2 (16 MiB, decenas de ms) dentro de la transacción, sin tope de cálculos a la vez.

## Decisión

- **Las lecturas con caché no llevan `@Transactional`.** Solo al fallar la caché se abre una transacción de lectura con `TransactionTemplate` (REQUIRED: se une a la del llamador si la hay). Aplica a `TenantResolver` (`resolveHost`, `resolveHostForVerification`, `byId`) y a `PermissionService` (`has`, `systemNodeId`, `capabilitiesOf`).
- **Decisiones de permisos agrupadas por persona:** `Cache<(institución, persona), Map<(capacidad, nodo), bool>>`, 60 s, 20 000 personas. Un cambio en los roles de alguien (`assignRole`, `unassignRole`, `assignRoles`) descarta solo su mapa; un cambio del árbol o de lo que conceden los roles (`moveNode`, `deleteNode`, `grantMissingArchetypeDefaults`, `initializeTenant`) descarta solo la institución; `invalidateCaches` (restauración) lo vacía todo. Siempre tras el commit.
- **`capabilitiesOf` resuelve en lote** lo que falte: una sola evaluación (`RoleCapabilityRepository.findFor` acepta varias capacidades) con el mismo algoritmo por capacidad (PROHIBIT en la cadena veta; si no, gana la definición más cercana de cada rol y basta un ALLOW).
- **Nodo raíz por institución en caché** (60 s) y **catálogo de capacidades en memoria** (solo lo cambian las migraciones).
- **`verifyPassword` es `NOT_SUPPORTED`:** lee el hash, calcula sin transacción y, si toca re-hashear, escribe con `AppUserRepository.replacePasswordHash` (actualización condicionada a que el hash siga siendo el verificado).
- **`PasswordHasher` limita los cálculos a la vez** con un semáforo de `max(2, núcleos)` permisos, para `hash` y `matches`. Lo que se rechaza por formato o coste no espera turno.
- **V59:** índice `quiz_attempt(item_id, user_id)` sin predicado (los de V56 son parciales y no sirven a «todos los intentos de la persona en el cuestionario» ni al borrado en cascada).

## Alternativas descartadas

- **Mantener la clave plana y borrar por predicado** al cambiar un rol: recorre hasta 100 000 entradas por matrícula; en una carga masiva son miles de recorridos.
- **Cargar fuera del `compute` de Caffeine con contador de generación** en `TenantResolver`: quita el anclaje del hilo portador en JDK 21, pero añade una carrera con la invalidación. Queda como punto aparte de la auditoría (o JDK 25).
- **`TransactionTemplate` en `UserAccountService`** para el re-hash: obligaba a cambiar el constructor; el método del repositorio con su propia transacción es más corto.
- **Rechazar con 429 cuando no hay permiso de Argon2:** el limitador de peticiones ya acota la cola y con hilos virtuales esperar no ocupa un hilo del sistema.

## Consecuencias

- Una petición con todo en caché ya no toma conexión por resolver la institución ni por comprobar un permiso. `/api/auth/me` pasa de ~42 sentencias a 2 (la cuenta y `rolesOf`), y de ≥160 a ≤6 con la caché fría.
- Una matrícula ya no obliga a recalcular los permisos de las demás personas.
- La otra réplica sigue viendo un cambio de rol con hasta 60 s de retraso (igual que antes: la caché es local).
- Un ingreso masivo no vacía el pool ni dispara cientos de MiB de Argon2 a la vez; a cambio, los ingresos esperan turno (con 4 núcleos, 200 ingresos simultáneos ≈ 2 s el último).
- `create` y `changePassword` siguen calculando el hash dentro de su transacción: si esperan turno, esperan con la conexión tomada. Pendiente menor.
- `DbStats` (pruebas) cuenta sentencias y conexiones para vigilar regresiones de este tipo.
