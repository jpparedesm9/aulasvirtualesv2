package cloud.aulasvirtuales.lms.media;

/** Estado del vídeo. Un vídeo de YouTube nace READY; los de Bunny recorren todos (fase 2, spec §5). */
public enum VideoStatus { CREATED, UPLOADING, PROCESSING, READY, FAILED }
