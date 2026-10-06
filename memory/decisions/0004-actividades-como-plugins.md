---
tipo: adr
estado: propuesta
fecha: 2026-10-06
tags: [decision, moodle, arquitectura]
---

# ADR-0004: Actividades como SPI tipado (ActivityType)

## Contexto
Moodle integra actividades por convención de nombres y tabla polimórfica sin FK ([[moodle-actividades-contrato-core]]).

## Decisión
Interfaz `ActivityType` registrada vía Spring, manifiesto con capacidades (grupos, nota, finalización, calendario), config/contenido en `jsonb` con JSON Schema, eventos de dominio; en Next.js un registro de componentes por tipo. Detalle en [[moodle-actividad-como-plugin]].

## Consecuencias
Nuevos tipos sin tocar el core; coste: definir bien el SPI antes de las primeras actividades.

Relacionado: [[moodle-sintesis-nueva-plataforma]] · [[moodle-00-mapa]] · [[decisions/README|ADR]]
