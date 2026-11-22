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
 * Imports Moodle questions (XML or GIFT) into the course bank (spec §10), in two steps. The preview reads the file (≤ 10 MiB and
 * ≤ 2000 questions: otherwise 422 {@code IMPORT_FILE_INVALID}), reports what is imported, what is skipped and what is simplified, and
 * stores the file with a 15-minute token belonging to whoever requested it; it writes nothing to the bank. Confirming re-reads that file
 * and creates the questions ({@code origin=IMPORT}), their categories (reusing those that already exist by name) and their images.
 * Everything requires {@code course:update} and a course that accepts writes. A token from another person, from another course or
 * nonexistent is 404; expired, 409 {@code CONFLICT} with {@code reason=expired}.
 */
@Service
public class ImportService {

    /** File cap (global constraints: "≤ 10 MiB"); Spring's multipart uses the same one. */
    public static final int MAX_BYTES = 10 * 1024 * 1024;

    static final String XML = "XML";
    static final String GIFT = "GIFT";

    /** Confirm a preview; {@code targetCategoryId}: the category for the questions the file does not place (null: "General"). */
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

    /** The report of what would be imported and its token. The format is decided by the extension ({@code .xml}, {@code .gift}, {@code .txt}) or the content. */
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
     * Deletes the expired imports of the institution in the context (database clock) and returns how many; the quiz periodic task
     * calls it so that the file of an abandoned preview does not linger in the database.
     */
    public int purgeExpired() {
        return Optional.ofNullable(tx.execute(s -> pending.purgeExpired())).orElse(0);
    }

    /**
     * Creates what the preview said would be imported. Three steps, like the bank copy: check the token (one transaction),
     * store the images outside a transaction (with the quota checked before each one) and write categories and questions and consume
     * the token (another one); if the write fails, the stored images are discarded.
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
        if (!pending.lock(token)) throw notFound();   // another confirmation of the same token already consumed it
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

    /** Known extension, or the content: starts with {@code <} (after BOM and whitespace) ⇒ XML; otherwise GIFT. */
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
