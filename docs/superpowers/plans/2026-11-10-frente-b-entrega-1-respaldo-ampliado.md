# Frente B, entrega 1: respaldo ampliado — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** El respaldo de la institución incluye el avance de los estudiantes y las entregas de tareas con su nota y sus archivos, de modo que restaurar un respaldo los devuelve.

**Architecture:** El respaldo nativo (ADR-0024) se arma con una lista explícita de tablas: cada módulo publica un `BackupContributor` con sus `BackupTable`. Esta entrega registra tres tablas en los contribuyentes que ya existen y quita el filtro que hoy deja fuera los archivos de las entregas. No hay migración, ni tabla nueva, ni cambio de formato del paquete.

**Tech Stack:** Spring Boot 4 / Java 21 (módulos `material`, `assignment`, `storage`, `backup`), PostgreSQL 17 con RLS, pruebas de flujo con Testcontainers; textos en `frontend/messages/{es,en}.json`.

**Spec:** `docs/superpowers/specs/2026-11-10-frente-b-administracion-escolar-diseno.md` (§7 y §8, entrega 1). Decisión: `memory/decisions/0106-paralelo-como-grupo-del-curso-periodo-y-permiso-de-calificar.md`.

## Global Constraints

- **Sin migración.** Ninguna tabla ni columna nueva; `FORMAT_VERSION` del paquete no cambia.
- **Un respaldo anterior a este cambio se sigue pudiendo restaurar**: las tablas que no trae quedan vacías, con el aviso que el motor ya emite («table X not present in the backup (left empty)»).
- **Los archivos de las entregas viajan como el resto de archivos**: su fila de `asset` siempre; su contenido solo con `includeFiles` y dentro del tope de tamaño actual.
- **Siguen fuera del respaldo**, sin tocar: foro (`forum_*`), insignias (`badge_award`, `activity_mark`), avisos, cobros.
- Código, comentarios, nombres de prueba y commits en español, como el resto del repositorio. Commits convencionales.
- Todo texto de interfaz va en `frontend/messages/es.json` **y** `en.json`.
- Backend: `cd backend && ./mvnw -B test -Dtest=<Clase>`. Frontend: Node 24 (`export PATH="$HOME/.nvm/versions/node/v24.14.0/bin:$PATH"`), `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build`. Ningún límite de `frontend/scripts/check-bundle.mjs` sube.
- Nunca `git stash`. Commit solo en la rama de trabajo; sin push.

## Review Focus

1. **Paquete anterior al cambio** (sin `item_progress.ndjson` ni las dos tablas de entregas): la restauración termina `COMPLETED`, avisa por cada tabla ausente y no falla por claves foráneas. Prueba en la Tarea 3.
2. **Respaldo sin archivos restaurado en la misma institución**: las filas de `asset` de las entregas vuelven y siguen apuntando a objetos que existen; el estudiante ve su archivo en la entrega. Prueba en la Tarea 2.
3. **Entrega calificada cuyo calificador ya no existe en el paquete** (`graded_by` apunta a un usuario borrado antes del respaldo): la columna es `ON DELETE SET NULL`, así que el paquete trae `null` y la restauración no falla. Prueba en la Tarea 2.
4. **Avance de un usuario que ya no existe** (`item_progress.user_id` no tiene clave foránea): la fila se respalda y se restaura tal cual, sin error. Prueba en la Tarea 1.
5. **Tabla de avance grande:** el volcado y la restauración no deben cargar la tabla entera en memoria. No lleva prueba: en la Tarea 1 se lee `BackupEngine` y se anota en el informe cómo recorre las filas; si las acumula en memoria, se reporta como preocupación en vez de arreglarlo aquí.

---

