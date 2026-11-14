/**
 * Notas de actividades: solo la API. Cada actividad calificable (la tarea; más adelante el cuestionario) implementa
 * {@link cloud.aulasvirtuales.lms.grading.ActivityGradeSource}, y {@link cloud.aulasvirtuales.lms.grading.ActivityGrades} las une para quien
 * lee notas (el calificador y los certificados); {@link cloud.aulasvirtuales.lms.grading.AttemptGrades} es la función pura de la nota
 * entre intentos que comparten cuestionarios y SCORM. No depende de ningún otro módulo de la aplicación salvo {@code material.ItemKind}.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Notas de actividades")
package cloud.aulasvirtuales.lms.grading;
