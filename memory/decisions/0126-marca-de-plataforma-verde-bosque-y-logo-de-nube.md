---
tipo: adr
estado: aceptada
fecha: 2026-11-19
tags: [decision, marca, landing, diseno, logo, verde]
---

# ADR-0126: Marca de plataforma en verde bosque y logotipo de nube

## Contexto
- La landing del apex (`aulasvirtuales.cloud`) y los valores por defecto de la plataforma usaban el índigo `#5d54e8` y un logo de tres barras sobre un cuadro violeta.
- **2026-11-19, pedido del usuario:** «nos gusta más colores verdes y el logo de AulasVirtuales debería ser una nube»; adjuntó una referencia (nube blanca sólida y «AulasVirtuales» en sans geométrica bold, blanco sobre verde bosque). Pidió también rediseñar la landing donde hiciera falta.
- Los campus de cada institución conservan **su** color y su logo ([[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]] no cambia; el tema del tenant viene del backend por `/theme.css`).

## Decisión
1. **Verde bosque `#295d38` es el color de la marca de plataforma** (escala `forest-50…950` en `frontend/src/styles/tailwind.css`; `600` = campo de color, `900` = pie). Los tokens por defecto de `:root` (acento, enlaces, foco, botón fuerte, fondos tintados de verde) pasan a verde; solo aplican donde el tema del tenant no los sobrescribe (apex, registro, inicio de sesión, portal).
2. **Logo = nube**: tres círculos y una base plana, sólida, de un color. Componente `AulasLogo`/`CloudMark` en `frontend/src/components/brand/aulas-logo.tsx` (texto real en Geist 700) y, para el favicon y usos externos, `public/brand/logo-mark.svg` (cuadro verde con nube blanca) y `logo-lockup.svg`.
3. **Landing**: cabecera, hero y cierre en un campo de verde bosque continuo con siluetas de nube blanca al 6–7 % que derivan despacio; pie en `forest-900`; el formulario de alta va en una tarjeta blanca; botón blanco sobre verde en la cabecera; foco blanco (`focus-ring-inverse`) sobre las bandas verdes. La demostración del campus arranca en verde (`BRANDS`: `leaf` primero, ahora `#295d38`).
4. **No se tocó la copia ni los datos**: sin testimonios ni cifras nuevas.

## Consecuencias
- Registro, inicio de sesión y portal heredan el verde y la nube (el tile de `logo-mark.svg` es también el logo de reserva de los campus sin logo propio).
- Si un campus sin tema propio depende de los `:root` por defecto (backend caído), también se verá verde.
- La geometría de la nube vive en tres sitios (componente, `logo-mark.svg`, `logo-lockup.svg`): cambiarla en uno obliga a cambiarla en los demás.
- El `<text>` de `logo-lockup.svg` usa fuente de respaldo (no hay Geist Bold local para convertir a trazos): pendiente exportarlo con trazos si se usa fuera de la app.

Ver [[estado-actual]] y [[aprendizajes]].
