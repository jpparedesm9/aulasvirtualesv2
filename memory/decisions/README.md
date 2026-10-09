---
tipo: guia
actualizado: 2026-10-09
tags: [decision, guia]
---

# Decisiones (ADR)

Cada decisión relevante es un archivo `decisions/NNNN-titulo.md` con este formato:

```markdown
---
tipo: adr
estado: propuesta   # propuesta | aceptada | rechazada | reemplazada
fecha: YYYY-MM-DD
tags: [decision]
---

# ADR-NNNN: <título>

## Contexto
## Decisión
## Consecuencias
```

`dashboard.base` agrupa los ADR por `estado`.

## Últimas decisiones
- [[0028-video-s3-por-defecto-bunny-con-permiso]] — vídeo en S3 por defecto; Bunny solo con permiso (aceptada, 2026-10-08)
- [[0029-feedback-de-navegacion-sin-loading-tsx]] — navegación sin `loading.tsx` y datos en paralelo con `/me` (aceptada, 2026-10-09)
- [[0030-portada-por-bloques-json-validado]] — portada editable como bloques de JSON validado, sin HTML/CSS de usuario (aceptada, 2026-10-09)
- [[0031-modo-mantenimiento-por-institucion]] — mantenimiento por institución con bypass por permiso, 503 en la API y retención de plataforma (aceptada, 2026-10-09)

Volver a [[00-index]].
