package cloud.aulasvirtuales.lms.media.internal.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** Colección de Bunny de una institución en la biblioteca vigente (la RLS de media_collection la aísla). */
@Entity
@Table(name = "media_collection")
public class MediaCollection {
    @Id @Column(name = "tenant_id") private UUID tenantId;
    @Column(name = "library_id", nullable = false) private String libraryId;
    @Column(name = "collection_id", nullable = false) private String collectionId;
    @Column(name = "created_at", nullable = false) private Instant createdAt = Instant.now();

    protected MediaCollection() { }

    public MediaCollection(UUID tenantId) { this.tenantId = tenantId; }

    public void assign(String libraryId, String collectionId) {
        this.libraryId = libraryId;
        this.collectionId = collectionId;
        this.createdAt = Instant.now();
    }

    public UUID getTenantId() { return tenantId; }
    public String getLibraryId() { return libraryId; }
    public String getCollectionId() { return collectionId; }
}
