# Carga rápida de las páginas públicas y nube de carga en el landing y el acceso

Fecha: 2026-11-19 · Estado: **aprobada por el dueño el 2026-11-19 («Sí, constrúyelo») e implementada en la rama; ADR-0130** · Tamaño: cambio pequeño (solo frontend, sin migración)

## Qué se quiere y por qué

El dueño ve que el landing y el acceso de las instituciones tardan «unos segundos» y quiere que el visitante sepa que la página
está cargando: la nube de la plataforma, animada y centrada. Dentro del sistema no hace falta: ya está la barra fina.

## Lo que se midió (producción, desde Ecuador, 2026-11-19, tras `v2.13.0`)

| Página | Visitas seguidas | Tras más de 60 s sin visitas | Primera visita tras un despliegue o una inactividad larga |
|---|---|---|---|
| Landing | 0,13 s | 0,21 s | 2,0–3,9 s |
| Portada de una institución | 0,13 s | 0,94 s | ~1 s o más |
| Acceso de una institución | 0,31 s | 0,40 s | sin medir |

Tres causas distintas:

1. **La copia guardada caduca a los 60 s** (tenant, tema, portada, membresía): la siguiente visita vuelve a preguntar al backend
   en Alemania. Explica el 0,94 s de la portada. Se puede quitar.
2. **El acceso pregunta siempre los métodos de ingreso y el contacto de accesibilidad** (`getAuthMethods` y `getAccessibilityContact`, sin caché): 0,3 s fijos.
3. **Arranque en frío del Worker** tras una inactividad larga o un despliegue: 2–4 s. Durante ese tiempo el navegador no ha recibido
   nada, así que **ninguna animación nuestra puede verse**, y la caché tampoco lo evita. Es la espera de «unos segundos» del landing.

## Objetivos, fuera de alcance y lo que sería un fracaso

- **Objetivo 1:** que la portada y el acceso de una institución no paguen la caducidad de 60 s.
- **Objetivo 2:** que en el landing y en las pantallas de acceso, al pulsar algo que tarda, aparezca la nube centrada.
- **Fuera de alcance:** la nube dentro del sistema (sigue la barra); el arranque en frío del Worker (causa 3).
- **Fracaso:** que una carga rápida se vuelva más lenta o parpadee con la nube; que una institución en mantenimiento se muestre como
  si no lo estuviera.

## Caminos considerados

- **A. Nube en la primera carga** (enviar al instante un primer trozo con la nube). Obliga a rehacer el arranque común de todas las
  páginas de institución y, aun así, no cubre el arranque en frío. Descartado por ahora.
- **B. Servir la copia guardada al instante y nube al navegar. Elegido por el dueño**, con la nube solo en landing y acceso.
- **C. Un Worker mínimo delante**, que responda al instante con la nube mientras arranca el grande (el principio del aviso de
  Cloudflare). Es lo único que cubriría la causa 3. Cambio de arquitectura con implicaciones de seguridad (CSP) y de buscadores:
  decisión aparte, no entra aquí.

## Diseño

### 1. Copia al instante

Hoy `open-next.config.ts` usa `withRegionalCache` sobre un almacén nulo y cada entrada se guarda en la Cache API del centro de datos
con `max-age` igual a su `revalidate`: desaparece justo cuando caduca. Next ya sabe servir una copia caducada y refrescarla por
detrás; solo necesita que la copia siga ahí.

- Un almacén propio (`open-next-cache-store.ts`) que guarda cada entrada **24 horas** en la Cache API, en lugar de su `revalidate`.
  Next sigue marcándola caducada a los 60 s: la sirve al instante y lanza el refresco en segundo plano.
- **El mantenimiento queda fuera** (`/api/public/site/maintenance`): conserva la caducidad exacta de hoy. Un mantenimiento programado
  debe verse a la primera.
- Consecuencia aceptada: tras un rato sin visitas, **el primer visitante** puede ver el tema, el nombre o la portada tal como estaban
  en la visita anterior (hasta 24 h); el siguiente ya ve lo nuevo. Una institución recién suspendida puede mostrar su portada una
  vez más; el backend ya rechaza sus ingresos.
- Esperado: portada tras 60 s sin visitas de 0,94 s a ~0,4 s (queda la consulta de mantenimiento); acceso de 0,40 a ~0,31 s.

**A decidir por el dueño:** cachear 60 s los métodos de ingreso dejaría el acceso en ~0,15 s; a cambio, activar o quitar «Entrar con
Google» tardaría hasta un minuto en verse. Hoy es inmediato por decisión expresa.

### 2. Nube de carga

- Componente `CloudLoader`: la nube de `CloudMark` centrada sobre un velo del color de fondo, con una animación suave (sube y baja
  y cambia de opacidad), el texto «Cargando…» para lectores de pantalla (`role="status"`) y sin movimiento con «reducir movimiento».
- Aparece a los **400 ms** de espera, el mismo umbral que la barra: una navegación rápida no la enseña nunca.
- Dónde: en el landing y en las pantallas de acceso y registro (`AuthLayout`: acceso, registro, restablecer contraseña, unirse).
  Sustituye allí a la barra fina. Cubre: enviar el formulario de acceso hasta entrar al sistema, los botones de Google y Microsoft,
  crear la institución desde el landing y los enlaces entre esas pantallas.
- Dentro del sistema no cambia nada: barra a los 400 ms y esqueleto al segundo.
- La nube es la marca de la plataforma también en el acceso de una institución, como pidió el dueño.

### Lo que no cubre

La primera carga de una página (antes de que llegue el primer byte) no puede mostrar la nube con este diseño. En el caso habitual
dejará de notarse (0,1–0,4 s); en el arranque en frío del Worker (2–4 s) seguirá viéndose la pantalla en blanco o la página anterior.
Cubrirlo es el camino C.

## Pruebas y verificación

- Almacén: guarda con 24 h, respeta la excepción de mantenimiento, devuelve lo guardado. Pruebas unitarias.
- `CloudLoader`: no aparece antes de 400 ms, aparece después, respeta «reducir movimiento», accesible (axe).
- `zones.test.ts` y presupuesto de bundle en verde.
- En producción: repetir la tabla de arriba y comprobar que, tras 60 s sin visitas, la portada baja de ~0,9 s.

## Lo que queda al constructor

Nombres internos, la curva exacta de la animación y cómo enganchar las navegaciones completas (formularios y saltos a otro host) al
mismo aviso que ya usan los enlaces (`beginNavigation`).
