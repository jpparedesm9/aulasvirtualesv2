package cloud.aulasvirtuales.lms.shared.web;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

/**
 * Class: PageRequests
 *
 * Construcción de {@link PageRequest} a partir de parámetros de usuario: página >= 0 y 1 <= tamaño <= {@link #MAX_SIZE}. Evita que un
 * cliente pida páginas negativas o enormes.
 */
public final class PageRequests {

    public static final int MAX_SIZE = 200;

    private PageRequests() { }

    /**
     * Function: of
     *
     * Parameters:
     *
     *    page - Número de página pedido; menos de 0 se trata como 0.
     *    size - Tamaño pedido; se acota al rango de 1 a {@link #MAX_SIZE}.
     *    sort - Orden.
     *
     * Returns:
     *
     *    La petición de página ya saneada.
     */
    public static PageRequest of(int page, int size, Sort sort) {
        return PageRequest.of(Math.max(0, page), Math.max(1, Math.min(size, MAX_SIZE)), sort);
    }
}
