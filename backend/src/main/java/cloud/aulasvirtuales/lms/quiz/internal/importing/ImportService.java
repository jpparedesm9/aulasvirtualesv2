package cloud.aulasvirtuales.lms.quiz.internal.importing;

import cloud.aulasvirtuales.lms.quiz.internal.BankStore;
import cloud.aulasvirtuales.lms.quiz.internal.BankStore.Question;
import cloud.aulasvirtuales.lms.quiz.internal.QuestionImages;
import cloud.aulasvirtuales.lms.quiz.internal.QuizAccess;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: ImportService
 *
 * Importar preguntas de Moodle (XML o GIFT) al banco del curso (spec §10), en dos pasos. La vista previa lee el archivo (≤ 10 MiB y
 * ≤ 2000 preguntas: si no, 422 {@code IMPORT_FILE_INVALID}), informa qué se importa, qué se omite y qué se simplifica, y guarda el
 * archivo con un token de 15 minutos de quien la pidió; no escribe nada en el banco. Confirmar vuelve a leer ese archivo y crea las
 * preguntas ({@code origin=IMPORT}), sus categorías (reutiliza las que ya existen por nombre) y sus imágenes. Todo pide
 * {@code course:update} y un curso que admite escrituras. Un token de otra persona, de otro curso o inexistente es 404; vencido, 409
 * {@code CONFLICT} con {@code reason=expired}.
 */
@Service
public class ImportService {

    /** Tope del archivo (global constraints: «≤ 10 MiB»); el multipart de Spring usa el mismo. */
    public static final int MAX_BYTES = 10 * 1024 * 1024;

    static final String XML = "XML";
    static final String GIFT = "GIFT";

    /** Confirmar una vista previa; {@code targetCategoryId}: la categoría de las preguntas que el archivo no ubica (nulo: «General»). */
    public record Confirm(String token, UUID targetCategoryId) { }

    public record Imported(int imported, int categoriesCreated) { }

    private record Plan(UUID me, UUID token, String format, byte[] content) { }

    private final QuizAccess access;
    private final BankStore bank;
    private final QuestionImages images;
    private final ImportStore pending;
    private final TransactionTemplate tx;

    ImportService(QuizAccess access, BankStore bank, QuestionImages images, ImportStore pending, PlatformTransactionManager txManager) {
        this.access = access;
        this.bank = bank;
        this.images = images;
        this.pending = pending;
        this.tx = new TransactionTemplate(txManager);
    }

    /** El informe de lo que se importaría y su token. El formato lo deciden la extensión ({@code .xml}, {@code .gift}, {@code .txt}) o el contenido. */
    public ImportReport preview(UUID courseId, String filename, byte[] content) {
        UUID me = tx.execute(s -> {
            QuizAccess.Ctx ctx = access.requireEdit(courseId);
            ctx.course().requireWritable();
            return ctx.userId();
        });
        byte[] bytes = content == null ? new byte[0] : content;
        if (bytes.length > MAX_BYTES) throw ImportReport.fileInvalid("upload-too-large");
        String format = detect(filename, bytes);
        ImportReport report = ImportReport.of(format, parse(format, bytes));
        UUID token = tx.execute(s -> {
            pending.purge(me, courseId);
            return pending.insert(courseId, me, format, bytes);
        });
        return report.withToken(token.toString());
    }

    /**
     * Borra las importaciones vencidas de la institución del contexto (reloj de la base) y devuelve cuántas; la tarea periódica del
     * cuestionario la llama para que el archivo de una vista previa abandonada no se quede en la base.
     */
    public int purgeExpired() {
        return Optional.ofNullable(tx.execute(s -> pending.purgeExpired())).orElse(0);
    }

