package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/** Consultas del material para otros módulos. */
public interface Materials {
    /** ¿Puede el usuario actual editar el material del curso ({@code course:update} en su nodo)? */
    boolean canEdit(UUID courseId);
    /** ¿Puede el usuario actual ver el material publicado del curso? */
    boolean canView(UUID courseId);
    /** Cuota efectiva y uso de archivos de la institución actual. */
    QuotaView quota();
}
