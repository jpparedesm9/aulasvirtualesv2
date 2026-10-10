package cloud.aulasvirtuales.lms.ai;

/** Qué secciones tienen modelo primario activo y proveedor con credenciales. */
public record AiStatus(boolean teacher, boolean student, boolean embedding) { }
