/**
 * Calificador: libro de notas por curso (bloques, categorías e ítems con suma o porcentaje), notas manuales y cualitativas,
 * exoneraciones, historial de cambios, cierre por bloque con fotos y plantilla de la institución. La nota de las actividades se lee del
 * puerto común de notas de actividades ({@code grading.ActivityGrades}); ningún módulo de actividades depende de este.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Calificador")
package cloud.aulasvirtuales.lms.gradebook;
