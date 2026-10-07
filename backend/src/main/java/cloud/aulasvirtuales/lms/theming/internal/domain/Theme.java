package cloud.aulasvirtuales.lms.theming.internal.domain;

import jakarta.persistence.*;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "theme")
public class Theme {
    @Id private String code;
    @Column(nullable = false) private String name;
    @Column(nullable = false) private String description = "";
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") private Map<String, Object> tokens;
    @Column(nullable = false) private int version = 1;
    @Column(nullable = false) private boolean enabled = true;
    @Column(name = "sort_order", nullable = false) private int sortOrder;

    protected Theme() { }

    public String getCode() { return code; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public Map<String, Object> getTokens() { return tokens; }
    public int getVersion() { return version; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
}
