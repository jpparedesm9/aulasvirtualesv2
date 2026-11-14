package cloud.aulasvirtuales.lms.material;

/**
 * La regla «vivo» de {@code Publication.live} como SQL, para los módulos de actividades que arman en una sola consulta las columnas
 * del calificador ({@code grading.ActivityGradeSource}): una sola copia, la de {@code material}.
 */
public final class LiveSql {

    private LiveSql() { }

    /**
     * El ítem y su sección son visibles para los estudiantes ahora. Contrato de la consulta: la sección tiene el alias {@code s}
     * ({@code course_section}), el ítem el alias {@code i} ({@code course_item}) y el parámetro nombrado {@code :now} lleva la hora.
     */
    public static final String LIVE = """
            ((s.status = 'PUBLISHED' OR (s.status = 'SCHEDULED' AND s.publish_at <= :now))
             AND (i.status = 'PUBLISHED' OR (i.status = 'SCHEDULED' AND i.publish_at <= :now)))""";
}
