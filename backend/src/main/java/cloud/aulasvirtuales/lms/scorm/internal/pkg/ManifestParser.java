package cloud.aulasvirtuales.lms.scorm.internal.pkg;

import cloud.aulasvirtuales.lms.scorm.internal.pkg.PackageFailure.Reason;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * {@code imsmanifest.xml} de SCORM 1.2 y 2004. Se lee con StAX del JDK sin DTD ni entidades externas (como {@code MoodleXmlParser}):
 * un {@code <!DOCTYPE>} es {@code bad-manifest}. Se toma la organización por defecto (o la primera) y su árbol de ítems en preorden.
 *
 * <ul>
 *   <li>Tipo: {@code adlcp:scormtype} (1.2) o {@code adlcp:scormType} (2004), {@code sco} → {@code SCO}, otro → {@code ASSET}; un ítem
 *       sin recurso es {@code FOLDER}.</li>
 *   <li>Inicio: {@code xml:base} del manifiesto, de {@code <resources>} y del recurso + {@code href}, sin salir de la raíz. Un
 *       {@code href} ausente, absoluto o que no está entre los archivos (sin {@code ?consulta} ni {@code #fragmento}, tal cual o
 *       decodificado de {@code %XX}) deja el nodo como {@code ASSET} sin inicio; sin ningún nodo con inicio → {@code no-launch}.</li>
 *   <li>Versión: {@code schemaversion} ({@code 1.2}; {@code CAM 1.3} o {@code 2004 …}) o los espacios de nombres {@code adlcp_v1p3} /
 *       {@code adlcp_rootv1p2}; si no, 1.2.</li>
 *   <li>Columnas de {@code scorm_sco}: identificador obligatorio, único y de hasta {@value #MAX_IDENTIFIER} caracteres (si no,
 *       {@code bad-manifest}); título por defecto el identificador y recortado a {@value #MAX_TITLE}; {@code masteryscore} de 0 a 100
 *       y umbrales de 0 a 1, o NULL si vienen fuera de rango o no son números.</li>
 * </ul>
 */
public final class ManifestParser {

    public static final int MAX_IDENTIFIER = 255;
    public static final int MAX_TITLE = 255;
    /** Un manifiesto real ocupa kilobytes; más es basura o un ataque. */
    static final int MAX_MANIFEST_BYTES = 16 * 1024 * 1024;
    static final int MAX_NODES = 5_000;
    private static final int MAX_DEPTH = 64;
    private static final int MAX_ELEMENTS = 200_000;
    /** Decimal simple, sin exponente (un {@code 1e999999999} costaría memoria al redondearlo). */
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(\\d{1,9}(\\.\\d{0,12})?|\\.\\d{1,12})");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private ManifestParser() { }

    public static Manifest parse(InputStream xml, Set<String> files) throws PackageFailure {
        Document doc = read(xml);
        Node root = doc.root;
        if (!root.name.equals("manifest")) throw bad("la raíz no es <manifest>");
        ScormVersion version = version(root, doc.namespaces);

        Node resources = root.child("resources");
        Map<String, Node> resourcesById = new HashMap<>();
        if (resources != null) {
            for (Node r : resources.all("resource")) {
                String id = r.attr("identifier");
                if (id != null) resourcesById.putIfAbsent(id.strip(), r);
            }
        }
        Node organization = defaultOrganization(root.child("organizations"));
        String title = organization == null ? null : blankToNull(clip(organization.childText("title")));

        Tree tree = new Tree(files, root.attr("xml:base"), resources == null ? null : resources.attr("xml:base"), resourcesById);
        if (organization != null) {
            for (Node item : organization.all("item")) tree.walk(item, null);
        }
        if (tree.nodes.stream().noneMatch(ManifestNode::launchable)) throw new PackageFailure(Reason.NO_LAUNCH, null);
        return new Manifest(version, title, tree.nodes);
    }

    // ------------------------------------------------------------------ versión y organización

    private static ScormVersion version(Node root, Set<String> namespaces) {
        Node metadata = root.child("metadata");
        String declared = metadata == null ? "" : metadata.childText("schemaversion").strip().toLowerCase(Locale.ROOT);
        if (declared.equals("1.2")) return ScormVersion.V12;
        if (declared.startsWith("2004") || declared.contains("1.3")) return ScormVersion.V2004;
        if (namespaces.stream().anyMatch(ns -> ns.toLowerCase(Locale.ROOT).contains("adlcp_v1p3"))) return ScormVersion.V2004;
        if (namespaces.stream().anyMatch(ns -> ns.toLowerCase(Locale.ROOT).contains("adlcp_rootv1p2"))) return ScormVersion.V12;
        return ScormVersion.V12;
    }

    private static Node defaultOrganization(Node organizations) {
        if (organizations == null) return null;
        List<Node> all = organizations.all("organization");
        String wanted = organizations.attr("default");
        if (wanted != null) {
            for (Node o : all) if (wanted.strip().equals(strip(o.attr("identifier")))) return o;
        }
        return all.isEmpty() ? null : all.getFirst();
    }

    // ------------------------------------------------------------------ árbol

    private static final class Tree {
        final Set<String> files;
        final String manifestBase;
        final String resourcesBase;
        final Map<String, Node> resourcesById;
        final List<ManifestNode> nodes = new ArrayList<>();
        final Set<String> identifiers = new HashSet<>();

        Tree(Set<String> files, String manifestBase, String resourcesBase, Map<String, Node> resourcesById) {
            this.files = files;
            this.manifestBase = manifestBase;
            this.resourcesBase = resourcesBase;
            this.resourcesById = resourcesById;
        }

        void walk(Node item, String parent) throws PackageFailure {
            String identifier = strip(item.attr("identifier"));
            if (identifier == null || identifier.isEmpty()) throw bad("ítem sin identifier");
            if (identifier.length() > MAX_IDENTIFIER) throw bad("identifier de más de " + MAX_IDENTIFIER + " caracteres");
            if (!identifiers.add(identifier)) throw bad("identifier repetido: " + identifier);
            if (nodes.size() >= MAX_NODES) throw bad("más de " + MAX_NODES + " ítems");

            String title = blankToNull(clip(item.childText("title")));
            String ref = strip(item.attr("identifierref"));
            Node resource = ref == null ? null : resourcesById.get(ref);
            ScoKind kind;
            String href = null;
            String parameters = null;
            if (resource == null) {
                kind = ScoKind.FOLDER;
            } else {
                kind = "sco".equalsIgnoreCase(strip(resource.attrIgnoreCase("scormtype"))) ? ScoKind.SCO : ScoKind.ASSET;
                href = launch(resource).orElse(null);
                if (href == null) kind = ScoKind.ASSET;
                else parameters = blankToNull(strip(item.attr("parameters")));
            }
            nodes.add(new ManifestNode(identifier, parent, nodes.size(), title == null ? identifier : title, kind, href, parameters,
                    decimal(item.childTextIgnoreCase("masteryscore"), BigDecimal.ZERO, HUNDRED, 2),
                    completionThreshold(item.childIgnoreCase("completionThreshold")),
                    scaledPassingScore(item.childIgnoreCase("sequencing")),
                    blankToNull(strip(item.childTextIgnoreCase("datafromlms")))));
            for (Node child : item.all("item")) walk(child, identifier);
        }

        /** El inicio del recurso, relativo a la raíz del paquete, si existe en el {@code .zip}. */
        private Optional<String> launch(Node resource) {
            String href = strip(resource.attr("href"));
            if (href == null || href.isEmpty()) return Optional.empty();
            List<String> parts = new ArrayList<>(4);
            for (String part : new String[] {manifestBase, resourcesBase, resource.attr("xml:base"), href}) {
                if (part == null || part.isBlank()) continue;
                if (LaunchPaths.isAbsolute(part)) return Optional.empty();
                parts.add(part);
            }
            Optional<String> resolved = LaunchPaths.resolve(parts.toArray(String[]::new));
            if (resolved.isEmpty()) return Optional.empty();
            String path = LaunchPaths.pathOf(resolved.get());
            if (files.contains(path)) return resolved;
            String decoded = percentDecode(path);
            return decoded != null && files.contains(decoded) ? resolved : Optional.empty();
        }
    }

    /**
     * 2004 3.ª edición: el texto del elemento. 4.ª edición: {@code minProgressMeasure} (1.0 por defecto) solo si
     * {@code completedByMeasure="true"}; si no, el módulo decide su completado y no hay umbral.
     */
    private static BigDecimal completionThreshold(Node node) {
        if (node == null) return null;
        String byMeasure = node.attr("completedByMeasure");
        String minProgress = node.attr("minProgressMeasure");
        if (byMeasure == null && minProgress == null) return decimal(node.own(), BigDecimal.ZERO, BigDecimal.ONE, 4);
        if (!"true".equalsIgnoreCase(strip(byMeasure))) return null;
        return minProgress == null ? BigDecimal.ONE.setScale(4) : decimal(minProgress, BigDecimal.ZERO, BigDecimal.ONE, 4);
    }

    /** {@code minNormalizedMeasure} del objetivo principal (1.0 por defecto) solo si {@code satisfiedByMeasure="true"}. */
    private static BigDecimal scaledPassingScore(Node sequencing) {
        Node objectives = sequencing == null ? null : sequencing.childIgnoreCase("objectives");
        Node primary = objectives == null ? null : objectives.childIgnoreCase("primaryObjective");
        if (primary == null || !"true".equalsIgnoreCase(strip(primary.attr("satisfiedByMeasure")))) return null;
        Node measure = primary.childIgnoreCase("minNormalizedMeasure");
        return measure == null ? BigDecimal.ONE.setScale(4) : decimal(measure.own(), BigDecimal.ZERO, BigDecimal.ONE, 4);
    }

    /** Un decimal simple dentro de [min, max] con la escala de su columna; NULL si falta, no es un número o queda fuera. */
    private static BigDecimal decimal(String text, BigDecimal min, BigDecimal max, int scale) {
        if (text == null) return null;
        String s = text.strip();
        if (!DECIMAL.matcher(s).matches()) return null;
        BigDecimal value = new BigDecimal(s).setScale(scale, RoundingMode.HALF_UP);
        return value.compareTo(min) < 0 || value.compareTo(max) > 0 ? null : value;
    }

    // ------------------------------------------------------------------ texto

    private static String strip(String s) { return s == null ? null : s.strip(); }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s; }

    /** Espacios seguidos en uno, sin bordes, y como mucho {@link #MAX_TITLE} caracteres (sin partir un par sustituto). */
    private static String clip(String s) {
        if (s == null) return null;
        String t = s.strip().replaceAll("\\s+", " ");
        if (t.length() <= MAX_TITLE) return t;
        int end = Character.isHighSurrogate(t.charAt(MAX_TITLE - 1)) ? MAX_TITLE - 1 : MAX_TITLE;
        return t.substring(0, end).strip();
    }

    /** {@code %XX} → bytes UTF-8; null si no hay {@code %}, está mal formado o no es UTF-8 válido. */
    private static String percentDecode(String s) {
        if (s.indexOf('%') < 0) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%') {
                if (i + 2 >= s.length()) return null;
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) return null;
                out.write(hi * 16 + lo);
                i += 2;
            } else {
                byte[] b = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                if (Character.isHighSurrogate(c) && i + 1 < s.length()) {
                    b = s.substring(i, i + 2).getBytes(StandardCharsets.UTF_8);
                    i++;
                }
                out.writeBytes(b);
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(out.toByteArray())).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static PackageFailure bad(String detail) {
        return new PackageFailure(Reason.BAD_MANIFEST, detail);
    }

    // ------------------------------------------------------------------ lectura segura

    /** Árbol mínimo por nombre local: atributos (y {@code xml:base} como {@code "xml:base"}), texto propio e hijos. */
    private static final class Node {
        final String name;
        Map<String, String> attrs;
        StringBuilder text;
        List<Node> children;

        Node(String name) { this.name = name; }

        void add(Node child) {
            if (children == null) children = new ArrayList<>();
            children.add(child);
        }

        void append(String chars) {
            if (text == null) text = new StringBuilder();
            text.append(chars);
        }

        String own() { return text == null ? "" : text.toString(); }

        Node child(String n) {
            if (children != null) for (Node c : children) if (c.name.equals(n)) return c;
            return null;
        }

        /** Los elementos de ADL ({@code masteryscore}/{@code dataFromLMS}…) cambian de mayúsculas entre 1.2 y 2004. */
        Node childIgnoreCase(String n) {
            if (children != null) for (Node c : children) if (c.name.equalsIgnoreCase(n)) return c;
            return null;
        }

        String childText(String n) {
            Node c = child(n);
            return c == null ? "" : c.own();
        }

        String childTextIgnoreCase(String n) {
            Node c = childIgnoreCase(n);
            return c == null ? null : c.own();
        }

        List<Node> all(String n) {
            return children == null ? List.of() : children.stream().filter(c -> c.name.equals(n)).toList();
        }

        String attr(String n) { return attrs == null ? null : attrs.get(n); }

        String attrIgnoreCase(String n) {
            if (attrs != null) for (Map.Entry<String, String> a : attrs.entrySet()) if (a.getKey().equalsIgnoreCase(n)) return a.getValue();
            return null;
        }
    }

    private record Document(Node root, Set<String> namespaces) { }

    /** Corta la lectura al pasar de {@link #MAX_MANIFEST_BYTES}. */
    private static final class Bounded extends FilterInputStream {
        private long remaining = MAX_MANIFEST_BYTES;

        Bounded(InputStream in) { super(in); }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) consume(1);
            return b;
        }

        @Override
        public int read(byte[] buf, int off, int len) throws IOException {
            int n = super.read(buf, off, len);
            if (n > 0) consume(n);
            return n;
        }

        private void consume(int n) throws IOException {
            remaining -= n;
            if (remaining < 0) throw new IOException("manifiesto de más de " + MAX_MANIFEST_BYTES + " bytes");
        }
    }

    private static Document read(InputStream xml) throws PackageFailure {
        XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setProperty(XMLInputFactory.IS_COALESCING, true);
        XMLStreamReader r = null;
        try {
            InputStream in = new BufferedInputStream(new Bounded(xml));
            in.mark(3);
            byte[] head = in.readNBytes(3);
            boolean bom = head.length == 3 && head[0] == (byte) 0xEF && head[1] == (byte) 0xBB && head[2] == (byte) 0xBF;
            if (!bom) in.reset();
            r = factory.createXMLStreamReader(in);
            Deque<Node> stack = new ArrayDeque<>();
            Set<String> namespaces = new HashSet<>();
            Node root = null;
            int elements = 0;
            while (r.hasNext()) {
                switch (r.next()) {
                    case XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE -> throw bad("DOCTYPE o entidad");
                    case XMLStreamConstants.START_ELEMENT -> {
                        if (stack.size() >= MAX_DEPTH) throw bad("anidamiento de más de " + MAX_DEPTH);
                        if (++elements > MAX_ELEMENTS) throw bad("más de " + MAX_ELEMENTS + " elementos");
                        for (int i = 0; i < r.getNamespaceCount(); i++) {
                            String uri = r.getNamespaceURI(i);
                            if (uri != null) namespaces.add(uri);
                        }
                        Node node = new Node(r.getLocalName());
                        if (r.getAttributeCount() > 0) {
                            node.attrs = new HashMap<>();
                            for (int a = 0; a < r.getAttributeCount(); a++) {
                                String local = r.getAttributeLocalName(a);
                                String key = XMLConstants.XML_NS_URI.equals(r.getAttributeNamespace(a)) ? "xml:" + local : local;
                                node.attrs.put(key, r.getAttributeValue(a));
                            }
                        }
                        if (stack.isEmpty()) {
                            if (root != null) throw bad("más de una raíz");
                            root = node;
                        } else {
                            stack.peek().add(node);
                        }
                        stack.push(node);
                    }
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                        if (!stack.isEmpty()) stack.peek().append(r.getText());
                    }
                    case XMLStreamConstants.END_ELEMENT -> stack.pop();
                    default -> { }
                }
            }
            if (root == null) throw bad("sin elementos");
            return new Document(root, namespaces);
        } catch (XMLStreamException | IOException | RuntimeException e) {
            throw new PackageFailure(Reason.BAD_MANIFEST, e.getMessage(), e);
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (XMLStreamException ignored) {
                    // el flujo lo cierra quien lo abrió
                }
            }
        }
    }
}