### Task 1: El avance entra en el respaldo

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialBackupContributor.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/backup/internal/BackupFlowTest.java` (lista `excluded` de `everyTenantTableIsEitherBackedUpOrExplicitlyExcluded`)
- Test (crear): `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/ProgressBackupTest.java`

**Interfaces:**
- Consumes: `BackupTable.of(String name, String orderBy)` (`shared/backup/BackupTable.java`); la clase de apoyo `MaterialFlowSupport` que usa `ProgressFlowTest` (ayudantes `section`, `publishSection`, `link`, `publishItem`, campos `api`, `student`, `courseId`); `POST /api/tenant/backups` y `POST /api/tenant/backups/{id}/restore` con `{"confirm":"<slug>"}`, como en `AssignmentBackupTest`.
- Produces: `item_progress` registrada en el contribuyente de orden 70, **después** de `course_item` (su clave foránea).

- [ ] **Step 1: Prueba que falla.** `ProgressBackupTest extends MaterialFlowSupport`, con una sección y un ítem de enlace publicados como en `ProgressFlowTest.content()`. Si la clase de apoyo no expone el token de administrador o el `slug` de la institución, se añaden a la clase de apoyo con los mismos nombres que en `AssignmentFlowSupport` (`admin`, `t`).

```java
@Test
void restoreBringsBackTheProgressOfEachStudent() {
    assertThat(api.post(student, base() + "/items/" + linkItem + "/progress/complete", "{}")).hasStatusOk();
    assertThat(TenantApi.<Integer>json(api.get(student, base() + "/progress"), "$.course.done")).isEqualTo(1);
    String backupId = backup(false);                                   // POST /api/tenant/backups {"includeFiles":false} → 202, $.id
    assertThat(api.delete(student, base() + "/items/" + linkItem + "/progress/complete")).hasStatusOk();   // se pierde después del respaldo
    restore(backupId);                                                 // POST …/restore → 202 y el trabajo queda COMPLETED
    String studentAfter = api.login(/* usuario y clave del estudiante de la clase de apoyo */);
    assertThat(TenantApi.<Integer>json(api.get(studentAfter, base() + "/progress"), "$.course.done")).isEqualTo(1);
    assertThat(count("item_progress WHERE completed_at IS NOT NULL")).isEqualTo(1);
}

@Test
void progressOfAUserThatNoLongerExistsIsCarriedAsIs() {
    // fila de avance con un user_id que no está en app_user (la columna no tiene clave foránea)
    tenantSql(j -> j.update("INSERT INTO item_progress (tenant_id, user_id, item_id, course_id) VALUES (?, ?, ?::uuid, ?::uuid)",
            t.tenantId(), UUID.randomUUID(), linkItem, courseId));
    String backupId = backup(false);
    restore(backupId);
    assertThat(count("item_progress")).isEqualTo(1);
}
```

- [ ] **Step 2:** Run `cd backend && ./mvnw -B test -Dtest=ProgressBackupTest` → FAIL (tras restaurar, `$.course.done` es 0 y `item_progress` queda vacía: hoy la tabla se borra en cascada con `course_item` y no vuelve).
- [ ] **Step 3: Implementar.** En `MaterialBackupContributor.tables()` añadir, al final de la lista, `BackupTable.of("item_progress", "t.course_id, t.user_id, t.item_id")`. Actualizar el comentario de la clase (ya no dice que el avance queda fuera). En `BackupFlowTest`, quitar `"item_progress"` y su comentario de la lista `excluded`.
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='ProgressBackupTest,BackupFlowTest,ProgressFlowTest'` → PASS.
- [ ] **Step 5:** Leer `BackupEngine` (volcado y `restoreTable`) y anotar en el informe si recorre las filas en flujo o las acumula en memoria (Review Focus 5). No se cambia aquí.
- [ ] **Step 6: Commit** `feat(respaldo): el avance de los estudiantes entra en el respaldo de la institución`

---

