package cloud.aulasvirtuales.lms.storage;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record UploadTicket(UUID assetId, String uploadUrl, Map<String, String> headers, Instant expiresAt) { }