    /**
     * Crea lo que la vista previa dijo que se importaría. Tres pasos, como la copia del banco: comprobar el token (una transacción),
     * guardar las imágenes fuera de transacción (con la cuota antes de cada una) y escribir categorías y preguntas y consumir el token
     * (otra); si la escritura falla, las imágenes guardadas se descartan.
     */
    public Imported confirm(UUID courseId, Confirm body) {
        UUID target = body == null ? null : body.targetCategoryId();
        Plan plan = tx.execute(s -> {
            QuizAccess.Ctx ctx = access.requireEdit(courseId);
            ctx.course().requireWritable();
            UUID token = token(body);
            ImportStore.Pending p = pending.find(token)
                    .filter(x -> x.courseId().equals(courseId) && x.userId().equals(ctx.userId())).orElseThrow(ImportService::notFound);
            if (p.expired()) throw new DomainException(ErrorCode.CONFLICT).withProperty("reason", "expired");
            if (target != null) targetCategory(courseId, target);
            return new Plan(ctx.userId(), token, p.format(), p.content());
        });
        List<ImportedQuestion> questions = parse(plan.format(), plan.content()).stream().filter(ImportedQuestion::importable).toList();
        List<QuestionImages.NewImage> newImages = new ArrayList<>();
        questions.forEach(q -> q.images().forEach(i -> newImages.add(new QuestionImages.NewImage(i.filename(), i.contentType(), i.bytes()))));
        List<UUID> stored = images.storeAll(newImages, plan.me());
        try {
            return tx.execute(s -> write(courseId, plan.token(), target, plan.me(), questions, stored));
        } catch (RuntimeException e) {
            images.discard(stored);
            throw e;
        }
    }

    private Imported write(UUID courseId, UUID token, UUID target, UUID me, List<ImportedQuestion> questions, List<UUID> stored) {
        access.requireEdit(courseId).course().requireWritable();
        if (!pending.lock(token)) throw notFound();   // otra confirmación del mismo token ya la consumió
        bank.ensureGeneral(courseId);
        UUID fallback = target != null ? targetCategory(courseId, target) : bank.defaultCategory(courseId).orElseThrow();
        Map<String, UUID> categories = new HashMap<>();
        int created = 0;
        int next = 0;
        for (ImportedQuestion q : questions) {
            UUID category = fallback;
            if (q.category() != null) {
                category = categories.get(q.category());
                if (category == null) {
                    if (bank.insertCategoryIfAbsent(UUID.randomUUID(), courseId, q.category())) created++;
                    category = bank.categoryByName(courseId, q.category()).orElseThrow();
                    categories.put(q.category(), category);
                }
            }
            List<UUID> imageIds = List.copyOf(stored.subList(next, next + q.images().size()));
            next += q.images().size();
            bank.insertQuestion(new Question(UUID.randomUUID(), courseId, category, q.type(), q.name(), q.textMd(), imageIds,
                    q.defaultPoints(), q.generalFeedbackMd(), q.data(), 1, null, "IMPORT", null, null), me);
        }
        pending.delete(token);
        return new Imported(questions.size(), created);
    }

    private UUID targetCategory(UUID courseId, UUID categoryId) {
        return bank.category(categoryId).filter(c -> c.courseId().equals(courseId)).map(BankStore.Category::id)
                .orElseThrow(() -> new DomainException(ErrorCode.VALIDATION)
                        .withProperty("errors", List.of(Map.of("field", "targetCategoryId", "reason", "invalid"))));
    }

    /** Extensión conocida, o el contenido: empieza por {@code <} (tras BOM y espacios) ⇒ XML; si no, GIFT. */
    static String detect(String filename, byte[] content) {
        String name = filename == null ? "" : filename.strip().toLowerCase(Locale.ROOT);
        if (name.endsWith(".xml")) return XML;
        if (name.endsWith(".gift") || name.endsWith(".txt")) return GIFT;
        int i = content.length >= 3 && content[0] == (byte) 0xEF && content[1] == (byte) 0xBB && content[2] == (byte) 0xBF ? 3 : 0;
        while (i < content.length && Character.isWhitespace(content[i])) i++;
        return i < content.length && content[i] == '<' ? XML : GIFT;
    }

    private static List<ImportedQuestion> parse(String format, byte[] content) {
        return XML.equals(format) ? MoodleXmlParser.parse(content) : GiftParser.parse(content);
    }

    private static UUID token(Confirm body) {
        if (body == null || body.token() == null) throw notFound();
        try {
            return UUID.fromString(body.token().strip());
        } catch (IllegalArgumentException e) {
            throw notFound();
        }
    }

    private static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
