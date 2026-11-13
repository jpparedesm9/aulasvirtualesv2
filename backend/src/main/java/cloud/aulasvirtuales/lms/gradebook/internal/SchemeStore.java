package cloud.aulasvirtuales.lms.gradebook.internal;

import cloud.aulasvirtuales.lms.gradebook.GradingScheme;
import cloud.aulasvirtuales.lms.gradebook.GradingScheme.Band;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.tenancy.TenantSettingsSections;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Lee y escribe el esquema de calificación en la sección {@code grading} de los ajustes de la institución en contexto. */
@Component
public class SchemeStore {

    static final String SECTION = "grading";

    private final TenantLookup tenants;
    private final TenantSettingsSections sections;

    public SchemeStore(TenantLookup tenants, TenantSettingsSections sections) {
        this.tenants = tenants;
        this.sections = sections;
    }

    /** El esquema guardado, o el de por defecto ({@code 10}, {@code 7.00}, los cursos pueden cambiarlo, sin bandas). */
    public GradingScheme current() {
        Object raw = tenants.require().settings().get(SECTION);
        if (!(raw instanceof Map<?, ?> m)) return GradingScheme.DEFAULT;
        int scale = m.get("scale") instanceof Number n && n.intValue() == 100 ? 100 : 10;
        BigDecimal passing = m.get("passing") instanceof Number n ? money(n) : GradingScheme.defaultPassing(scale);
        boolean override = !(m.get("courseMayOverride") instanceof Boolean b) || b;
        List<Band> bands = new ArrayList<>();
        if (m.get("bands") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> b && b.get("from") instanceof Number f && b.get("to") instanceof Number t && b.get("label") instanceof String l) {
                    bands.add(new Band(money(f), money(t), l));
                }
            }
        }
        return new GradingScheme(scale, passing, override, List.copyOf(bands));
    }

    /** Reemplaza solo la sección {@code grading}; el esquema ya viene validado ({@link SchemeValidator}). */
    public void save(GradingScheme s) {
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("scale", s.scale());
        section.put("passing", s.passing().doubleValue());
        section.put("courseMayOverride", s.courseMayOverride());
        List<Map<String, Object>> bands = new ArrayList<>();
        for (Band b : s.bands()) {
            Map<String, Object> band = new LinkedHashMap<>();
            band.put("from", b.from().doubleValue());
            band.put("to", b.to().doubleValue());
            band.put("label", b.label());
            bands.add(band);
        }
        section.put("bands", bands);
        sections.put(SECTION, section);
    }

    private static BigDecimal money(Number n) {
        return BigDecimal.valueOf(n.doubleValue()).setScale(2, RoundingMode.HALF_UP);
    }
}
