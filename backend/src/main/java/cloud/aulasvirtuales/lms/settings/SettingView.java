package cloud.aulasvirtuales.lms.settings;

/**
 * Class: SettingView
 *
 * View of a setting for the API: secrets never carry a value, only whether they exist and their last 4 characters.
 *
 * Parameters:
 *
 *    key    - Setting key.
 *    secret - true if it is a secret.
 *    set    - true if it has a stored value.
 *    value  - Value in the clear; always null for secrets.
 *    last4  - Last 4 characters of a defined secret (or the whole value if it is 4 or fewer); null otherwise.
 */
public record SettingView(String key, boolean secret, boolean set, String value, String last4) { }
