package cloud.aulasvirtuales.lms.shared.web;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

/** Construcción de {@link PageRequest} a partir de parámetros de usuario: página >= 0 y 1 <= tamaño <= 200. */
public final class PageRequests {

    public static final int MAX_SIZE = 200;

    private PageRequests() { }

    public static PageRequest of(int page, int size, Sort sort) {
        return PageRequest.of(Math.max(0, page), Math.max(1, Math.min(size, MAX_SIZE)), sort);
    }
}
