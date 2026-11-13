package cloud.aulasvirtuales.lms.gradebook.internal;

import static cloud.aulasvirtuales.lms.gradebook.internal.ValidationErrors.invalid;

import cloud.aulasvirtuales.lms.gradebook.GradingScheme;
import cloud.aulasvirtuales.lms.gradebook.GradingScheme.Band;
import java.math.BigDecimal;
import java.util.List;

/** Reglas del esquema de la institución (spec frente E §4): escala 10 o 100, mínima dentro de la escala, bandas contiguas. */
public final class SchemeValidator {
    private static final BigDecimal CENT = new BigDecimal("0.01");
    private static final int MAX_BANDS = 20;
    private static final int MAX_LABEL = 40;

    private SchemeValidator() { }

    public static GradingScheme validate(Integer scale, BigDecimal passing, Boolean courseMayOverride, List<Band> bands) {
        if (scale == null || (scale != 10 && scale != 100)) throw invalid("scale", "invalid");
        BigDecimal min = passing == null ? GradingScheme.defaultPassing(scale) : passing;
        if (min.stripTrailingZeros().scale() > 2) throw invalid("passing", "invalid");
        if (min.signum() <= 0 || min.compareTo(BigDecimal.valueOf(scale)) > 0) throw invalid("passing", "out_of_scale");
        List<Band> list = bands == null ? List.of() : bands;
        if (list.size() > MAX_BANDS) throw invalid("bands", "too_many");
        BigDecimal expectedFrom = BigDecimal.ZERO;
        for (int i = 0; i < list.size(); i++) {
            Band b = list.get(i);
            String at = "bands[" + i + "]";
            if (b == null || b.from() == null) throw invalid(at + ".from", "required");
            if (b.to() == null) throw invalid(at + ".to", "required");
            if (b.label() == null || b.label().isBlank() || b.label().strip().length() > MAX_LABEL) throw invalid(at + ".label", "invalid");
            if (b.from().stripTrailingZeros().scale() > 2) throw invalid(at + ".from", "invalid");
            if (b.to().stripTrailingZeros().scale() > 2) throw invalid(at + ".to", "invalid");
            if (b.from().compareTo(expectedFrom) != 0) throw invalid(at + ".from", i == 0 ? "must_start_at_zero" : "gap_or_overlap");
            if (b.to().compareTo(b.from()) < 0 || b.to().compareTo(BigDecimal.valueOf(scale)) > 0) throw invalid(at + ".to", "invalid");
            expectedFrom = b.to().add(CENT);
        }
        if (!list.isEmpty()) {
            Band last = list.get(list.size() - 1);
            if (last.to().compareTo(BigDecimal.valueOf(scale)) != 0) throw invalid("bands[" + (list.size() - 1) + "].to", "must_end_at_scale");
        }
        List<Band> normalized = list.stream()
                .map(b -> new Band(b.from().setScale(2), b.to().setScale(2), b.label().strip())).toList();
        return new GradingScheme(scale, min.setScale(2), courseMayOverride == null || courseMayOverride, normalized);
    }
}
