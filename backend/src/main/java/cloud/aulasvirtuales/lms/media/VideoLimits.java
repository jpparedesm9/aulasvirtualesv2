package cloud.aulasvirtuales.lms.media;

/**
 * Límite por vídeo de la institución actual, que define quien gestiona las cuotas (material). media lo consulta al aplicar el
 * tamaño real que informa Bunny (I-1: la firma TUS no fija el tamaño, así que lo declarado no basta) sin depender de material.
 */
public interface VideoLimits {
    /** Máximo efectivo por vídeo (institución > plataforma > fábrica), en bytes. */
    long maxVideoBytes();
}