### Task 2: Las entregas, su nota y sus archivos entran en el respaldo

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/assignment/internal/AssignmentBackupContributor.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/StorageBackupContributor.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/backup/internal/BackupFlowTest.java` (lista `excluded`)
- Test (reescribir): `backend/src/test/java/cloud/aulasvirtuales/lms/assignment/internal/web/AssignmentBackupTest.java`

**Interfaces:**
- Consumes: `AssignmentFlowSupport` (`published(cfg)`, `uploadFile(token, item, nombre)`, `submit(token, item, texto, enlace, archivos)`, `assignment(item)`, `directAsset(...)`, campos `admin`, `teacher`, `student`, `studentId`, `teacherId`, `t`, `storage`); calificar: `PUT {assignment(item)}/submissions/{userId}/grade` con `{"points":…,"feedback":"…"}`; detalle de una entrega: `GET {assignment(item)}/submissions/{userId}`.
- Produces: `assignment_submission` y `assignment_submission_file` registradas en el contribuyente de orden 75, en ese orden y después de `assignment_activity`; `asset` sin filtro de filas (se elimina `StorageBackupContributor.ASSET_FILTER`).

Las dos mitades van en la misma tarea a propósito: registrar `assignment_submission_file` sin respaldar las filas de `asset` a las que apunta rompería la restauración por clave foránea.

- [ ] **Step 1: Reescribir las dos pruebas** (el comentario de la clase pasa a «El respaldo conserva la configuración de la tarea, las entregas con su nota y sus archivos»).

```java
@Test
void restoreBringsBackSubmissionsWithTheirGradeAndFiles() {
    String item = published(cfg());                                   // con maxPoints 10
    String file = uploadFile(student, item, "informe.pdf");
    assertThat(submit(student, item, "mi entrega", null, List.of(file))).hasStatusOk();
    assertThat(api.put(teacher, assignment(item) + "/submissions/" + studentId + "/grade",
            "{\"points\":8.5,\"feedback\":\"Buen trabajo\"}")).hasStatusOk();
    String backupId = backup(false);
    // se destroza después del respaldo: otra nota y otro texto
    assertThat(api.put(teacher, assignment(item) + "/submissions/" + studentId + "/grade", "{\"points\":2,\"feedback\":\"x\"}")).hasStatusOk();
    restore(backupId);
    String teacherAfter = api.login("profe", "ClaveUser123");
    var detail = api.get(teacherAfter, assignment(item) + "/submissions/" + studentId);
    assertThat(detail).hasStatusOk();
    // la nota, la retroalimentación, el texto y el archivo de antes del destrozo
    assertThat(new BigDecimal(String.valueOf(TenantApi.<Object>json(detail, "$.submission.points")))).isEqualByComparingTo("8.5");
    assertThat(TenantApi.body(detail)).contains("Buen trabajo").contains("mi entrega").contains("informe.pdf");
    assertThat(count("assignment_submission")).isEqualTo(1);
    assertThat(count("assignment_submission_file")).isEqualTo(1);
    assertThat(count("asset WHERE purpose = 'ASSIGNMENT_SUBMISSION'")).isEqualTo(1);
}

@Test
void backupWithFilesCarriesSubmissionFilesToo() throws Exception {
    String item = published(cfg());
    String submissionAsset = uploadFile(student, item, "informe.pdf");
    assertThat(submit(student, item, null, null, List.of(submissionAsset))).hasStatusOk();
    String material = directAsset(teacherId, "guia.pdf", AssetPurpose.COURSE_MATERIAL).toString();
    String backupId = backup(true);
    Map<String, String> zip = zipEntries(backupId);
    assertThat(zip.get("data/asset.ndjson")).contains(material).contains(submissionAsset);
    assertThat(zip).containsKey("files/" + material).containsKey("files/" + submissionAsset);
    assertThat(zip).containsKey("data/assignment_submission.ndjson").containsKey("data/assignment_submission_file.ndjson");
    restore(backupId);
    assertThat(count("asset WHERE purpose = 'ASSIGNMENT_SUBMISSION'")).isEqualTo(1);
    assertThat(count("assignment_submission_file")).isEqualTo(1);
}

