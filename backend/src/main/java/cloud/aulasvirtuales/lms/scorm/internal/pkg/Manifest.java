package cloud.aulasvirtuales.lms.scorm.internal.pkg;

import java.util.List;

/** El manifiesto leído: versión, título de la organización por defecto ({@code null} si no tiene) y su árbol en preorden. */
public record Manifest(ScormVersion version, String title, List<ManifestNode> nodes) {

    public Manifest {
        nodes = List.copyOf(nodes);
    }
}
