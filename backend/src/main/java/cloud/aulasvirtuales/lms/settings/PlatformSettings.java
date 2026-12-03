package cloud.aulasvirtuales.lms.settings;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Interface: PlatformSettings
 *
 * Hot-editable platform settings (API of the {@code settings} module), global and not per institution. Secrets are stored
 * encrypted with the master key ({@code SETTINGS_MASTER_KEY}) and never appear in the views. Each change bumps a global version number
 * and leaves an audit entry. Reads go through a short-lived cache; when the version does not change, it is reused.
 */
public interface PlatformSettings {

    /**
     * Class: Snapshot
     *
     * Decrypted values current in the DB (only keys with a value) and the global version they were read with.
     *
     * Parameters:
     *
     *    version - Global version of the settings when read.
     *    values  - Key to value in the clear; secrets that could not be decrypted do not appear.
     */
    record Snapshot(long version, Map<String, String> values) { }

    /**
     * Function: snapshot
     *
     * Returns:
     *
     *    The current values, from the cache if it has not expired; on expiry it queries the version and only rereads the values if it changed.
     */
    Snapshot snapshot();

    /**
     * Function: fresh
     *
     * Returns:
     *
     *    The current values without waiting for the cache to expire (queries the global version in the database).
     */
    Snapshot fresh();

    /**
     * Function: view
     *
     * Parameters:
     *
     *    keys - Keys to show; all must exist in the registry.
     *
     * Returns:
     *
     *    One view per key: secrets never carry a value (only whether they are defined and their last 4 characters).
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION} if any key is unknown.
     */
    List<SettingView> view(Collection<String> keys);

    /**
     * Function: validate
     *
     * Validates a proposed value against the registry (blank = ignored; unknown key or invalid value = VALIDATION).
     *
     * Parameters:
     *
     *    key   - Setting key.
     *    value - Proposed value.
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION}.
     */
    void validate(String key, String value);

    /**
     * Function: update
     *
     * Stores several settings in one transaction. A null value is ignored; blank, for a normal setting deletes it and for a secret
     * leaves it as it is (to delete a secret use {@link #clear}). If anything changed it bumps the global version and records an
     * audit entry with the keys, never the values.
     *
     * Parameters:
     *
     *    actor  - Platform administrator making the change.
     *    values - Key to new value.
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION} if a key is unknown or a value is not valid; nothing is stored.
     */
    void update(UUID actor, Map<String, String> values);

    /**
     * Function: updateBySystem
     *
     * Like {@link #update} for a change no administrator made (a background job): no audit entry, since the audit requires a user.
     *
     * Parameters:
     *
     *    values - Key to new value.
     */
    void updateBySystem(Map<String, String> values);

    /**
     * Function: clear
     *
     * Deletes a setting (also a secret), bumps the global version and audits it.
     *
     * Parameters:
     *
     *    actor - Platform administrator.
     *    key   - Key to delete.
     */
    void clear(UUID actor, String key);

    /**
     * Function: recordAudit
     *
     * Adds an entry to the platform audit (e.g. the result of a connection test).
     *
     * Parameters:
     *
     *    actor  - Platform administrator.
     *    action - Recorded action.
     *    key    - Affected key, or null.
     *    detail - Detail without sensitive data, or null.
     */
    void recordAudit(UUID actor, String action, String key, String detail);

    /**
     * Function: recentAudit
     *
     * Parameters:
     *
     *    limit - How many entries; bounded between 1 and 200.
     *
     * Returns:
     *
     *    The most recent audit entries first.
     */
    List<AuditEntry> recentAudit(int limit);
}
