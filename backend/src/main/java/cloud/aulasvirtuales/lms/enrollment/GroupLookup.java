package cloud.aulasvirtuales.lms.enrollment;

import java.util.UUID;

/**
 * Class: GroupLookup
 *
 * Resultado de buscar un paralelo de un curso por su referencia ({@link Roster#resolveGroup}). Con {@code problem} nulo,
 * {@code groupId} es el paralelo; si no, {@code groupId} es nulo y {@code problem} es {@link #NOT_FOUND}.
 */
public record GroupLookup(UUID groupId, String problem) {
    /**
     * Constant: NOT_FOUND
     *
     * El mismo motivo que da la importación de matrículas del curso cuando no encuentra el paralelo.
     */
    public static final String NOT_FOUND = "group-not-found";

    public static GroupLookup found(UUID groupId) { return new GroupLookup(groupId, null); }
    public static GroupLookup notFound() { return new GroupLookup(null, NOT_FOUND); }
}
