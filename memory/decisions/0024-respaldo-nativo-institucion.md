---
tipo: adr
estado: aceptada
fecha: 2026-10-07
tags: [decision, backup, restore, s3, moodle]
---

# ADR-0024: Respaldo y restauración nativos de toda la institución, desde el inicio

## Contexto
Moodle permite respaldar y restaurar (`.mbz`, [[moodle-backup-restore-copia-cursos]]) y es una de las razones de confianza de sus usuarios. Pero su restore no escala (455–515 s para 1 506 usuarios, [[moodle-ejecucion-backup-restore]]), no tiene rollback ni reanudación y serializa objetos PHP del controlador. Requisito del producto: **cada institución puede respaldar toda su plataforma y restaurarla más adelante**, nativo desde la primera fase de dominio.

## Decisión
- Módulo `backup` con paquete **ZIP versionado en S3** (`manifest.json` + `data/<tabla>.ndjson` + `files/<assetId>` opcional), privado, nunca en el disco del servidor ([[0025-archivos-solo-en-s3-videos-bunny]]).
- **Contrato por módulo**: SPI `BackupContributor`/`BackupTable` (en `shared.backup`) — cada módulo declara sus tablas y el orden de inserción; **un test falla** si una tabla con `tenant_id` no está registrada ni explícitamente excluida. Es el equivalente del `backup/moodle2` de cada plugin, pero verificable.
- **Volcado genérico** con `to_jsonb` en una instantánea `REPEATABLE READ` de solo lectura; la RLS acota al tenant. **Restauración** genérica: una transacción que borra e inserta con `jsonb_populate_record` usando solo las columnas presentes (tolera migraciones posteriores), verifica filas y SHA-256 por tabla y revierte todo ante cualquier fallo.
- Los ids de `scope_node` (identidad global + `ltree`) se reasignan y los paths se recalculan; `tenant_id` se fuerza al destino y las claves S3 se revalidan/reescriben al prefijo del tenant (el paquete es entrada **no confiable**).
- Rechaza paquetes de una versión de esquema posterior a la de la app; acepta anteriores. Tope de bytes descomprimidos.
- Seguridad operativa: capability `backup:manage` (solo admin), confirmación escribiendo el slug, respaldo de seguridad `PRE_RESTORE` automático, una operación a la vez por institución (índice único parcial), trabajos asíncronos con estado (`PENDING/RUNNING/COMPLETED/FAILED`) y limpieza de los que se quedan colgados.
- Respaldos **programados** por política (intervalo, retención, con/sin archivos), con reclamo atómico en SQL.
- Importar un paquete de otra instalación: subida directa a S3 con URL prefirmada + validación del manifest.

## Consecuencias
- Un módulo nuevo con datos propios **debe** añadir su `BackupContributor` (lo exige el test de cobertura).
- Los secretos efímeros (refresh/reset) y la configuración del entorno (`tenant_domain`) quedan fuera por diseño.
- Limitaciones: restaurar en *otra institución de la misma BD* falla de forma atómica (UUID ya existentes); el paquete se arma en un fichero temporal efímero antes de subirlo (en Cloud Run consume memoria); sin respaldo/restauración **por curso** (ADR-0008 sigue pendiente), ni cifrado del paquete en reposo más allá del de S3 (el paquete contiene hashes de clave: bucket privado + URLs de 10 min).
- Los vídeos (Bunny) no entran en el paquete: se respaldan en su propio servicio ([[0025-archivos-solo-en-s3-videos-bunny]]).

Spec: `docs/superpowers/specs/2026-10-07-matricula-y-respaldos-diseno.md` §5. Relacionado: [[0008-export-clonado-curso]] · [[0013-multitenancy-rls]] · [[0017-almacenamiento-s3]] · [[decisions/README|ADR]]
