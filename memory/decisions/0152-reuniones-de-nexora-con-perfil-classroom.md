---
tipo: adr
estado: aceptada
fecha: 2026-12-08
tags: [decision, reuniones, nexora, costos, perfil-de-medios]
---

# ADR-0152: Las reuniones de Nexora se crean con el perfil de medios `classroom`

> [!note] Origen
> Decisión del usuario en conversación (2026-12-08, sesión de Nexora: «AulasVirtuales pide classroom»), tras revisar cómo bajar el costo de entrega de video. No pasó por un diseño (spec); el detalle de la implementación lo decidió el asistente.

## Contexto
Nexora cobra a su proveedor por el video que **sale** hacia cada persona. Cuánto sale lo decide el perfil de medios de la reunión, que se elige al crearla (`mediaProfile` en `POST /v1/meetings`). Sin ese campo la reunión queda en `legacy`: cuadrícula de 9 cámaras y hasta 2 000 kbps de video por persona, el perfil más caro. AulasVirtuales creaba las reuniones solo con título y `metadata` ([[0149-reuniones-con-nexora-como-segundo-proveedor]]), así que todas eran `legacy`.

## Decisión
- Cada reunión nueva de Nexora se crea con `mediaProfile: "classroom"`: hasta 2 cámaras y 800 kbps de video por persona, 20 cuadros por segundo, vista de orador al entrar.
- El perfil sale de `app.calendar.nexora.media-profile` (`CALENDAR_NEXORA_MEDIA_PROFILE`), `classroom` por defecto. Vacío = no se envía (Nexora aplica `legacy`). Un nombre desconocido impide arrancar.
- Si Nexora rechaza el perfil con `400 VALIDATION_ERROR` (su entorno no tiene el flag `media_profiles`), el backend crea la misma reunión **sin perfil**, una sola vez, y deja un aviso en el registro. Una clase que no abre es peor que una clase más cara.
- No hay ajuste en la consola ni por institución.

## Alternativas
- **Cambiar el perfil por defecto en Nexora:** afectaría a todos sus integradores y contradice su decisión de cuadrícula por defecto; queda para cuando alguien haya visto una reunión real en `standard`.
- **Perfil por institución, fijado por el operador:** más trabajo (contrato del hub y consola) sin demanda.
- **`classroom` fijo en el código:** sin vuelta atrás sin desplegar código; la variable permite pasar a `standard` (6 cámaras) o quitar el perfil.
- **Fallar si Nexora rechaza el perfil:** el flag de staging de Nexora vive en el comando de despliegue, no en su configuración; un despliegue sin él dejaría a AulasVirtuales sin reuniones.

## Consecuencias
- Ahorro esperado frente a `legacy` (cifras de Nexora): −55 % nominal con `classroom`; medido solo `standard` (−47 % con 10 personas sintéticas). **Con `classroom` y con tráfico de AulasVirtuales, nada medido.**
- Cada persona ve como mucho **2 cámaras a la vez** (quien habla y una más); las demás muestran el avatar con «Video en pausa para ahorrar datos». Los permisos no cambian: los alumnos pueden seguir encendiendo su cámara. Si un curso necesita ver más cámaras, `CALENDAR_NEXORA_MEDIA_PROFILE=standard`.
- Solo afecta a reuniones **nuevas**: el perfil no se puede cambiar después de crear la reunión.
- El respaldo sin perfil es silencioso para quien entra: hay que mirar el registro («Nexora no aceptó el perfil de medios») para saber que se está pagando `legacy`.
- La calidad no la ha evaluado una persona; falta verla en una clase real.

Relacionado: [[0149-reuniones-con-nexora-como-segundo-proveedor]] · [[estado-actual]]
