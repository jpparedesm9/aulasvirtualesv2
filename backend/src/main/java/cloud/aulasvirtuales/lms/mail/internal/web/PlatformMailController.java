package cloud.aulasvirtuales.lms.mail.internal.web;

import cloud.aulasvirtuales.lms.mail.internal.MailConfig;
import cloud.aulasvirtuales.lms.mail.internal.MailConfigProvider;
import cloud.aulasvirtuales.lms.mail.internal.MailTester;
import cloud.aulasvirtuales.lms.mail.internal.MailTester.TestResult;
import cloud.aulasvirtuales.lms.mail.internal.web.MailSettingsDtos.MailTestRequest;
import cloud.aulasvirtuales.lms.mail.internal.web.MailSettingsDtos.MailUpdate;
import cloud.aulasvirtuales.lms.mail.internal.web.MailSettingsDtos.MailView;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: PlatformMailController
 *
 * "Mail" screen of the superadmin portal. In PUT a blank non-secret field deletes it and a blank secret keeps the current one; in
 * POST /test the non-empty proposed values are laid over the stored ones and nothing is persisted. A PUT that would leave the chosen
 * provider incomplete is rejected (422 with the missing keys in {@code missing}).
 */
@RestController
@RequestMapping("/api/platform/settings/mail")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformMailController {

    private final PlatformSettings settings;
    private final MailConfigProvider config;
    private final MailTester tester;

    public PlatformMailController(PlatformSettings settings, MailConfigProvider config, MailTester tester) {
        this.settings = settings;
        this.config = config;
        this.tester = tester;
    }

    @GetMapping
    public MailView get() {
        MailConfig c = config.current();
        return new MailView(settings.view(SettingKeys.MAIL), c.effectiveProvider(), c.isConfigured(), c.missing());
    }

    @PutMapping
    public MailView update(@Valid @RequestBody MailUpdate body) {
        Map<String, String> values = body.toValues();
        values.forEach(settings::validate);
        List<String> missing = body.mergeInto(config.fresh()).missing();
        if (!missing.isEmpty()) {
            throw new DomainException(ErrorCode.VALIDATION, missing.stream().map(k -> k + ": obligatorio para este proveedor")
                    .collect(Collectors.joining("; "))).withProperty("missing", missing);
        }
        settings.update(actor(), values);
        return get();
    }

    @PostMapping("/test")
    public TestResult test(@Valid @RequestBody(required = false) MailTestRequest body) {
        MailUpdate proposed = body == null ? null : body.settings();
        if (proposed != null) proposed.toValues().forEach(settings::validate);
        String sendTo = body == null ? null : body.sendTo();
        if (sendTo != null && !sendTo.isBlank()) {
            try {
                settings.validate(SettingKeys.MAIL_REPLY_TO, sendTo.trim());   // mismo formato de dirección que «responder a»
            } catch (DomainException e) {
                throw new DomainException(ErrorCode.VALIDATION, "sendTo: dirección de correo no válida");
            }
        }
        MailConfig c = proposed == null ? config.current() : proposed.applyTo(config.current());
        TestResult r = tester.test(c, sendTo);
        boolean sent = sendTo != null && !sendTo.isBlank();
        settings.recordAudit(actor(), "mail.test", null,
                "provider=" + c.effectiveProvider() + " ok=" + r.ok() + " step=" + r.step() + " send=" + sent + " ms=" + r.elapsedMs());
        return r;
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
