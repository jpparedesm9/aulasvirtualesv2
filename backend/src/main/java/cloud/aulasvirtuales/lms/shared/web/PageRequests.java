package cloud.aulasvirtuales.lms.shared.web;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

/**
 * Class: PageRequests
 *
 * Building of {@link PageRequest} from user parameters: page >= 0 and 1 <= size <= {@link #MAX_SIZE}. It prevents a
 * client from asking for negative or huge pages.
 */
public final class PageRequests {

    public static final int MAX_SIZE = 200;

    private PageRequests() { }

    /**
     * Function: of
     *
     * Parameters:
     *
     *    page - Requested page number; less than 0 is treated as 0.
     *    size - Requested size; bounded to the range 1 to {@link #MAX_SIZE}.
     *    sort - Sort order.
     *
     * Returns:
     *
     *    The already sanitized page request.
     */
    public static PageRequest of(int page, int size, Sort sort) {
        return PageRequest.of(Math.max(0, page), Math.max(1, Math.min(size, MAX_SIZE)), sort);
    }
}
