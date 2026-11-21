---
tipo: adr
estado: aceptada
fecha: 2026-11-21
tags: [decision, cobros, checkout, pagoplux, paybox, regresion, pruebas]
---

# ADR-0138: el Paybox se abre esperando su ventana: un solo clic en `#pay` y «abierta» es «visible»

**Enmienda el mecanismo de apertura de [[0136-checkout-unico-en-pagar]]** («el Paybox se abre en el mismo clic»). La decisión de fondo (un solo botón, sin pantalla intermedia) no cambia; cambia **cuándo** se pulsa `#pay` y **qué** significa que la ventana abrió.

## Contexto

En `v2.17.0` el hook `usePagoPluxCheckout` pulsaba `#pay` a los 16 ms de `Data.init` y de nuevo a los 300 ms, y daba la ventana por abierta cuando `#modalPaybox` tenía hijos. En producción (2026-11-21, institución `testing`) «Pagar» no abría nada. El script del Paybox (`index_angular.js`, sandbox) hace, medido en el navegador:

1. `Data.init` engancha `#pay` al instante.
2. A los ~0,5 s, al cargar su `environments.js`, pinta dentro de `#modalPaybox` el modal **oculto** (`#paybox_modal`, `display:none; visibility:hidden`) con su `iframe#iframePaybox`.
3. Un clic en `#pay` ejecuta `execute()`, que lo primero que hace es `document.getElementById('iframePaybox').contentWindow`: **antes del paso 2 falla** («Script error») y no abre nada.
4. Un clic después del paso 2 empieza un intercambio con la API (token de sesión 6 s, datos del establecimiento 1 a 11 s, 1 s más) y es el **iframe** quien, de 7 a 20 s después, pide mostrar la ventana (`modalOpen`; el script le quita el `display` y añade `paybox_modal--active`).

Los dos clics de `v2.17.0` caían antes del paso 2 y, tras el paso 2, el hook ya daba por abierta una ventana oculta: botón libre y pantalla en blanco. Las pruebas del hook, de la vista y el Paybox simulado del e2e modelaban que el clic pinta la ventana: pasaban en verde.

## Decisión

- `launch` **espera a que el Paybox pinte su ventana** (`#modalPaybox` con hijos, el ancla documentada por la guía; el HTML del modal y el iframe se inyectan de una vez) y pulsa `#pay` **una sola vez**. Sin reintento a ciegas: cada clic lanza otro intercambio en paralelo con la API.
- **«Abierta» es «visible»**: el primer hijo de `#modalPaybox` sin `display:none` ni `visibility:hidden` en su estilo calculado. Así vale con el CSS real del Paybox (`.paybox_modal{visibility:hidden}`, `--active{visibility:visible}`) sin depender de nombres de clase internos.
- Mientras tanto la vista mantiene el botón ocupado (`opening`) y, a los **45 s** sin ventana visible (antes 2 s), ofrece «Abrir la ventana de pago».
- Los dobles de prueba pasan al **orden real** (ventana pintada oculta, clic que empieza el intercambio, ventana que se muestra más tarde, cerrar la deja pintada pero oculta). Cinco pruebas fallan con el hook anterior.

## Alternativas descartadas

- **Mantener el clic a ciegas con reintento:** falla antes de que el Paybox pinte y, tras pintar, lanza intercambios en paralelo.
- **Esperar `#iframePaybox` o `paybox_modal--active`:** son nombres internos del script, que PagoPlux cambia en cada despliegue; `#modalPaybox` y `#pay` son los que documenta la guía.
- **Un botón visible «Abrir» siempre:** vuelve a la pantalla intermedia que [[0136-checkout-unico-en-pagar]] quitó.

## Consecuencias y límites

- Con el sandbox de hoy el botón queda ocupado hasta ~20 s. Es lo que tarda el Paybox, no la página.
- Si PagoPlux dejara de pintar la ventana oculta (p. ej. la pintara ya visible), la página la daría por abierta sin haber pulsado `#pay` y el intercambio no empezaría. No hay prueba que lo cubra porque el Paybox real no se puede ejecutar en la suite; la señal sería «Pagar» que no abre nada otra vez y se vería en la comprobación manual del sandbox.
- Regla de pruebas: el doble de un script de terceros se escribe **después de medir el real** (orden y tiempos), no desde lo que el autor cree de él. Ver [[aprendizajes]].

## Relacionado
[[0136-checkout-unico-en-pagar]] · [[estado-actual]] · [[0009-integracion-pagoplux]]
