package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.grading.AttemptGrades;
import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.PackageRow;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.ScoRow;
import cloud.aulasvirtuales.lms.scorm.internal.ScormActivityStore.Config;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ScoKind;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Lo que devuelve la API del personal: la actividad con su configuración y sus paquetes (vigente y reemplazo) con el índice. */
@Component
public class ScormViews {

    /** Actividad nueva: el id de su ítem. */
    public record Created(UUID itemId) { }

    /**
     * La actividad tal como la ve el personal. {@code available}: hay origen de contenido y clave ({@code ScormProperties#available}).
     * {@code current}: el paquete vigente; {@code replacement}: el reemplazo pendiente (en proceso o fallido), si lo hay.
     * {@code readOnly}: el periodo del curso está cerrado.
     */
    public record ActivityView(UUID itemId, UUID sectionId, String title, PublicationStatus status, boolean available, Settings settings,
                               PackageView current, PackageView replacement, int attemptsCount, boolean canEdit, boolean canGrade,
                               boolean readOnly) { }

    /** La configuración de la actividad. {@code maxAttempts} nulo = ilimitados. */
    public record Settings(Instant openAt, Instant closeAt, Integer maxAttempts, ScoreMethod scoreMethod, AttemptGrades.Method attemptMethod,
                           BigDecimal maxPoints, CompletionRule completion) {

        static Settings of(Config c) {
            return new Settings(c.openAt(), c.closeAt(), c.maxAttempts(), c.scoreMethod(), c.attemptMethod(), c.maxPoints(), c.completion());
        }
    }

    /**
     * Un paquete: {@code status} {@code PROCESSING}, {@code READY}, {@code FAILED} (con {@code failureReason}) o {@code UNAVAILABLE};
     * {@code version} {@code 1.2}/{@code 2004} (nula mientras procesa); {@code toc}: sus módulos en preorden (vacío si no está listo).
     */
    public record PackageView(UUID id, String status, String failureReason, String version, String title, long unzippedBytes, int fileCount,
                              Instant createdAt, Instant readyAt, List<TocNode> toc) { }

    /** Un nodo del índice: {@code SCO} (con seguimiento), {@code ASSET} o {@code FOLDER}; {@code parentId} nulo en la raíz. */
    public record TocNode(UUID id, UUID parentId, String title, ScoKind kind, int position) { }

    private final PackageStore packages;

    ScormViews(PackageStore packages) {
        this.packages = packages;
    }

    /** El paquete con su índice (solo si está {@code READY}: los demás no tienen módulos válidos). */
    @Transactional(readOnly = true)
    public PackageView packageView(PackageRow p) {
        List<TocNode> toc = "READY".equals(p.status())
                ? packages.scos(p.id()).stream().map(ScormViews::toc).toList()
                : List.of();
        return new PackageView(p.id(), p.status(), p.failureReason(), p.version() == null ? null : p.version().code(), p.title(),
                p.unzippedBytes(), p.fileCount(), p.createdAt(), p.readyAt(), toc);
    }

    private static TocNode toc(ScoRow s) {
        return new TocNode(s.id(), s.parentId(), s.title(), s.kind(), s.position());
    }
}