@Test
void aGradeWhoseGraderWasDeletedBeforeTheBackupIsRestoredWithoutGrader() {
    // entrega calificada; se borra la cuenta de quien calificó (graded_by es ON DELETE SET NULL); respaldo; restauración
    // → COMPLETED, la entrega conserva points y feedback, graded_by IS NULL
}
```

Los ayudantes `backup(boolean includeFiles)` y `restore(String backupId)` se extraen en esta clase a partir del código que hoy repiten las dos pruebas (crear, esperar `202`, leer `$.id`; restaurar con `confirm` y comprobar `COMPLETED`). La ruta exacta de los campos del detalle (`$.submission.points` y similares) se toma de `GradingFlowTest`; si difiere, se usa la real.

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=AssignmentBackupTest` → FAIL (las entregas no vuelven; el paquete no trae sus tablas ni sus archivos).
- [ ] **Step 3: Implementar.**
  - `AssignmentBackupContributor.tables()`: `assignment_activity` (como hoy), `BackupTable.of("assignment_submission", "t.item_id, t.user_id")`, `BackupTable.of("assignment_submission_file", "t.submission_id, t.position")`. Actualizar el comentario de la clase.
  - `StorageBackupContributor`: quitar `ASSET_FILTER` y `.withRowFilter(...)`; el comentario de la clase deja de decir que las entregas quedan fuera. `BackupTable.withRowFilter` se conserva (es parte del contrato de `BackupTable`), aunque quede sin uso.
  - `BackupFlowTest`: quitar `"assignment_submission"` y `"assignment_submission_file"` de `excluded`.
- [ ] **Step 4:** Run `./mvnw -B test -Dtest='AssignmentBackupTest,BackupFlowTest,AssignmentCleanupTest,GradingFlowTest,SubmissionFlowTest'` → PASS. Si `AssignmentCleanupTest` u otra prueba daba por hecho que el respaldo excluye las entregas, se ajusta su expectativa y se anota en el informe.
- [ ] **Step 5: Commit** `feat(respaldo): las entregas con su nota y sus archivos entran en el respaldo de la institución`

---

### Task 3: Paquetes anteriores y restauración sin archivos

**Files:**
- Test (modificar): `backend/src/test/java/cloud/aulasvirtuales/lms/assignment/internal/web/AssignmentBackupTest.java`
- Modify (solo si una prueba lo exige): `backend/src/main/java/cloud/aulasvirtuales/lms/backup/internal/BackupEngine.java`

**Interfaces:**
- Consumes: el patrón de `BackupFlowTest.tamperedDataFailsIntegrityCheckAndRollsBackCompletely` para reescribir un ZIP guardado en el almacenamiento de pruebas (`storage.bytes(...)`, `storage.put(...)` o el método equivalente que ya use esa prueba); `GET /api/tenant/backups/{id}` devuelve el trabajo con sus avisos.

- [ ] **Step 1: Pruebas.**

```java
@Test
void aPackageFromBeforeThisChangeStillRestoresAndWarnsAboutTheMissingTables() throws Exception {
    // entrega + avance; respaldo; se reescribe el ZIP quitando data/item_progress.ndjson, data/assignment_submission.ndjson
    // y data/assignment_submission_file.ndjson y sus tres entradas de manifest.tables (así era un paquete anterior)
    // restaurar → 202 y COMPLETED; los avisos del trabajo nombran las tres tablas («not present in the backup»)
    // count de las tres tablas == 0; assignment_activity == 1
}

@Test
void restoringWithoutFilesInTheSameInstitutionKeepsTheSubmissionFileReachable() {
    // entrega con archivo; respaldo con includeFiles=false; restaurar
    // la fila de asset vuelve con la MISMA storage_key y el objeto sigue en el almacenamiento (storage.bytes(key) no falla)
    // el detalle de la entrega para el docente sigue listando «informe.pdf»
}
```

