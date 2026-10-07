package cloud.aulasvirtuales.lms.access;

/** Niveles del árbol de contextos ({@code scope_node.level}), como los contextos de Moodle. */
public final class ScopeLevels {
    private ScopeLevels() { }
    public static final short SYSTEM = 10;
    public static final short CATEGORY = 40;
    public static final short COURSE = 50;
}
