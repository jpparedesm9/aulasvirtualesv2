---
tipo: adr
estado: aceptada
fecha: 2026-10-07
tags: [decision, almacenamiento, s3, bunny, regla-de-proyecto]
---

# ADR-0025: Regla de proyecto — ningún archivo vive en la plataforma; todo en S3, salvo vídeos en bunny.net

## Contexto
Los contenedores del backend son efímeros y se escalan horizontalmente ([[0017-almacenamiento-s3]]). Moodle guarda todo en `moodledata` (disco compartido), justo lo que aquí queremos evitar. La decisión del producto es explícita y debe quedar como **regla permanente**.

## Decisión
1. **Ningún archivo se guarda en la plataforma** (ni en el disco del servidor ni en la base de datos como `bytea`): todo contenido binario — logos, documentos, entregas, adjuntos, **paquetes de respaldo** — se almacena en **S3** (R2/MinIO/GCS interop) vía el port `ObjectStorage`, con subida directa por URL prefirmada.
2. **Excepción: los vídeos** se almacenarán más adelante en **bunny.net** (Stream/Storage), no en S3. La plataforma guardará solo la referencia (`video id`, estado de procesamiento, URL firmada de reproducción). Aún no implementado: se decidirá el módulo (`media`) al llegar a contenido de curso.
3. Los ficheros temporales de trabajo (p. ej. armar un paquete de respaldo) son **efímeros**: viven en un directorio temporal del proceso y se borran al terminar; nunca son el almacenamiento definitivo.
4. Todo módulo que necesite almacenar archivos debe pasar por `Assets`/`ObjectStorage`; los tests usan MinIO o un `ObjectStorage` en memoria, nunca disco.

## Consecuencias
- Un contenedor puede morir en cualquier momento sin pérdida de datos de usuario.
- El respaldo de la institución cubre archivos de S3 (opcionalmente con su contenido) pero **no** los vídeos de Bunny: su copia de seguridad será una decisión del módulo de vídeo.
- Tareas de limpieza (assets `PENDING`, respaldos viejos) son responsabilidad de la aplicación porque S3 no tiene "disco local" que se limpie solo ([[backlog]]).

Relacionado: [[0017-almacenamiento-s3]] · [[0024-respaldo-nativo-institucion]] · [[decisions/README|ADR]]
