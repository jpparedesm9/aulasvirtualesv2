package cloud.aulasvirtuales.lms.enrollment;

import java.util.UUID;

/** Un paralelo de un curso, tal como lo ven otros módulos. */
public record GroupRef(UUID id, String name) { }
