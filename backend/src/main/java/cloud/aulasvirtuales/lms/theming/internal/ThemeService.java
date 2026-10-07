package cloud.aulasvirtuales.lms.theming.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.theming.ResolvedTheme;
import cloud.aulasvirtuales.lms.theming.internal.domain.TenantTheme;
import cloud.aulasvirtuales.lms.theming.internal.domain.Theme;
import cloud.aulasvirtuales.lms.theming.internal.repo.TenantThemeRepository;
import cloud.aulasvirtuales.lms.theming.internal.repo.ThemeRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ThemeService {

    public static final String DEFAULT_THEME = "aurora";

    public record ThemeSummary(String code, String name, String description, Map<String, Object> tokens, boolean enabled) { }
    public record TenantThemeView(String themeCode, Map<String, Object> overrides, UUID logoAssetId, UUID faviconAssetId, String customCss, long version) { }
    public record ThemeUpdate(String themeCode, Map<String, Object> overrides, UUID logoAssetId, UUID faviconAssetId, String customCss) { }

    private final ThemeRepository themes;
    private final TenantThemeRepository tenantThemes;
    private final ThemeOverridesValidator validator;
    private final Assets assets;
    private final TransactionTemplate newTx;

    public ThemeService(ThemeRepository themes, TenantThemeRepository tenantThemes, ThemeOverridesValidator validator,
                        Assets assets, PlatformTransactionManager txManager) {
        this.themes = themes;
        this.tenantThemes = tenantThemes;
        this.validator = validator;
        this.assets = assets;
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional(readOnly = true)
    public ResolvedTheme resolve() {
        TenantTheme tt = tenantThemes.findFirstByOrderByUpdatedAtDesc().orElse(null);
        String code = tt == null ? DEFAULT_THEME : tt.getThemeCode();
        Theme theme = themes.findById(code).orElseGet(() -> themes.findById(DEFAULT_THEME).orElseThrow());
        Map<String, Object> tokens = JsonMerge.deepMerge(theme.getTokens(), tt == null ? Map.of() : tt.getOverrides());
        String logo = tt == null || tt.getLogoAssetId() == null ? null : assets.publicUrl(tt.getLogoAssetId()).orElse(null);
        String favicon = tt == null || tt.getFaviconAssetId() == null ? null : assets.publicUrl(tt.getFaviconAssetId()).orElse(null);
        long version = (tt == null ? 0 : tt.getVersion()) * 1000L + theme.getVersion();
        return new ResolvedTheme(theme.getCode(), tokens, logo, favicon, tt == null ? "" : tt.getCustomCss(), version);
    }

    @Transactional(readOnly = true)
    public List<ThemeSummary> catalog(boolean onlyEnabled) {
        return (onlyEnabled ? themes.findByEnabledTrueOrderBySortOrder() : themes.findAllByOrderBySortOrder()).stream()
                .map(t -> new ThemeSummary(t.getCode(), t.getName(), t.getDescription(), t.getTokens(), t.isEnabled())).toList();
    }

    @Transactional(readOnly = true)
    public TenantThemeView current() {
        return tenantThemes.findFirstByOrderByUpdatedAtDesc().map(this::view)
                .orElse(new TenantThemeView(DEFAULT_THEME, Map.of(), null, null, "", 0));
    }

    @Transactional
    public TenantThemeView update(ThemeUpdate u) {
        Theme theme = themes.findById(u.themeCode() == null ? "" : u.themeCode())
                .filter(Theme::isEnabled)
                .orElseThrow(() -> new DomainException(ErrorCode.THEME_INVALID, "themeCode"));
        validator.validate(u.overrides());
        if (u.customCss() != null && u.customCss().length() > 20_000) throw new DomainException(ErrorCode.THEME_INVALID, "customCss > 20000");
        requirePublicAsset(u.logoAssetId(), "logoAssetId");
        requirePublicAsset(u.faviconAssetId(), "faviconAssetId");
        TenantTheme tt = tenantThemes.findFirstByOrderByUpdatedAtDesc().orElseGet(() -> tenantThemes.save(new TenantTheme(theme.getCode())));
        tt.update(theme.getCode(), u.overrides(), u.logoAssetId(), u.faviconAssetId(), u.customCss());
        return view(tt);
    }

    private void requirePublicAsset(UUID assetId, String field) {
        if (assetId != null && assets.publicUrl(assetId).isEmpty()) throw new DomainException(ErrorCode.THEME_INVALID, field);
    }

    /**
     * Deliberadamente sin {@code @Transactional}: el tenant debe quedar fijado ({@code runAs}) antes de abrir la transacción,
     * porque la sesión de Hibernate se enlaza al tenant cuando la transacción comienza.
     */
    public void initializeTenant(UUID tenantId) {
        TenantContext.runAs(tenantId, () ->
                newTx.executeWithoutResult(s -> tenantThemes.save(new TenantTheme(DEFAULT_THEME))));
    }

    @Transactional
    public void setEnabled(String code, boolean enabled) {
        Theme t = themes.findById(code).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        t.setEnabled(enabled);
    }

    private TenantThemeView view(TenantTheme tt) {
        return new TenantThemeView(tt.getThemeCode(), tt.getOverrides(), tt.getLogoAssetId(), tt.getFaviconAssetId(), tt.getCustomCss(), tt.getVersion());
    }
}
