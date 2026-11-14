package cloud.aulasvirtuales.lms.material;

/**
 * Bytes que otro módulo guarda en el almacén por cuenta de la institución actual y que no son assets (p. ej. la versión descomprimida de
 * los paquetes SCORM): se suman al uso de la cuota de archivos ({@link QuotaView#fileBytesUsed()}). Se llama dentro de la transacción
 * de la cuota, con la institución en el contexto.
 */
public interface ExtraFileUsage {
    long bytesInUse();
}
