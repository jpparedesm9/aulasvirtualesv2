package cloud.aulasvirtuales.lms.site.internal.content;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.site.internal.content.SiteBlockTypes.*;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Valida estructuralmente el documento de la portada (spec §4 y §8). Es puro: no toca la base de datos; devuelve los ids de recursos y
 * cursos referenciados para que el servicio compruebe que pertenecen a la institución.
 */
public final class SiteContentValidator {

    private static final Pattern BLOCK_ID = Pattern.compile("[A-Za-z0-9_-]{1," + SiteContent.MAX_BLOCK_ID_LENGTH + "}");
    private static final Pattern UUID_FORMAT = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    public record ValidatedContent(JsonNode doc, Set<UUID> assetIds, Set<UUID> courseIds) {}

    private final Set<String> locales;
    private final String defaultLocale;

    public SiteContentValidator(Set<String> locales, String defaultLocale) {
        this.locales = Set.copyOf(locales);
        this.defaultLocale = defaultLocale;
        if (!this.locales.contains(defaultLocale)) throw new IllegalArgumentException("defaultLocale must be one of locales");
    }

    public ValidatedContent validate(JsonNode doc) {
        if (doc == null || !doc.isObject()) throw fail("$", "must be an object");
        if (doc.toString().getBytes(StandardCharsets.UTF_8).length > SiteContent.MAX_DOCUMENT_BYTES) {
            throw fail("$", "document exceeds " + (SiteContent.MAX_DOCUMENT_BYTES / 1024) + " KB");
        }
        closed(doc, Set.of("schemaVersion", "blocks"), "$");
        JsonNode version = doc.get("schemaVersion");
        if (version == null || !version.isIntegralNumber() || version.asInt() != SiteContent.SCHEMA_VERSION) {
            throw fail("schemaVersion", "must be " + SiteContent.SCHEMA_VERSION);
        }
        JsonNode blocks = doc.get("blocks");
        if (blocks == null || !blocks.isArray()) throw fail("blocks", "must be an array");
        if (blocks.size() > SiteContent.MAX_BLOCKS) throw fail("blocks", "at most " + SiteContent.MAX_BLOCKS + " blocks");

        Ctx ctx = new Ctx();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < blocks.size(); i++) block(blocks.get(i), "blocks[" + i + "]", ids, ctx);
        return new ValidatedContent(doc, ctx.assets, ctx.courses);
    }

    private static final class Ctx {
        final Set<UUID> assets = new LinkedHashSet<>();
        final Set<UUID> courses = new LinkedHashSet<>();
    }

    private void block(JsonNode b, String path, Set<String> ids, Ctx ctx) {
        if (b == null || !b.isObject()) throw fail(path, "must be an object");
        closed(b, Set.of("id", "type", "hidden", "props"), path);
        JsonNode id = b.get("id");
        if (id == null || !id.isString() || !BLOCK_ID.matcher(id.stringValue()).matches()) throw fail(path + ".id", "invalid block id");
        if (!ids.add(id.stringValue())) throw fail(path + ".id", "duplicate block id");
        JsonNode type = b.get("type");
        if (type == null || !type.isString() || !SiteBlockTypes.ALL.contains(type.stringValue())) throw fail(path + ".type", "unknown block type");
        JsonNode hidden = b.get("hidden");
        if (hidden != null && !hidden.isBoolean()) throw fail(path + ".hidden", "must be a boolean");
        JsonNode props = b.get("props");
        if (props == null || !props.isObject()) throw fail(path + ".props", "must be an object");
        String t = type.stringValue();
        object(SiteBlockTypes.SPECS.get(t), props, path + ".props", ctx);
        if (t.equals("video")) video(props, path + ".props");
    }

    private void video(JsonNode props, String path) {
        boolean youtube = "youtube".equals(props.get("kind").stringValue());
        if (youtube) {
            if (!props.has("youtubeId")) throw fail(path + ".youtubeId", "required for kind youtube");
            if (props.has("assetId")) throw fail(path + ".assetId", "not allowed for kind youtube");
        } else {
            if (!props.has("assetId")) throw fail(path + ".assetId", "required for kind file");
            if (props.has("youtubeId")) throw fail(path + ".youtubeId", "not allowed for kind file");
        }
    }

    private void object(Obj spec, JsonNode node, String path, Ctx ctx) {
        closed(node, spec.fields().keySet(), path);
        for (Map.Entry<String, Field> e : spec.fields().entrySet()) {
            JsonNode v = node.get(e.getKey());
            String p = path + "." + e.getKey();
            if (v == null || v.isNull()) {
                if (e.getValue().required()) throw fail(p, "required");
                continue;
            }
            value(e.getValue().spec(), v, p, ctx);
        }
    }

    private void value(Spec spec, JsonNode v, String path, Ctx ctx) {
        switch (spec) {
            case Localized l -> localized(v, path, false);
            case Markdown md -> localized(v, path, true);
            case Url u -> {
                if (!v.isString() || !SiteUrlPolicy.isSafeUrl(v.stringValue())) throw fail(path, "must be an https URL or an internal path starting with / (at most " + SiteUrlPolicy.MAX_URL_LENGTH + " characters)");
            }
            case Image i -> image(v, path, ctx);
            case AssetRef a -> ctx.assets.add(uuid(v, path));
            case Choice c -> {
                if (!v.isString() || !c.values().contains(v.stringValue())) throw fail(path, "must be one of " + new java.util.TreeSet<>(c.values()));
            }
            case Obj o -> {
                if (!v.isObject()) throw fail(path, "must be an object");
                object(o, v, path, ctx);
            }
            case ListOf l -> {
                if (!v.isArray()) throw fail(path, "must be an array");
                if (v.size() < l.min() || v.size() > l.max()) throw fail(path, "must have between " + l.min() + " and " + l.max() + " items");
                for (int i = 0; i < v.size(); i++) value(l.item(), v.get(i), path + "[" + i + "]", ctx);
            }
            case CourseIds c -> {
                if (!v.isArray()) throw fail(path, "must be an array");
                if (v.size() < c.min() || v.size() > c.max()) throw fail(path, "must have between " + c.min() + " and " + c.max() + " ids");
                for (int i = 0; i < v.size(); i++) ctx.courses.add(uuid(v.get(i), path + "[" + i + "]"));
            }
            case YouTubeId y -> {
                if (!v.isString() || !SiteBlockTypes.YOUTUBE_ID.matcher(v.stringValue()).matches()) throw fail(path, "must be an 11-character YouTube id");
            }
        }
    }

    private void image(JsonNode v, String path, Ctx ctx) {
        if (!v.isObject()) throw fail(path, "must be an object");
        closed(v, Set.of("assetId", "alt", "decorative"), path);
        ctx.assets.add(uuid(v.get("assetId"), path + ".assetId"));
        JsonNode decorative = v.get("decorative");
        if (decorative != null && !decorative.isBoolean()) throw fail(path + ".decorative", "must be a boolean");
        boolean isDecorative = decorative != null && decorative.booleanValue();
        JsonNode alt = v.get("alt");
        if (alt != null && !alt.isNull()) localized(alt, path + ".alt", false);
        else if (!isDecorative) throw fail(path + ".alt", "alt text is required unless decorative is true");
    }

    private void localized(JsonNode v, String path, boolean markdown) {
        if (!v.isObject()) throw fail(path, "must be an object of locale -> text");
        for (Map.Entry<String, JsonNode> e : v.properties()) {
            String p = path + "." + e.getKey();
            if (!locales.contains(e.getKey())) throw fail(p, "unsupported locale");
            JsonNode t = e.getValue();
            if (!t.isString()) throw fail(p, "must be a string");
            String s = t.stringValue();
            if (s.codePointCount(0, s.length()) > SiteContent.MAX_TEXT_LENGTH) throw fail(p, "at most " + SiteContent.MAX_TEXT_LENGTH + " characters (code points)");
            if (e.getKey().equals(defaultLocale) && s.isBlank()) throw fail(p, "default locale text must not be blank");
            if (markdown && !SiteUrlPolicy.unsafeMarkdownLinks(s).isEmpty()) throw fail(p, "contains an unsafe or unsupported link or markup (only inline [text](url) links with https or internal URLs; no reference links or raw HTML)");
        }
        if (!v.has(defaultLocale)) throw fail(path, "must include the default locale '" + defaultLocale + "'");
    }

    private static UUID uuid(JsonNode v, String path) {
        if (v == null || !v.isString() || !UUID_FORMAT.matcher(v.stringValue()).matches()) throw fail(path, "must be a UUID");
        return UUID.fromString(v.stringValue());
    }

    private static void closed(JsonNode node, Set<String> allowed, String path) {
        for (Map.Entry<String, JsonNode> e : node.properties()) {
            if (!allowed.contains(e.getKey())) throw fail(path.equals("$") ? e.getKey() : path + "." + e.getKey(), "unknown property");
        }
    }

    private static DomainException fail(String path, String reason) {
        return new DomainException(ErrorCode.VALIDATION, path + ": " + reason);
    }
}
