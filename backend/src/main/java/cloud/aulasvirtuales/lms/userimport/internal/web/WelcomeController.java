package cloud.aulasvirtuales.lms.userimport.internal.web;

import cloud.aulasvirtuales.lms.userimport.internal.WelcomeQueue;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** «Enviar bienvenida» desde la lista de usuarios: pone en la cola a las cuentas activas que nunca han entrado. */
@RestController
@RequestMapping("/api/tenant/users")
public class WelcomeController {

    public static final int MAX_USERS_PER_REQUEST = 500;

    public record SendWelcome(@NotNull(message = "{validation.required}")
                              @Size(min = 1, max = MAX_USERS_PER_REQUEST, message = "{validation.size}")
                              List<@NotNull(message = "{validation.required}") UUID> userIds) { }

    private final WelcomeQueue queue;

    public WelcomeController(WelcomeQueue queue) {
        this.queue = queue;
    }

    /** {@code {queued, skipped}}: las que quedan con su bienvenida en cola y las que se saltaron (no activas, ya entraron o no existen). */
    @PostMapping("/welcome")
    @PreAuthorize("@perm.has('users:manage')")
    public WelcomeQueue.Requested send(@Valid @RequestBody SendWelcome body) {
        return queue.requestWelcome(body.userIds());
    }
}
