package cloud.aulasvirtuales.lms.access;

/**
 * Class: ScopeLevels
 *
 * Levels of the context tree ({@code scope_node.level}), like Moodle's contexts (the numbers match Moodle's).
 * The root of each institution is SYSTEM; categories hang under it and courses under those.
 *
 * Constants:
 *
 *    SYSTEM   - Institution root.
 *    CATEGORY - Course category.
 *    COURSE   - Course.
 */
public final class ScopeLevels {
    private ScopeLevels() { }
    public static final short SYSTEM = 10;
    public static final short CATEGORY = 40;
    public static final short COURSE = 50;
}
