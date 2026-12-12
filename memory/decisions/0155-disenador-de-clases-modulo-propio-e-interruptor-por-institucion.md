---
tipo: decision
estado: aceptada
fecha: 2026-12-11
tags: [disenador-ia, disenador-de-clases, modulo, interruptor, rls, unidades]
---

# 0155 — Diseñador de clases: módulo propio e interruptor por institución

## Contexto

El cliente aprobó la propuesta del diseñador de clases con IA ([[estado-actual]]). Se construye por etapas y se prueba junto con el usuario; la etapa 1 es la primera pantalla, «Describir». El trabajo va directo a `main` ([[0143-flujo-por-defecto-directo-a-main-y-despliegue-por-etiqueta]]), así que cualquier etiqueta futura lo desplegaría aunque el recorrido esté a medias.

## Decisión

- **Módulo `designer` propio** en el backend, con tablas propias `unit_design`, `unit_design_source` y `designer_access` (`V69`, aditiva, RLS forzada). Se descartaron guardar el borrador dentro de `material` y una columna JSON en la unidad: ambas obligaban a un ciclo entre módulos. Nada depende de `designer`; él usa solo las APIs públicas de material, catálogo, IA, facturación, inquilinos y ajustes ([[0097-curso-por-unidades-y-apartados]]).
- **Interruptor por institución** (`designer_access`, sin fila = apagado), que se enciende desde la consola de la plataforma (`GET`/`PUT /api/platform/tenants/{id}/designer`, solo `PLATFORM_ADMIN`, auditado). Apagado: el botón desaparece y las cuatro rutas del borrador dan 404 antes de mirar permisos; los borradores guardados se conservan. Vive en su propia tabla, no en `tenant.settings`, porque el administrador de la institución podría reescribir esos ajustes. **Queda fuera del respaldo**, como `tenant_quota`: restaurar no debe cambiarlo.
- **Una pantalla aparte**, no un diálogo: `/courses/{curso}/units/{unidad}/design`. El botón «Diseñar con IA» (variante `ai` del botón, degradado iris con `Sparkles`) está en la cabecera de la unidad, junto a «Editar unidad», con la misma condición `canEdit` más el interruptor.
- **«Proponer plan» guarda y avisa**: en esta etapa no llama a la IA; el paso 2 solo dice que el plan llega en la próxima etapa. «Guardado» = `brief_saved_at` con fecha: una fila creada solo por pegar una fuente no cuenta como guardada.
- Un borrador por unidad, compartido entre quienes editan el curso (gana el último guardado). Una unidad sin borrador hereda duración, nivel, idioma y tono del borrador guardado más reciente del mismo curso.
- Fuentes: solo «Pegar texto» (título 1–120, texto 1–20 000, máximo 5 por unidad, tope bajo cierre `SELECT … FOR UPDATE`); la lectura nunca devuelve el texto. Se retiró del diseño aprobado el «Formato de la lección principal».
- El estado de la IA lo calcula `AiReadiness` (`READY`, `NOT_IN_PLAN`, `QUOTA_EXHAUSTED`, `NOT_CONFIGURED`) sin consumir cuota; si no está lista, el formulario avisa pero deja guardar.

## Consecuencias

- Mientras ninguna institución tenga el interruptor encendido, desplegar es invisible para los usuarios.
- La etapa 2 (Plan con IA) reutiliza `AiReadiness` y el borrador; añade el uso de cuota de IA.
- Límites conocidos: el menú de la app y el botón «Atrás» del navegador no avisan de cambios sin guardar (no hay guardia de navegación interna); el borrador no se refresca si otro docente guarda a la vez.

Diseño: `docs/superpowers/specs/2026-12-11-disenador-de-clases-etapa-1-describir-diseno.md`; plan: `docs/superpowers/plans/2026-12-11-disenador-de-clases-etapa-1-describir.md`.
