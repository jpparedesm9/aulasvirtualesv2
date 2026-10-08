package cloud.aulasvirtuales.lms.storage;

import java.util.UUID;

public record AssetView(UUID id, String contentType, long sizeBytes, String originalFilename, String visibility, String status, String url,
                        String purpose, UUID ownerUserId) { }
