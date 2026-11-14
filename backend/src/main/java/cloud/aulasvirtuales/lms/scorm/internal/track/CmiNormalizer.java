package cloud.aulasvirtuales.lms.scorm.internal.track;

import cloud.aulasvirtuales.lms.scorm.internal.pkg.ScormVersion;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Normaliza el CMI de 1.2 y 2004 a un mismo estado y arma el CMI con el que se lanza un módulo. Puro, sin Spring. */
public final class CmiNormalizer {

    static final int SCALE = 7;

    private CmiNormalizer() { }

    /** Elementos que gestiona la plataforma en cada versión; el paquete no puede escribirlos. */
    static List<String> managedKeys(ScormVersion v) {
        return v == ScormVersion.V12
                ? List.of("cmi.core.student_id", "cmi.core.student_name", "cmi.core.lesson_mode", "cmi.core.credit",
                        "cmi.core.entry", "cmi.core.total_time", "cmi.student_data.mastery_score", "cmi.launch_data")
                : List.of("cmi.learner_id", "cmi.learner_name", "cmi.mode", "cmi.credit", "cmi.entry", "cmi.total_time",
                        "cmi.completion_threshold", "cmi.scaled_passing_score", "cmi.launch_data");
    }

    public static Normalized normalize(ScormVersion v, Map<String, String> cmi, Thresholds t) {
        return v == ScormVersion.V12 ? normalize12(cmi, t) : normalize2004(cmi, t);
    }

    private static Normalized normalize12(Map<String, String> cmi, Thresholds t) {
        String s = text(cmi.get("cmi.core.lesson_status"));
        BigDecimal raw = number(cmi.get("cmi.core.score.raw"));
        BigDecimal min = number(cmi.get("cmi.core.score.min"));
        BigDecimal max = number(cmi.get("cmi.core.score.max"));
        if (t.masteryScore() != null && raw != null && !s.equals("passed") && !s.equals("failed")) {
            s = raw.compareTo(t.masteryScore()) >= 0 ? "passed" : "failed";
        }
        ScoCompletion completion = switch (s) {
            case "completed", "passed" -> ScoCompletion.COMPLETED;
            case "incomplete", "browsed" -> ScoCompletion.INCOMPLETE;
            case "", "not attempted" -> ScoCompletion.NOT_ATTEMPTED;
            default -> ScoCompletion.UNKNOWN;
        };
        ScoSuccess success = switch (s) {
            case "passed" -> ScoSuccess.PASSED;
            case "failed" -> ScoSuccess.FAILED;
            default -> ScoSuccess.UNKNOWN;
        };
        long session = CmiTime.parse(ScormVersion.V12, cmi.get("cmi.core.session_time"));
        return new Normalized(completion, success, raw, min, max, null, score(null, raw, min, max), session, cmi.get("cmi.core.exit"));
    }

    private static Normalized normalize2004(Map<String, String> cmi, Thresholds t) {
        ScoCompletion completion = switch (text(cmi.get("cmi.completion_status"))) {
            case "completed" -> ScoCompletion.COMPLETED;
            case "incomplete" -> ScoCompletion.INCOMPLETE;
            case "not attempted" -> ScoCompletion.NOT_ATTEMPTED;
            default -> ScoCompletion.UNKNOWN;
        };
        BigDecimal progress = number(cmi.get("cmi.progress_measure"));
        if (t.completionThreshold() != null && progress != null) {
            completion = progress.compareTo(t.completionThreshold()) >= 0 ? ScoCompletion.COMPLETED : ScoCompletion.INCOMPLETE;
        }
        ScoSuccess success = switch (text(cmi.get("cmi.success_status"))) {
            case "passed" -> ScoSuccess.PASSED;
            case "failed" -> ScoSuccess.FAILED;
            default -> ScoSuccess.UNKNOWN;
        };
        BigDecimal scaled = number(cmi.get("cmi.score.scaled"));
        if (t.scaledPassingScore() != null && scaled != null) {
            success = scaled.compareTo(t.scaledPassingScore()) >= 0 ? ScoSuccess.PASSED : ScoSuccess.FAILED;
        }
        BigDecimal raw = number(cmi.get("cmi.score.raw"));
        BigDecimal min = number(cmi.get("cmi.score.min"));
        BigDecimal max = number(cmi.get("cmi.score.max"));
        long session = CmiTime.parse(ScormVersion.V2004, cmi.get("cmi.session_time"));
        return new Normalized(completion, success, raw, min, max, scaled, score(scaled, raw, min, max), session, cmi.get("cmi.exit"));
    }

