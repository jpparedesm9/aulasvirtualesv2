package cloud.aulasvirtuales.lms.media;

/** Video state. A YouTube video is born READY; uploaded ones start in CREATED and end in READY or FAILED. */
public enum VideoStatus { CREATED, UPLOADING, PROCESSING, READY, FAILED }
