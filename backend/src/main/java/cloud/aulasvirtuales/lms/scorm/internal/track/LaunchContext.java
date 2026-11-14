package cloud.aulasvirtuales.lms.scorm.internal.track;

/** Lo que la plataforma sabe al lanzar un módulo: quién, en qué modo, el tiempo acumulado y el {@code datafromlms}. */
public record LaunchContext(String learnerId, String learnerName, LaunchMode mode, long totalSeconds, String launchData) { }
