---
tipo: adr
estado: aceptada
fecha: 2026-11-19
tags: [decision, rendimiento, frontend, cache, cloudflare, workers, opennext, navegacion, landing, acceso, nube]
---

# ADR-0130 — La caché del centro de datos sirve la copia al instante, y el landing y el acceso muestran la nube al esperar

## Contexto

El dueño quería que el landing y el acceso de las instituciones avisaran de que la página está cargando, con la nube de la plataforma. Medido en producción tras `v2.13.0` (desde Ecuador):

| Página | Visitas seguidas | Tras más de 60 s sin visitas | Primera visita tras un despliegue o una inactividad larga |
|---|---|---|---|
| Landing | 0,13 s | 0,21 s | 2,0–3,9 s |
| Portada de una institución | 0,13 s | 0,94 s | ~1 s o más |
| Acceso de una institución | 0,31 s | 0,40 s | sin medir |

Tres causas distintas: (1) la caché incremental guardaba cada entrada con `max-age` igual a su `revalidate` (60 s), así que desaparecía justo al caducar; (2) el acceso consulta siempre, sin caché, los métodos de ingreso y el contacto de accesibilidad; (3) el Worker arranca en frío tras una inactividad larga o un despliegue, y durante ese tiempo el navegador no ha recibido nada.

Spec `docs/superpowers/specs/2026-11-19-carga-rapida-y-nube-en-acceso-diseno.md` y plan `docs/superpowers/plans/2026-11-19-carga-rapida-y-nube-en-acceso.md`. Sigue a [[0082-rendimiento-fase-2-cache-incremental-por-colo]] y enmienda [[0029-feedback-de-navegacion-sin-loading-tsx]] solo en el indicador de las pantallas de acceso.

## Decisión

1. **Copia al instante.** La caché incremental deja de ser `withRegionalCache` sobre un almacén nulo y pasa a `createColoCache` (`frontend/src/lib/cache/colo-cache.ts`, conectada en `open-next-cache-store.ts`): la misma Cache API del centro de datos, pero cada entrada se conserva **24 horas**. Next sigue marcándola caducada con el `revalidate` de cada `fetch`: la sirve y la refresca en segundo plano.
2. **El mantenimiento queda fuera** (`/api/public/site/maintenance`): conserva su `revalidate` exacto. Un mantenimiento programado debe verse a la primera.
3. **Nube de carga** (`CloudLoader`): la marca centrada sobre un velo, con un vaivén suave y «Cargando…». La pinta `NavigationFeedback` cuando recibe `indicator`, al mismo umbral de 400 ms que la barra. `AuthNavigation` la pasa, y la usan `AuthLayout` (acceso, registro, restablecer, unirse) y ahora también el landing.
4. **Navegaciones completas** (`leavePage`): el buscador de institución del landing y los botones de Google y Microsoft (`LeavingLink`) cuentan como navegación en curso. Se sueltan si la página vuelve desde la caché de atrás/adelante y, por si la persona canceló, a los 10 s.
5. Dentro del sistema no cambia nada: barra a los 400 ms y esqueleto al segundo.

## Alternativas descartadas

- **Nube en la primera carga** (enviar un primer trozo con la nube): obliga a rehacer el arranque común de las páginas de institución y no cubre el arranque en frío del Worker.
- **Un Worker mínimo delante** que responda al instante con la nube: es lo único que cubriría la causa 3. Cambio de arquitectura, con implicaciones de CSP y de buscadores; decisión aparte.
- **`withRegionalCache` con un `revalidate` falseado** al guardar: menos código, pero miente en la entrada guardada y depende de detalles internos.
- **`indicator="cloud"` como texto** dentro de `NavigationFeedback`: metía la nube en el JS de todas las páginas del sistema y pasaba el presupuesto de `/tenant/admin/site`. Por eso `indicator` es una función que pasa quien la quiere.

## Consecuencias

- **Comprobado en local con el runtime de Workers** (`wrangler dev` sobre el build de OpenNext, backend real y un proxy que retrasa 0,7 s cada petición): portada con la copia caducada, **0,76 s (una ronda: el mantenimiento)** y los otros cuatro datos refrescados por detrás; sin la copia serían tres rondas (~2,1 s). La visita siguiente, 0,03 s y ninguna petición al backend.
- **Medido en producción tras desplegar** (2026-11-19, Workers `17afa330` y `9ead5fbe`): portada de una institución tras 75 s sin visitas **0,30–0,32 s (antes 0,94 s)**; landing 0,12 s; acceso 0,27–0,37 s, sin cambio.
- **Coste aceptado:** tras un rato sin visitas, el primer visitante ve tema, nombre, portada o planes como estaban en la visita anterior (hasta 24 h); el siguiente ya ve lo nuevo. Una institución recién suspendida puede mostrar su portada una vez más; el backend ya rechaza sus ingresos.
- **El acceso no mejora:** `auth-methods` y `accessibility` van con `no-store` y cuestan una ronda en cada carga. Cachearlos es decisión del dueño (un cambio de método de ingreso tardaría hasta el `revalidate` en verse).
- **El arranque en frío (2–4 s) sigue igual y sin nube**: ni la caché ni un indicador dentro de la página lo alcanzan.
- La nube sale con el color de acento del tema, así que en el acceso de una institución toma su color.
- Sin migración; solo los Workers.

Relacionado: [[rendimiento-frontend-diagnostico]] · [[0128-mensajes-de-traduccion-por-zona]] · [[0126-marca-de-plataforma-verde-bosque-y-logo-de-nube]]
