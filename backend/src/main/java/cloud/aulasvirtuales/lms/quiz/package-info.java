/**
 * Cuestionarios: banco de preguntas por curso, el cuestionario como actividad del curso (casillas fijas o al azar, excepciones por
 * persona), intentos con la foto de cada pregunta, calificación automática y manual con historial que solo crece. Su nota llega al
 * calificador por el puerto común de notas de actividades ({@code grading.ActivityGradeSource}); este módulo no depende del calificador.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Cuestionarios")
package cloud.aulasvirtuales.lms.quiz;
