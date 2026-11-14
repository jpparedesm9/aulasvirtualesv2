/**
 * Contenido SCORM 1.2 y 2004: la actividad con su paquete vigente (el {@code .zip} como asset {@code SCORM_PACKAGE} y su versión
 * descomprimida en R2 bajo {@code t/<tenant>/scorm/<packageId>/}), el árbol de módulos, los intentos y el seguimiento por módulo
 * ({@code cmi}). El contenido lo sirve el Worker de contenido con un token firmado; el backend solo firma, guarda el seguimiento y calcula
 * la nota al pedirla. Su nota llega al calificador por el puerto común de notas de actividades ({@code grading.ActivityGradeSource}).
 *
 * <p>API pública: solo los eventos {@link cloud.aulasvirtuales.lms.scorm.ScormGradeChanged} y
 * {@link cloud.aulasvirtuales.lms.scorm.ScormAttemptFinished}. Puede usar {@code grading}, {@code material}, {@code storage},
 * {@code catalog}, {@code enrollment}, {@code access}, {@code calendar} y {@code shared} (y {@code tenancy} solo para recorrer las
 * instituciones en sus trabajos programados, como el resto de módulos, e {@code identity} solo para el nombre de quien juega,
 * {@code cmi.core.student_name}/{@code cmi.learner_name}); no importa {@code gradebook},
 * {@code certificate} ni {@code quiz}.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Contenido SCORM")
package cloud.aulasvirtuales.lms.scorm;
