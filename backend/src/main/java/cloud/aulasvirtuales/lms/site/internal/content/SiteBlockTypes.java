package cloud.aulasvirtuales.lms.site.internal.content;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Catálogo cerrado de bloques (spec §4): tipo de bloque -> especificación de sus propiedades. */
public final class SiteBlockTypes {

    public static final Set<String> ICONS = Set.of("book-open", "users", "award", "clock", "shield-check", "video", "message-circle", "globe", "laptop",
            "calendar", "star", "heart", "lightbulb", "graduation-cap", "file-text", "check-circle");
    public static final Pattern YOUTUBE_ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    public static final int MAX_FAQ_ITEMS = 50;
    public static final int MAX_FOOTER_LINKS = 20;
    public static final int MAX_STATS = 4;
    public static final int MAX_PROGRAMS = 8;
    public static final int MAX_TESTIMONIALS = 6;

    /** Especificación del valor de una propiedad. */
    public sealed interface Spec permits Localized, Markdown, Url, Image, Choice, Obj, ListOf, CourseIds, YouTubeId {}

    public record Localized() implements Spec {}
    public record Markdown() implements Spec {}
    public record Url() implements Spec {}
    /** {assetId, alt|decorative}. */
    public record Image() implements Spec {}
    public record Choice(Set<String> values) implements Spec {}
    public record Obj(Map<String, Field> fields) implements Spec {}
    public record ListOf(int min, int max, Spec item) implements Spec {}
    public record CourseIds(int min, int max) implements Spec {}
    public record YouTubeId() implements Spec {}

    public record Field(Spec spec, boolean required) {}

    private static final Spec LOC = new Localized();
    private static final Spec URL = new Url();
    private static final Spec ALIGN = new Choice(Set.of("left", "center", "right"));

    public static final Map<String, Obj> SPECS;
    public static final Set<String> ALL;

    static {
        Map<String, Obj> m = new LinkedHashMap<>();
        Obj button = obj(req("label", LOC), req("href", URL));
        Obj link = button;
        m.put("hero", obj(req("title", LOC), req("subtitle", LOC), opt("backgroundImage", new Image()), opt("align", ALIGN),
                opt("primaryButton", button), opt("secondaryButton", button)));
        m.put("richText", obj(req("markdown", new Markdown()), opt("align", ALIGN)));
        m.put("image", obj(req("image", new Image()), opt("caption", LOC), opt("width", new Choice(Set.of("content", "full")))));
        m.put("features", obj(req("columns", new ListOf(2, 4, obj(req("icon", new Choice(ICONS)), req("title", LOC), req("text", LOC))))));
        m.put("featuredCourses", obj(req("courseIds", new CourseIds(1, 12))));
        m.put("announcement", obj(req("tone", new Choice(Set.of("info", "success", "warning"))), req("text", LOC), opt("link", link)));
        m.put("faq", obj(req("items", new ListOf(1, MAX_FAQ_ITEMS, obj(req("question", LOC), req("answer", LOC))))));
        m.put("cta", obj(req("title", LOC), req("text", LOC), req("button", button)));
        // Solo YouTube en esta versión: no hay propósito/subida de vídeos de portada (un vídeo S3 esquivaría la cuota de vídeo de curso).
        m.put("video", obj(req("youtubeId", new YouTubeId()), req("title", LOC)));
        m.put("loginCard", obj(opt("title", LOC)));
        // Membresía de la institución (cobros B): el precio y los beneficios salen de la oferta pública; aquí solo un título opcional.
        m.put("membership", obj(opt("title", LOC)));
        m.put("footer", obj(req("text", LOC), req("links", new ListOf(0, MAX_FOOTER_LINKS, link)), opt("contact", LOC)));
        m.put("spacer", obj(req("size", new Choice(Set.of("S", "M", "L")))));
        // Bloques de la portada rica (cifras, programas, texto con imagen, testimonios). Sin imagen, el frontend pinta el arte del tema.
        m.put("stats", obj(opt("title", LOC), req("items", new ListOf(2, MAX_STATS, obj(req("value", LOC), req("label", LOC))))));
        m.put("programs", obj(opt("title", LOC), opt("text", LOC), req("items", new ListOf(1, MAX_PROGRAMS,
                obj(req("title", LOC), req("text", LOC), opt("tag", LOC), opt("image", new Image()), opt("link", link))))));
        m.put("split", obj(req("title", LOC), req("markdown", new Markdown()), opt("image", new Image()),
                opt("imageSide", new Choice(Set.of("start", "end"))), opt("button", button)));
        m.put("testimonials", obj(opt("title", LOC), req("items", new ListOf(1, MAX_TESTIMONIALS, obj(req("quote", LOC), req("name", LOC), opt("role", LOC))))));
        SPECS = Map.copyOf(m);
        ALL = Set.copyOf(m.keySet());
    }

    private SiteBlockTypes() {}

    private record Named(String name, Field field) {}

    private static Named req(String name, Spec spec) { return new Named(name, new Field(spec, true)); }
    private static Named opt(String name, Spec spec) { return new Named(name, new Field(spec, false)); }

    private static Obj obj(Named... fields) {
        Map<String, Field> map = new LinkedHashMap<>();
        for (Named f : List.of(fields)) map.put(f.name(), f.field());
        return new Obj(Map.copyOf(map));
    }
}
