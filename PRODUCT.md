# Product

<!-- impeccable:product-schema 1 -->

## Platform

web

## Users
Instituciones educativas (colegios, institutos, academias; foco LatAm, español primero) que montan su propio campus virtual con subdominio y marca propios. Usuarios diarios: administradores de la institución, docentes (crean cursos, gestionan matrícula, calendario, tareas, foro) y alumnos (aula, comunidad, progreso, calendario). Existe además un superadmin de plataforma (portal aparte) que gestiona instituciones, planes, cobros e IA.

## Product Purpose
Plataforma de educación virtual multi-tenant. Cada institución crea su campus en minutos (nombre, color de marca, subdominio, plan gratuito) y enseña con aula + comunidad en un solo lugar. Éxito: una institución se registra, matricula a sus alumnos y los docentes dan clase sin depender de un administrador de sistemas.

## Positioning
Combina en un solo producto: aula y comunidad al estilo Skool (muro social como portada del curso, foro académico, gamificación), matrícula académica tipo Moodle pero más simple (cohortes, paralelos dentro del curso, periodos que dejan sus cursos en solo lectura al cerrarse, importación masiva de usuarios por CSV con su cohorte, cursos y paralelo, separada del cobro), campus multi-tenant listo en minutos y capas integradas de IA, vídeo por el borde de Cloudflare y cobros (PayPal, membresías, retiros).

## Operating Context
Monorepo: `backend/` Spring Boot 3 (Java 21) + PostgreSQL con RLS, `frontend/` Next.js 16 (BFF, i18n es/en, design system propio) desplegado en Cloudflare Workers, `media-worker/` para vídeo, `infra/` Docker/Caddy. Hosts: apex (landing de venta), `<slug>.` (campus de cada institución), `admin.` (portal superadmin tras Cloudflare Access). Despliegue en `docs/deploy.md`.

## Capabilities and Constraints
- Interfaz es/en con next-intl; español es la lengua base de la copia.
- Presupuesto de bundle estricto por ruta (`frontend/scripts/check-bundle.mjs`); el diseño no debe inflar JS (carga diferida con `React.lazy`).
- Existe un design system propio en el frontend; reutilizarlo antes de crear componentes.
- Dos superficies de naturaleza distinta: landing del apex (venta) y app de los campus/portal (tareas).
- Sin testimonios ni clientes inventados: solo contenido real (pendiente: fotos reales por segmento y testimonio con permiso).

## Evidence on Hand
Producción activa en `aulasvirtuales.cloud` con la institución de prueba `testing`. Memoria del proyecto y ADRs en `memory/`; especificaciones en `docs/superpowers/specs/`. No hay testimonios, fotos reales de clientes ni métricas públicas: no fabricarlos.

## Product Principles
1. La institución manda: la marca y el nombre de cada campus van por encima de la marca de plataforma.
2. Comunidad y aula son una sola experiencia, no dos productos pegados.
3. Académico y comercial se separan: matrícula no es cobro.
4. Simplicidad frente a Moodle: lo común en pocos clics, lo avanzado disponible.
5. Honestidad: nada de pruebas sociales ni cifras inventadas.

## Accessibility & Inclusion
WCAG AA como estándar requerido: operable por teclado, foco visible, contraste AA. Interfaz bilingüe es/en.
