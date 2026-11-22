package cloud.aulasvirtuales.lms.access;

/**
 * Class: ScopeLevels
 *
 * Niveles del árbol de contextos ({@code scope_node.level}), como los contextos de Moodle (los números coinciden con los de Moodle).
 * La raíz de cada institución es SYSTEM; bajo ella cuelgan las categorías y, bajo estas, los cursos.
 *
 * Constants:
 *
 *    SYSTEM   - Raíz de la institución.
 *    CATEGORY - Categoría de cursos.
 *    COURSE   - Curso.
 */
public final class ScopeLevels {
    private ScopeLevels() { }
    public static final short SYSTEM = 10;
    public static final short CATEGORY = 40;
    public static final short COURSE = 50;
}
