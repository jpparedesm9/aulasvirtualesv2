package cloud.aulasvirtuales.lms.settings.internal;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class SettingsConfig {
    @Bean
    SettingsCipher settingsCipher(SettingsProperties props) {
        String k = props.masterKey();
        return k == null || k.isBlank() ? SettingsCipher.unconfigured() : SettingsCipher.fromBase64(k);
    }
}
