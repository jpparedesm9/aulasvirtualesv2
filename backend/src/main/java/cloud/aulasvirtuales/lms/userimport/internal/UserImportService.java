package cloud.aulasvirtuales.lms.userimport.internal;

import cloud.aulasvirtuales.lms.identity.UserSlotGuard;
import cloud.aulasvirtuales.lms.userimport.internal.RowValidator.Outcome;
import cloud.aulasvirtuales.lms.userimport.internal.RowValidator.RowCheck;
import cloud.aulasvirtuales.lms.userimport.internal.UserCsv.ParsedFile;
import cloud.aulasvirtuales.lms.userimport.internal.UserCsv.ParsedRow;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Carga masiva de usuarios: la vista previa (síncrona, sin escribir nada) con el validador único {@link RowValidator}. */
@Service
public class UserImportService {

    /** Una fila de la vista previa; {@code problems} y {@code notes} son claves ({@code userImport.problems.<clave>} en la interfaz). */
    public record PreviewRow(int line, String email, String username, Outcome outcome, List<String> problems, List<String> notes) { }

    /**
     * {@code newAccounts}/{@code existingAccounts}: personas con al menos una fila sin error (las que la carga creará o usará);
     * {@code assignments}: cohortes y matrículas de las filas sin error; {@code freeSeats}: cupos libres del plan ahora mismo
     * ({@code null} = sin tope); {@code fits}: las cuentas nuevas caben en esos cupos.
     */
    public record Summary(int newAccounts, int existingAccounts, int assignments, int errorRows, Integer freeSeats, boolean fits) { }

    public record Preview(List<PreviewRow> rows, Summary summary) { }

    private final RowValidator validator;
    private final ObjectProvider<UserSlotGuard> slots;

    public UserImportService(RowValidator validator, ObjectProvider<UserSlotGuard> slots) {
        this.validator = validator;
        this.slots = slots;
    }

    /** Lee y valida el archivo en una sola transacción de lectura; {@code IMPORT_FILE_INVALID} si no se puede leer. */
    @Transactional(readOnly = true)
    public Preview preview(byte[] csv) {
        ParsedFile file = UserCsv.parse(csv);
        List<RowCheck> checks = validator.validate(file.rows());
        Map<Integer, String> emailByLine = new HashMap<>();
        for (ParsedRow r : file.rows()) emailByLine.put(r.line(), r.email());
        List<PreviewRow> rows = checks.stream()
                .map(c -> new PreviewRow(c.line(), emailByLine.get(c.line()), c.username(), c.outcome(), c.problems(), c.notes())).toList();
        return new Preview(rows, summarize(checks));
    }

    private Summary summarize(List<RowCheck> checks) {
        Set<String> created = new HashSet<>();
        Set<String> existing = new HashSet<>();
        int assignments = 0;
        int errorRows = 0;
        for (RowCheck c : checks) {
            switch (c.outcome()) {
                case ERROR -> errorRows++;
                case CREATE -> created.add(c.emailKey());
                case EXISTING -> existing.add(c.emailKey());
            }
            if (c.plan() != null) {
                if (c.plan().cohortId() != null) assignments++;
                if (c.plan().courseId() != null) assignments++;
            }
        }
        UserSlotGuard guard = slots.getIfAvailable();
        OptionalInt free = guard == null ? OptionalInt.empty() : guard.freeSeats();
        Integer freeSeats = free.isPresent() ? free.getAsInt() : null;
        return new Summary(created.size(), existing.size(), assignments, errorRows, freeSeats, freeSeats == null || created.size() <= freeSeats);
    }
}
