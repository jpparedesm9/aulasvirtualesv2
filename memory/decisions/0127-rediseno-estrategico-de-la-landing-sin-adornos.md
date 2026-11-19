---
tipo: adr
estado: aceptada
fecha: 2026-11-19
tags: [decision, landing, diseno, conversion, ia, precios, accesibilidad]
---

# ADR-0127: Rediseño estratégico de la landing: producto como prueba, sin nubes decorativas

Continúa [[0126-marca-de-plataforma-verde-bosque-y-logo-de-nube]] (marca verde y logo de nube).

## Contexto
- **2026-11-19, pedido del usuario:** la primera versión verde tenía una fila de nubes pequeñas al pie del hero y nubes gigantes en el cierre; se leían infantiles frente al posicionamiento buscado (software educativo B2B premium). Pidió además auditar y rediseñar la landing completa: narrativa comercial, sección propia de IA, seguridad reforzada, precios comparables, una sola FAQ, móvil, accesibilidad y SEO.
- Auditoría de funciones reales previa a tocar el texto (solo lectura, con archivo y línea): hay búsqueda por significado en la comunidad y en vídeos y panel de resumen/capítulos de vídeo; **no hay** tutor conversacional de IA, generación de preguntas ni calificación con IA; reuniones con grabación existen pero se activan por institución; los cupos se miden pero hoy no se aplican en producción.

## Decisión
1. **La nube es solo el logotipo.** Se eliminan `CloudHorizon`, `CloudField` y su animación. La prueba del producto pasa a ser: el campus de muestra con la estructura real de la app, fragmentos de interfaz distintos por sección y datos reales de planes.
2. **Orden narrativo:** hero → diferenciadores → cómo funciona → IA → funciones → tipos de institución → seguridad y control → precios → FAQ → directorio → entrar a mi aula → cierre.
3. **Hero** de dos columnas en el verde de la marca: titular «Tu institución. Tu campus virtual. Sin complicaciones.», alta en tarjeta blanca (dirección en vivo con icono y texto de estado, `role="status"`, aviso `role="alert"` y foco al campo si no es válida, botón con estado de carga) y vista previa con selector de color accesible (radiogroup con flechas). En móvil, mensaje y alta antes que la vista previa. Reutiliza la consulta real de disponibilidad.
4. **IA solo con lo verificable:** búsqueda por significado (comunidad y vídeos), resumen/capítulos/conceptos de vídeo transcrito y cupos. Una «consulta de IA» es una búsqueda por significado (el código la cuenta así; la spec decía lo contrario: manda el código). Lo que falta se dice en la FAQ («Qué funciones todavía no están»).
5. **Precios:** tarjetas con filas de cupos alineadas entre planes, botones a la misma altura, «ver todos los detalles» (grabación y subtítulos), ahorro e importe anual calculados de los datos, y un panel «Cómo se cuenta cada cosa» (usuario activo, consulta de IA, minuto de reunión, cupo agotado, facturación anual, comisión y procesador). No se pintan las descripciones del backend (solo en español).
6. **Una sola FAQ** (8 preguntas) compuesta con los datos de los planes (cupos del plan gratuito, planes con dominio propio). El cierre ya no repite el formulario (se borra `QuickStart`): un mensaje, un beneficio y un botón al formulario del hero.
7. **Sistema:** blanco cálido `#faf9f5` y verde salvia `#eff4ec` como superficies; constantes de tipografía, espaciado y superficies en `components/landing/tokens.ts`. Fraunces deja de precargarse en todas las páginas.
8. SEO: título/descripción por idioma, canónica y Open Graph con el dominio real; sin `sitemap.xml`/`robots.txt` (el apex y los campus comparten rutas).

## Consecuencias
- Hay que revisar con el dueño antes de prometer: clases en vivo (activación por institución), cobro de membresías en producción, vídeo transcrito (servicio externo sin confirmar en producción) y la aplicación de cupos (la FAQ describe el comportamiento diseñado).
- Las respuestas de la FAQ y de precios dependen de `GET /api/public/plans`; sin planes se usan textos generales.
- Las secciones hijas son componentes síncronos con `useTranslations` (los asíncronos no se pueden renderizar en las pruebas ni desde el cliente).

Ver [[estado-actual]] y [[aprendizajes]].
