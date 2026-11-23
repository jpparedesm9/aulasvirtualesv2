---
tipo: adr
estado: aceptada
fecha: 2026-11-22
tags: [decision, infraestructura, ci, github-actions, pruebas, pruebas-inestables]
---

# ADR-0142: CI de pruebas en GitHub Actions

## Contexto
Antes de etiquetar `v2.18.1` hubo que correr a mano las suites completas y repetir las que fallaban ([[0141-despliegue-con-github-actions]]). `release.yml` despliega pero no prueba. La cuenta es personal con plan Pro (3.000 minutos de Actions al mes) y el repositorio es privado.

## Decisión
- **Un solo `.github/workflows/ci.yml`** en cada *push* a `main` y en cada *pull request* (más `workflow_dispatch`, que lo corre todo). Jobs: `backend` (`./mvnw -B verify`), `frontend` (`lint`, `typecheck`, `test`; Node 24, pnpm 9.15.0), `scorm` (`typecheck`, `test`), `infra` (`actionlint` fijado por *digest* y las tres pruebas de shell) y el agregado `ci-ok`.
- **Filtros por carpeta con un job `changes`** que usa `git diff` en línea, sin acción de terceros: el filtro `paths:` del disparador no puede ser por job. Sin base utilizable corre todo; editar `ci.yml` también. `protocol.ts` de `frontend` y del Worker de SCORM deben ser idénticos byte a byte, así que cada lado dispara al otro.
- **`ci-ok` es la única comprobación que conviene exigir en `main`:** un job omitido por filtro no informa estado propio. No se configuró como obligatoria (el ruleset tiene salto de administrador); decisión pendiente.
- Caché de Maven (`setup-java`) y pnpm (`setup-node`); acciones fijadas por SHA con `# vX.Y.Z`; `contents: read` por job; sin secretos; nada no confiable dentro de `run:`. Si el backend falla se sube `surefire-reports` (7 días) para tener evidencia del siguiente fallo.
- **Fuera de la CI por defecto:** las pruebas e2e y la suite móvil (`make e2e-mobile`, Playwright); se corren a mano antes de una versión.

### Pruebas inestables: causa y arreglo
- **`usePagoPluxCheckout › opensThePayboxWithoutASecondClick`:** el hook comprobaba el tiempo de apertura **antes** de pulsar `#pay`; con el hilo ocupado el primer cuadro de animación llegaba pasados los 60 ms de la prueba y daba la ventana por perdida sin haber pulsado. Reproducido retrasando `requestAnimationFrame`; arreglo en `hooks.ts` (el clic va antes del veredicto del tiempo) y prueba de regresión que falla sin él. Es un defecto del producto, no solo de la prueba.
- **`BunnyWebhookFlowTest.rejectsBadSignatures…`:** `RateLimitFilter` guarda un contador por ruta e IP para toda la JVM (300 al minuto en el webhook de Bunny). Con 150 repeticiones devuelve 429 desde la 51 (50 × 6 peticiones). En la suite completa basta con que otras pruebas hayan golpeado la ruta en el mismo minuto. Arreglo: cada petición de la prueba lleva su propia IP (`X-Forwarded-For` más la cabecera del *proxy* de confianza), como ya hacen otras pruebas.
- **`BillingReconcilerTest.stalePastDueSuspended…` (línea 249): NO reproducido.** Sin éxito: 2 suites completas, 5 corridas de los paquetes `billing` y `membership`, CPU saturada, órdenes aleatorios y 150 repeticiones sueltas. Hipótesis **descartadas midiendo**: filas abiertas sobrantes en la base (había 0), el tope de 200 del barrido (`MAX_PAYPAL_PER_TICK`), conexiones agotadas (`max_connections=500`, sin avisos) y el planificador (`app.scheduling.enabled=false`). Queda sin arreglar y sin ocultar con reintentos. En una segunda suite completa falló otra prueba no incluida en el encargo, `SubscriptionServiceTest.aPendingCancelFreezesThePeriod…` (el periodo se movió pese a la baja pendiente), tampoco reproducida.
- **Solo en Linux (primera ejecución real en GitHub, 2026-11-22):** el JDK de Linux lee el reloj en **nanosegundos** y Postgres guarda **microsegundos y redondea** (no trunca): un `Instant` en memoria nunca igualaba al mismo valor releído (`...876010637Z` frente a `...876011Z`). En macOS el reloj ya es de microsegundos y nunca se veía. Fallaron así `SubscriptionFlowTest.reconcilingTwice…` y dos de `MembershipKeepTest`; arreglo en las pruebas (valores a microsegundos antes de escribirlos; comparar con `isCloseTo(…, within(1, MICROS))` cuando un lado viene de memoria). Primer intento con `truncatedTo(MICROS)`: insuficiente por el redondeo, lo mostró un contenedor Linux local. **Cómo reproducir sin esperar a GitHub:** contenedor `eclipse-temurin:21-jdk` con el socket de Docker, `TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal` y `--cpus=2` (ver [[aprendizajes]]).
- **Solo en la suite completa de GitHub, sin reproducir en local ni en el contenedor** (suite completa en contenedor Linux de 2 CPU: 5267 pruebas, 0 fallos): `TenantSuspensionCancelsBillingTest.sixHundredMembershipsAreAllCancelledAtPayPalInTwoTicks` (99 pendientes en vez de 100; falló en 2 de 3 ejecuciones, 30/30 repeticiones sueltas pasan) y `SubscriptionServiceTest.rowsThatPayPalRefusesAreSkipped…` (una fila rechazada quedó `CANCELLED` en PayPal; 1 de 3). Los dos dependen del límite **global** de cada pasada (`pendingCancels(500)` sobre toda la tabla) y de estado compartido entre pruebas. La primera ya imprime, al fallar, cuántas bajas mandó la pasada y cuántas pendientes tenían otras instituciones.
- **`csp.test.ts`:** no importa `node:crypto`; calcula el hash con Web Crypto. La regla `no-restricted-imports` de `node:*` se queda como está porque protege al runtime de los Workers.

## Consecuencias
- Una etiqueta `vX.Y.Z` debe ir sobre un commit de `main` cuya CI esté en verde; `release.yml` no lo comprueba (posible mejora: que `meta` lo exija).
- El job de backend es el más caro en minutos; los filtros evitan gastarlos en cambios sin backend.

### Enfoques descartados
- **Un workflow por carpeta:** `paths:` nativo, pero rompe el `ci.yml` único y un check ausente bloquearía los PR.
- **`dorny/paths-filter`:** una acción de terceros más a vigilar para lo que hace un `git diff`.
- **Reintentar las pruebas inestables (`rerunFailingTestsCount`):** habría ocultado el defecto real del hook de PagoPlux.
