package cloud.aulasvirtuales.lms.media;

/** Resultado de pedir el análisis: lo que el servicio aceptó (202). */
public record AnalysisRequested(int arev, String status) { }
