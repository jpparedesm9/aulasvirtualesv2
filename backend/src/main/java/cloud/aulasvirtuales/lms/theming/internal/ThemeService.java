package cloud.aulasvirtuales.lms.theming.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.theming.ResolvedTheme;
import cloud.aulasvirtuales.lms.theming.ThemeAssets;
import cloud.aulasvirtuales.lms.theming.internal.domain.TenantTheme;
import cloud.aulasvirtuales.lms.theming.internal.domain.Theme;
import cloud.aulasvirtuales.lms.theming.internal.repo.TenantThemeRepository;
import cloud.aulasvirtuales.lms.theming.internal.repo.ThemeRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ThemeService implements ThemeAssets {

    public static final String DEFAULT_THEME = "aulas";

    public record ThemeSummary(String code, String name, String description, Map<String, Object> tokens, boolean enabled) { }
    public record TenantThemeView(String themeCode, Map<String, Object> overrides, UUID logoAssetId, UUID faviconAssetId, String customCss, long version) { }
    public record ThemeUpdate(String themeCode, Map<String, Object> overrides, UUID logoAssetId, UUID faviconAssetId, String customCss) { }

    private final ThemeRepository themes;
    private final TenantThemeRepository tenantThemes;
    private final ThemeOverridesValidator validator;
    private final ThemeContrastValidator contrast;
    private final Assets assets;
    private final CustomCssPolicy cssPolicy;
    private final TransactionTemplate newTx;
    private final TransactionTemplate writeTx;

    public ThemeService(ThemeRepository themes, TenantThemeRepository tenantThemes, ThemeOverridesValidator validator,
                        ThemeContrastValidator contrast, CustomCssPolicy cssPolicy, Assets assets, PlatformTransactionManager txManager) {
        this.themes = themes;
        this.tenantThemes = tenantThemes;
        this.validator = validator;
        this.contrast = contrast;
        this.cssPolicy = cssPolicy;
        this.assets = assets;
        this.writeTx = new TransactionTemplate(txManager);
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Tema efectivo del tenant. Si la plataforma deshabilita después el tema que el tenant ya eligió, se sigue
     * sirviendo (deshabilitar solo impide elegirlo de nuevo, no rompe a quien ya lo usa).
     */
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

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> logoAssetId() {
        return Optional.ofNullable(current().logoAssetId());
    }

    @Transactional(readOnly = true)
    public TenantThemeView current() {
        return tenantThemes.findFirstByOrderByUpdatedAtDesc().map(this::view)
                .orElse(new TenantThemeView(DEFAULT_THEME, Map.of(), null, null, "", 0));
    }

    public TenantThemeView update(ThemeUpdate u) {
        try {
            return writeTx.execute(s -> doUpdate(u));
        } catch (DataIntegrityViolationException firstWriteRace) {
            // Dos primeras escrituras concurrentes (sin fila previa): la perdedora choca con UNIQUE(tenant_id).
            // La transacción ya hizo rollback; se reintenta una vez y ahora la fila existe.
            return writeTx.execute(s -> doUpdate(u));
        }
    }

    private TenantThemeView doUpdate(ThemeUpdate u) {
        TenantTheme existing = tenantThemes.findForUpdate().orElse(null);
        String requested = u.themeCode() == null ? "" : u.themeCode();
        Theme theme = themes.findById(requested)
                // un tema deshabilitado por la plataforma puede conservarse, pero no elegirse de nuevo
                .filter(t -> t.isEnabled() || (existing != null && t.getCode().equals(existing.getThemeCode())))
                .orElseThrow(() -> new DomainException(ErrorCode.THEME_INVALID, "themeCode: tema desconocido o deshabilitado"));
        validator.validate(u.overrides());
        requireNoNewContrastFailures(existing, theme, u);
        cssPolicy.validate(u.customCss());
        requirePublicAsset(u.logoAssetId(), "logoAssetId");
        requirePublicAsset(u.faviconAssetId(), "faviconAssetId");
        TenantTheme tt = existing != null ? existing : tenantThemes.saveAndFlush(new TenantTheme(theme.getCode()));
        tt.update(theme.getCode(), u.overrides(), u.logoAssetId(), u.faviconAssetId(), u.customCss());
        return view(tt);
    }

    /**
     * Rechaza solo los pares de contraste que el cambio introduce o empeora respecto de lo guardado, para que una
     * institución con un tema ya incumplidor pueda seguir guardando otros cambios (logo, CSS) sin quedar bloqueada.
     */
    private void requireNoNewContrastFailures(TenantTheme existing, Theme requested, ThemeUpdate u) {
        Map<String, Object> before = existing == null
                ? requested.getTokens()
                : JsonMerge.deepMerge(themes.findById(existing.getThemeCode()).orElse(requested).getTokens(), existing.getOverrides());
        Map<String, Object> after = JsonMerge.deepMerge(requested.getTokens(), u.overrides());
        List<ThemeContrastValidator.Violation> introduced = contrast.introduced(before, after);
        if (!introduced.isEmpty()) {
            throw new DomainException(ErrorCode.THEME_INVALID, "contraste insuficiente")
                    .withProperty("errors", ThemeContrastValidator.toErrors(introduced));
        }
    }

    private void requirePublicAsset(UUID assetId, String field) {
        if (assetId != null && assets.publicUrl(assetId).isEmpty()) {
            throw new DomainException(ErrorCode.THEME_INVALID, field + ": el asset debe existir, ser PUBLIC y estar READY");
        }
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
        if (!enabled && DEFAULT_THEME.equals(code)) {
            throw new DomainException(ErrorCode.THEME_INVALID, "code: default theme cannot be disabled");
        }
        Theme t = themes.findById(code).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        t.setEnabled(enabled);
    }

    private TenantThemeView view(TenantTheme tt) {
        return new TenantThemeView(tt.getThemeCode(), tt.getOverrides(), tt.getLogoAssetId(), tt.getFaviconAssetId(), tt.getCustomCss(), tt.getVersion());
    }
}
