package cloud.aulasvirtuales.lms.forum.internal;

/**
 * Punto de extensión de {@link ForumAccess}: tras aplicar la regla R-c del curso y resolver el espacio, ¿puede quien pregunta ver
 * ESTE espacio? {@code false} ⇒ 404 (no revela el espacio). El muro siempre es visible; un espacio de actividad lo será solo si
 * su ítem del material lo es (Task 5, ver {@link ActivitySpaceVisibility}).
 *
 * <p>Contrato para las implementaciones: no capturar {@code DomainException} de otros módulos (se propaga tal cual), no abrir
 * transacciones propias y no escribir: se invoca dentro de la transacción del servicio que autoriza.
 */
@FunctionalInterface
public interface SpaceVisibility {

    /** Todo espacio es visible; para construir {@link ForumAccess} en pruebas que solo usan el muro. */
    SpaceVisibility ALWAYS = ctx -> true;

    /** @param ctx autorización ya resuelta (curso, usuario, espacio con su {@code kind} y permisos) */
    boolean visible(ForumAccess.Ctx ctx);
}