Si el manifiesto lleva una suma de comprobación global que impide quitar entradas, la primera prueba construye el paquete «antiguo» de la forma que ya use `BackupFlowTest` para sus paquetes alterados y lo dice en el informe.

- [ ] **Step 2:** Run `./mvnw -B test -Dtest=AssignmentBackupTest` → se espera PASS sin tocar código de producción (el motor ya trata las tablas ausentes y no borra objetos al restaurar). Si alguna falla, es un defecto real: se corrige en `BackupEngine` con el cambio mínimo y se describe en el informe.
- [ ] **Step 3:** Run `./mvnw -B test -Dtest='*Backup*Test'` → PASS.
- [ ] **Step 4: Commit** `test(respaldo): paquetes anteriores al cambio y restauración sin archivos`

---

### Task 4: Textos, documentación y memoria

**Files:**
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (espacio `backups`: `createBody`, `includeFilesHelp`)
- Modify: las pruebas de `frontend/src/app/tenant/(app)/admin/backups/` que afirmen esos textos, si las hay
- Modify: `docs/deploy.md` (sección 7, «Matrícula y respaldos»)
- Modify: `CHANGELOG.md` («Sin publicar»)
- Modify: `memory/knowledge/matricula-moodle-vs-plataforma.md`, `memory/context/estado-actual.md`, `memory/tasks/backlog.md`

- [ ] **Step 1: Textos.**
  - `backups.createBody` (es): «Incluye usuarios, roles, cursos, matrículas, cohortes, tema, el avance de los estudiantes y las entregas de tareas con su nota. No incluye el foro ni las insignias. El paquete se guarda en el almacenamiento S3.»
  - `backups.createBody` (en): "Includes users, roles, courses, enrolments, cohorts, theme, student progress and assignment submissions with their grades. It does not include the forum or badges. The package is stored in S3 storage."
  - `backups.includeFilesHelp` (es): «Aumenta el tamaño del paquete. Incluye también los archivos que entregaron los estudiantes. Sin esto se guardan solo los datos de los archivos.»
  - `backups.includeFilesHelp` (en): "Makes the package larger. It also includes the files students submitted. Without it, only file metadata is saved."
- [ ] **Step 2:** Run `cd frontend && pnpm test src/app/tenant/\(app\)/admin/backups && pnpm typecheck && pnpm lint` → PASS (ajustar las pruebas que fijen el texto anterior).
- [ ] **Step 3: `docs/deploy.md`.** En la sección de respaldos por institución, un párrafo: desde esta versión el paquete trae `item_progress`, `assignment_submission` y `assignment_submission_file`; los archivos de entregas viajan solo con «incluir archivos»; un paquete anterior se restaura dejando esas tablas vacías; sin migración, el despliegue no pide pasos extra.
- [ ] **Step 4: `CHANGELOG.md`**, bajo «Sin publicar»: `- backend: el respaldo de la institución incluye el avance de los estudiantes y las entregas de tareas con su nota y sus archivos (sin migración).`
- [ ] **Step 5: Memoria** (vault de Obsidian: conservar las propiedades del encabezado y los `[[enlaces]]`). En `matricula-moodle-vs-plataforma.md`, tabla «Respaldo»: una fila «Datos de actividad del estudiante (avance, entregas y notas) | ✅ | Desde el frente B; el foro y las insignias siguen fuera». En `estado-actual.md`, en la sección del frente B: entrega 1 implementada en la rama, sin desplegar. En `backlog.md`: marcar la entrega 1.
- [ ] **Step 6:** Run `cd frontend && pnpm test && pnpm build` → PASS. Run `cd backend && ./mvnw -B test` → PASS (suite completa, es la última tarea).
- [ ] **Step 7: Commit** `docs(respaldo): textos, runbook y memoria del respaldo ampliado`

---

## Orden y dependencias

1 y 2 son independientes entre sí; 3 necesita las dos; 4 cierra. Se ejecutan en ese orden.