    /** {@code scaled} si existe; si no, (raw − min) / (max − min) con min 0 y max 100 por defecto. Acotado a [0, 1]. */
    private static BigDecimal score(BigDecimal scaled, BigDecimal raw, BigDecimal min, BigDecimal max) {
        BigDecimal value;
        if (scaled != null) {
            value = scaled;
        } else if (raw != null) {
            BigDecimal lo = min != null ? min : BigDecimal.ZERO;
            BigDecimal hi = max != null ? max : BigDecimal.valueOf(100);
            if (hi.compareTo(lo) <= 0) return null;
            value = raw.subtract(lo).divide(hi.subtract(lo), SCALE, RoundingMode.HALF_UP);
        } else {
            return null;
        }
        if (value.signum() < 0) value = BigDecimal.ZERO;
        if (value.compareTo(BigDecimal.ONE) > 0) value = BigDecimal.ONE;
        return value.setScale(SCALE, RoundingMode.HALF_UP);
    }

    /** El CMI guardado más los elementos que gestiona la plataforma (siempre pisan lo guardado). */
    public static Map<String, String> launchCmi(ScormVersion v, Map<String, String> stored, Thresholds t, LaunchContext ctx) {
        boolean v12 = v == ScormVersion.V12;
        Map<String, String> out = new LinkedHashMap<>(stored);
        String locationKey = v12 ? "cmi.core.lesson_location" : "cmi.location";
        String exitKey = v12 ? "cmi.core.exit" : "cmi.exit";
        String entry;
        if (stored.isEmpty()) {
            entry = "ab-initio";
        } else if ("suspend".equals(text(stored.get(exitKey)))
                || (text(stored.get(exitKey)).isEmpty() && (present(stored.get("cmi.suspend_data")) || present(stored.get(locationKey))))) {
            entry = "resume";
        } else {
            entry = "";
        }
        String mode = switch (ctx.mode()) {
            case NORMAL -> "normal";
            case REVIEW -> "review";
            case PREVIEW -> "browse";
        };
        String credit = ctx.mode() == LaunchMode.NORMAL ? "credit" : "no-credit";
        String time = CmiTime.format(v, ctx.totalSeconds());
        if (v12) {
            putText(out, "cmi.core.student_id", ctx.learnerId());
            putText(out, "cmi.core.student_name", ctx.learnerName());
            out.put("cmi.core.lesson_mode", mode);
            out.put("cmi.core.credit", credit);
            out.put("cmi.core.entry", entry);
            out.put("cmi.core.total_time", time);
            put(out, "cmi.student_data.mastery_score", t.masteryScore());
        } else {
            putText(out, "cmi.learner_id", ctx.learnerId());
            putText(out, "cmi.learner_name", ctx.learnerName());
            out.put("cmi.mode", mode);
            out.put("cmi.credit", credit);
            out.put("cmi.entry", entry);
            out.put("cmi.total_time", time);
            put(out, "cmi.completion_threshold", t.completionThreshold());
            put(out, "cmi.scaled_passing_score", t.scaledPassingScore());
        }
        if (ctx.launchData() != null) out.put("cmi.launch_data", ctx.launchData());
        return out;
    }

    private static void putText(Map<String, String> out, String key, String value) {
        if (value != null) out.put(key, value);
    }

    private static void put(Map<String, String> out, String key, BigDecimal value) {
        if (value != null) out.put(key, value.stripTrailingZeros().toPlainString());
    }

    private static boolean present(String s) { return s != null && !s.isBlank(); }

    private static String text(String s) { return s == null ? "" : s.trim().toLowerCase(java.util.Locale.ROOT); }

    /** Número o {@code null} si falta o es ilegible. */
    private static BigDecimal number(String s) {
        if (s == null || s.isBlank()) return null;
        String t = s.trim();
        if (t.length() > 64) return null;
        try {
            BigDecimal n = new BigDecimal(t);
            return Math.abs(n.scale()) > 100 || n.precision() > 50 ? null : n;
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }
}
