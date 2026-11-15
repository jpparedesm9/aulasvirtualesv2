---
tipo: adr
estado: aceptada
fecha: 2026-11-14
tags: [decision, respaldos, notificaciones, permisos]
---

# ADR-0120: un respaldo programado cae a «solo datos» si los archivos no caben en el tope

## Contexto

Un respaldo con archivos cuyo total supera `app.backup.max-archive-bytes` (2 GiB) fallaba entero con `BACKUP_INVALID` (`BackupEngine.dumpFiles`). En los **programados** eso dejaba a la institución sin ningún respaldo, en silencio y en cada ejecución, en cuanto los archivos (las entregas no las limita la cuota) pasaban el tope. Estaba en el [[backlog]] desde la entrega 1 del frente B (ver [[aprendizajes]], «Quitar un filtro de archivos mueve un tope»).

## Decisión

- **Programado:** si los archivos no caben, se descarta el paquete a medias y, en el mismo trabajo, se hace el respaldo **solo con los datos**; el trabajo termina `COMPLETED`.
  - Solo el caso del tope cae: el motor lanza `BackupEngine.FilesTooLargeException` (paquete, subclase de `DomainException` `BACKUP_INVALID` con el mismo mensaje). Cualquier otro fallo sigue fallando el trabajo.
  - Constancia veraz: `include_files` pasa a falso (la lista no dice «con archivos») y `stats.filesSkipped = {reason: "too-large", totalBytes, limitBytes}`. Es un objeto, no números sueltos, porque la ficha del respaldo pinta como «tabla» toda estadística numérica.
  - Aviso `backup.files-skipped` (campana y correo, **no obligatorio**: cada uno puede bajarlo a solo campana; se envía solo cuando un programado empieza a caer, no en cada ejecución mientras sigan sin caber), enlace `/admin/backups`, parámetros tamaño total y tope.
- **Manual:** sin cambios, falla pronto con el motivo (quien eligió archivos lo ve al momento). Restaurar e importar, sin cambios.
- **Destinatarios por permiso, no por rol:** se añade `Permissions.usersWithCapability(capability)` al API público de `access`: candidatos con asignación en la raíz y un rol que menciona la capability allí, filtrados por `has(...)` (respeta PROHIBIT). Así recibe el aviso un rol a medida con `backup:manage`, no solo `admin` (lo que hacen cobros y retiros con `usersWithRole("admin")`). No cuenta el rol implícito «Usuario».
- Frontend: la fila muestra «Sin archivos: superaban el tope de {tope}» bajo el estado y la ficha lo lleva en «Avisos».

## Consecuencias

- La institución siempre tiene al menos el respaldo de datos; los archivos siguen en el almacenamiento, fuera del paquete.
- Un aviso por racha: si el programado anterior ya cayó a «solo datos», el siguiente no avisa (con un intervalo de 1 h serían 24 correos al día). Si vuelven a caber y luego dejan de caber, se avisa de nuevo.
- `docs/deploy.md` §7 enmendado; la consulta previa de tamaños sigue siendo útil para avisar antes.
