package cloud.aulasvirtuales.lms.quiz.internal.importing;

import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Class: MoodleXmlParser
 *
 * Moodle XML ({@code qformat_xml}): root element {@code quiz} with {@code question} elements carrying a {@code type} attribute; those
 * of type {@code category} set the category of the following ones.
 *
 * It is read with the JDK's StAX without DTD or external entities (XXE): a {@code DOCTYPE} rejects the file. HTML texts (in CDATA or
 * escaped) go through {@link HtmlToMarkdown}; the {@code @@PLUGINFILE@@} images of the question text are taken from their
 * {@code file} element with {@code encoding="base64"}.
 *
 * Types: {@code multichoice}, {@code truefalse}, {@code shortanswer}, {@code numerical}, {@code matching}, {@code ordering},
 * {@code essay} and {@code description}; any other is skipped with the reason {@code unsupportedType:} followed by the Moodle type.
 */
public final class MoodleXmlParser {

    private static final int MAX_DEPTH = 64;
    /**
     * Cap on the file's elements (each one costs memory in the tree): a real bank of 2000 questions is around 100 000; more is
     * 422 {@code too-complex}, also if the garbage is nested inside a question.
     */
    static final int MAX_ELEMENTS = 200_000;
    static final int MAX_ITEMS = 32;
    private static final Map<String, String> IMAGE_TYPES = Map.of("png", "image/png", "jpg", "image/jpeg", "jpeg", "image/jpeg",
            "gif", "image/gif", "webp", "image/webp", "avif", "image/avif");

    private MoodleXmlParser() { }

    public static List<ImportedQuestion> parse(byte[] content) {
        Node root = read(content);
        if (!root.name.equals("quiz")) throw ImportReport.fileInvalid("invalid-xml");
        List<ImportedQuestion> out = new ArrayList<>();
        String category = null;
        int index = 0;
        for (Node q : root.all("question")) {
            String type = q.attrs.getOrDefault("type", "").strip().toLowerCase(Locale.ROOT);
            if (type.equals("category")) {
                category = ImportedQuestion.categoryName(q.text("category/text"));
                continue;
            }
            out.add(question(++index, category, type, q));
        }
        if (out.isEmpty()) throw ImportReport.fileInvalid("no-questions");
        return out;
    }

    // ------------------------------------------------------------------ safe reading

    /**
     * Minimal element tree: name, attributes, own text (CDATA included) and children. Attributes, text and children are created on
     * first use: most elements have only one of the three.
     */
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

        Node child(String n) {
            if (children != null) for (Node c : children) if (c.name.equals(n)) return c;
            return null;
        }

        List<Node> all(String n) {
            return children == null ? List.of() : children.stream().filter(c -> c.name.equals(n)).toList();
        }

        /** Like {@link #all} but only the first {@code MAX_ITEMS}: a question's answers (the validator admits 20). */
        List<Node> items(String n) {
            List<Node> found = all(n);
            return found.size() > MAX_ITEMS ? found.subList(0, MAX_ITEMS) : found;
        }

        /** Own text, empty if it has none. */
        String own() { return text == null ? "" : text.toString(); }

        /** Text of the descendant by path ({@code name/text}); empty if absent. */
        String text(String path) {
            Node cur = this;
            for (String step : path.split("/")) {
                cur = cur.child(step);
                if (cur == null) return "";
            }
            return cur.own();
        }

        String attr(String n, String fallback) { return attrs == null ? fallback : attrs.getOrDefault(n, fallback); }
    }

    private static Node read(byte[] content) {
        XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setProperty(XMLInputFactory.IS_COALESCING, true);
        XMLStreamReader r = null;
        try {
            boolean bom = content.length >= 3 && content[0] == (byte) 0xEF && content[1] == (byte) 0xBB && content[2] == (byte) 0xBF;
            r = factory.createXMLStreamReader(bom ? new ByteArrayInputStream(content, 3, content.length - 3) : new ByteArrayInputStream(content));
            Deque<Node> stack = new ArrayDeque<>();
            Node root = null;
            int questions = 0;
            int elements = 0;
            while (r.hasNext()) {
                switch (r.next()) {
                    case XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE -> throw ImportReport.fileInvalid("invalid-xml");
                    case XMLStreamConstants.START_ELEMENT -> {
                        if (stack.size() >= MAX_DEPTH) throw ImportReport.fileInvalid("invalid-xml");
                        if (++elements > MAX_ELEMENTS) throw ImportReport.fileInvalid("too-complex");
                        Node node = new Node(r.getLocalName());
                        if (r.getAttributeCount() > 0) {
                            node.attrs = new HashMap<>();
                            for (int a = 0; a < r.getAttributeCount(); a++) node.attrs.put(r.getAttributeLocalName(a), r.getAttributeValue(a));
                        }
                        if (stack.isEmpty()) {
                            root = node;
                        } else {
                            stack.peek().add(node);
                            if (stack.size() == 1 && node.name.equals("question")
                                    && !"category".equalsIgnoreCase(node.attr("type", "").strip())
                                    && ++questions > ImportedQuestion.MAX_PER_FILE) {
                                throw ImportReport.fileInvalid("too-many-questions");
                            }
                        }
                        stack.push(node);
                    }
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> {
                        // the loose text of <quiz> and <question> (indentation) is not used: it is not stored
                        if (stack.size() > 2) stack.peek().append(r.getText());
                    }
                    case XMLStreamConstants.END_ELEMENT -> stack.pop();
                    default -> { }
                }
            }
            if (root == null) throw ImportReport.fileInvalid("invalid-xml");
            return root;
        } catch (XMLStreamException | RuntimeException e) {
            if (e instanceof cloud.aulasvirtuales.lms.shared.error.DomainException d) throw d;
            throw ImportReport.fileInvalid("invalid-xml");
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (XMLStreamException ignored) {
                    // nothing to release: the input is in memory
                }
            }
        }
    }

    // ------------------------------------------------------------------ one question

    private static ImportedQuestion question(int index, String category, String type, Node q) {
        String name = q.text("name/text");
        QuestionType target = switch (type) {
            case "multichoice" -> bool(q.text("single"), true) ? QuestionType.SINGLE_CHOICE : QuestionType.MULTI_CHOICE;
            case "truefalse" -> QuestionType.TRUE_FALSE;
            case "shortanswer" -> QuestionType.SHORT_ANSWER;
            case "numerical" -> QuestionType.NUMERICAL;
            case "matching" -> QuestionType.MATCHING;
            case "ordering" -> QuestionType.ORDERING;
            case "essay" -> QuestionType.ESSAY;
            case "description" -> QuestionType.DESCRIPTION;
            default -> null;
        };
        if (target == null) return ImportedQuestion.unsupported(index, category, name, type);

        Lossy lossy = new Lossy();
        Node qt = q.child("questiontext");
        HtmlToMarkdown.Result text = qt == null ? new HtmlToMarkdown.Result("", List.of(), false)
                : HtmlToMarkdown.fromFormat(qt.text("text"), qt.attr("format", "html"));
        lossy.mark(text.simplified());
        List<ImportedQuestion.Image> images = images(text.images(), qt, lossy);
        String feedback = markdown(q.child("generalfeedback"), lossy);
        BigDecimal points = points(q.child("defaultgrade"));

        QuestionData data = switch (target) {
            case SINGLE_CHOICE, MULTI_CHOICE -> choice(q, lossy);
            case TRUE_FALSE -> trueFalse(q, lossy);
            case SHORT_ANSWER -> shortAnswer(q, lossy);
            case NUMERICAL -> numerical(q, lossy);
            case MATCHING -> matching(q, lossy);
            case ORDERING -> ordering(q, lossy);
            case ESSAY -> essay(q, lossy);
            case DESCRIPTION -> new QuestionData.Description();
        };
        return ImportedQuestion.of(index, category, target, name, text.markdown(), points, feedback, data, images, lossy.value);
    }

    /** Something was lost in the conversion (formatting, images in feedback or options, units, attachments…). */
    private static final class Lossy {
        boolean value;

        void mark(boolean lost) { value |= lost; }
    }

    private static QuestionData choice(Node q, Lossy lossy) {
        List<Node> answers = q.items("answer");
        List<String> ids = ImportedQuestion.ids(answers.size());
        List<QuestionData.Choice.Option> options = new ArrayList<>();
        for (int k = 0; k < answers.size(); k++) {
            Node a = answers.get(k);
            options.add(new QuestionData.Choice.Option(ids.get(k), option(a, lossy), ImportedQuestion.fraction(a.attr("fraction", "0")),
                    markdown(a.child("feedback"), lossy)));
        }
        return new QuestionData.Choice(options, bool(q.text("shuffleanswers"), true));
    }

    /** The {@code true} answer with fraction 100 is the correct one; each answer carries its feedback. */
    private static QuestionData trueFalse(Node q, Lossy lossy) {
        Boolean correct = null;
        String feedbackTrue = null;
        String feedbackFalse = null;
        for (Node a : q.items("answer")) {
            String which = HtmlToMarkdown.plain(a.text("text")).markdown().toLowerCase(Locale.ROOT);
            BigDecimal fraction = ImportedQuestion.fraction(a.attr("fraction", "0"));
            boolean full = fraction != null && fraction.compareTo(BigDecimal.ONE) == 0;
            if (which.equals("true")) {
                feedbackTrue = markdown(a.child("feedback"), lossy);
                if (full) correct = true;
            } else if (which.equals("false")) {
                feedbackFalse = markdown(a.child("feedback"), lossy);
                if (full) correct = false;
            }
        }
        return new QuestionData.TrueFalse(correct, feedbackTrue, feedbackFalse);
    }

    private static QuestionData shortAnswer(Node q, Lossy lossy) {
        List<QuestionData.ShortAnswer.Accepted> accepted = new ArrayList<>();
        for (Node a : q.items("answer")) {
            accepted.add(new QuestionData.ShortAnswer.Accepted(option(a, lossy), ImportedQuestion.fraction(a.attr("fraction", "0")),
                    markdown(a.child("feedback"), lossy)));
        }
        return new QuestionData.ShortAnswer(accepted, bool(q.text("usecase"), false), false);
    }

    /** No units: if it brings any, they are ignored ({@code simplified}). The wildcard answer {@code *} does not exist here: it is discarded. */
    private static QuestionData numerical(Node q, Lossy lossy) {
        Node units = q.child("units");
        if (units != null && !units.all("unit").isEmpty()) lossy.mark(true);
        List<QuestionData.Numerical.NumAnswer> answers = new ArrayList<>();
        for (Node a : q.items("answer")) {
            String value = HtmlToMarkdown.plain(a.text("text")).markdown();
            if (value.equals("*")) {
                lossy.mark(true);
                continue;
            }
            String tol = a.text("tolerance").strip();
            answers.add(new QuestionData.Numerical.NumAnswer(ImportedQuestion.number(value),
                    tol.isEmpty() ? BigDecimal.ZERO : ImportedQuestion.number(tol), ImportedQuestion.fraction(a.attr("fraction", "0")),
                    markdown(a.child("feedback"), lossy)));
        }
        return new QuestionData.Numerical(answers);
    }

    /** Each {@code subquestion} is a pair; without text, its answer is a distractor. */
    private static QuestionData matching(Node q, Lossy lossy) {
        List<Node> subs = q.items("subquestion");
        List<String> ids = ImportedQuestion.ids(subs.size());
        List<QuestionData.Matching.Pair> pairs = new ArrayList<>();
        List<String> distractors = new ArrayList<>();
        for (int k = 0; k < subs.size(); k++) {
            Node s = subs.get(k);
            HtmlToMarkdown.Result prompt = HtmlToMarkdown.plainFromFormat(s.text("text"), s.attr("format", "html"));
            HtmlToMarkdown.Result answer = HtmlToMarkdown.plain(s.text("answer/text"));
            lossy.mark(prompt.simplified() || answer.simplified());
            if (prompt.markdown().isEmpty()) distractors.add(answer.markdown());
            else pairs.add(new QuestionData.Matching.Pair(ids.get(k), prompt.markdown(), answer.markdown()));
        }
        return new QuestionData.Matching(pairs, distractors);
    }

    /** {@code qtype_ordering}: each answer's fraction is its correct position. */
    private static QuestionData ordering(Node q, Lossy lossy) {
        record Positioned(BigDecimal position, int order, String text) { }
        List<Node> answers = q.items("answer");
        List<Positioned> positioned = new ArrayList<>();
        for (int k = 0; k < answers.size(); k++) {
            BigDecimal pos = ImportedQuestion.number(answers.get(k).attr("fraction", ""));
            positioned.add(new Positioned(pos == null ? BigDecimal.valueOf(k) : pos, k, option(answers.get(k), lossy)));
        }
        positioned.sort(Comparator.comparing(Positioned::position).thenComparingInt(Positioned::order));
        List<String> ids = ImportedQuestion.ids(positioned.size());
        List<QuestionData.Ordering.OrderItem> items = new ArrayList<>();
        for (int k = 0; k < positioned.size(); k++) items.add(new QuestionData.Ordering.OrderItem(ids.get(k), positioned.get(k).text()));
        return new QuestionData.Ordering(items);
    }

    /** Moodle 4 word limits (empty or 0: no limit); with attachments or without inline text, {@code simplified}. */
    private static QuestionData essay(Node q, Lossy lossy) {
        BigDecimal attachments = ImportedQuestion.number(q.text("attachments"));
        if ((attachments != null && attachments.signum() != 0) || "noinline".equalsIgnoreCase(q.text("responseformat").strip())) {
            lossy.mark(true);
        }
        return new QuestionData.Essay(words(q.text("minwordlimit")), words(q.text("maxwordlimit")), markdown(q.child("graderinfo"), lossy));
    }

    // ------------------------------------------------------------------ fields

    private static Integer words(String raw) {
        BigDecimal v = ImportedQuestion.number(raw);
        if (v == null || v.signum() == 0) return null;
        try {
            return v.intValueExact();
        } catch (ArithmeticException e) {
            return -1;   // out of range: the validator reports it as invalid:data.minWords / maxWords
        }
    }

    /** Moodle score: null if missing; if not a number, 0 (which validation rejects as {@code invalid:defaultPoints}). */
    private static BigDecimal points(Node grade) {
        if (grade == null || grade.own().isBlank()) return null;
        BigDecimal v = ImportedQuestion.number(grade.own());
        return v == null ? BigDecimal.ZERO : v;
    }

    /** Text of an option ({@code <answer><text>}), plain. */
    private static String option(Node a, Lossy lossy) {
        HtmlToMarkdown.Result r = HtmlToMarkdown.plainFromFormat(a.text("text"), a.attr("format", "html"));
        lossy.mark(r.simplified());
        return r.markdown();
    }

    /** A formatted field ({@code <x format><text>}) as Markdown; its images are not imported. Null if blank. */
    private static String markdown(Node field, Lossy lossy) {
        if (field == null) return null;
        HtmlToMarkdown.Result r = HtmlToMarkdown.fromFormat(field.text("text"), field.attr("format", "html"));
        lossy.mark(r.simplified() || !r.images().isEmpty());
        return ImportedQuestion.blankToNull(r.markdown());
    }

    /**
     * The images referenced by the question text, with their base64 file and a supported raster type; the others are lost. Each
     * reference ({@code @@PLUGINFILE@@/folder/name}, already decoded) is matched with the {@code <file>} of that folder ({@code path})
     * and that name; if none is in that folder, with the only one of that name (if there are several, no guess is made).
     */
    private static List<ImportedQuestion.Image> images(List<String> refs, Node questionText, Lossy lossy) {
        if (refs.isEmpty()) return List.of();
        Map<String, Node> files = new LinkedHashMap<>();
        Map<String, List<Node>> byName = new LinkedHashMap<>();
        if (questionText != null) {
            for (Node f : questionText.all("file")) {
                String name = f.attr("name", "");
                files.putIfAbsent(folder(f.attr("path", "/")) + name, f);
                byName.computeIfAbsent(name, k -> new ArrayList<>()).add(f);
            }
        }
        List<ImportedQuestion.Image> out = new ArrayList<>();
        for (String ref : refs) {
            int slash = ref.lastIndexOf('/');
            String filename = slash >= 0 ? ref.substring(slash + 1) : ref;
            Node file = files.get(folder(slash >= 0 ? ref.substring(0, slash) : "") + filename);
            if (file == null && byName.getOrDefault(filename, List.of()).size() == 1) file = byName.get(filename).getFirst();
            String ext = filename.contains(".") ? filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
            String contentType = IMAGE_TYPES.get(ext);
            if (file == null || contentType == null || !"base64".equalsIgnoreCase(file.attr("encoding", "base64"))) {
                lossy.mark(true);
                continue;
            }
            try {
                byte[] bytes = Base64.getMimeDecoder().decode(file.own().strip());
                if (bytes.length == 0) {
                    lossy.mark(true);
                    continue;
                }
                out.add(new ImportedQuestion.Image(filename, contentType, bytes));
            } catch (IllegalArgumentException e) {
                lossy.mark(true);
            }
        }
        return out;
    }

    /** Normalized Moodle folder: with {@code /} at the start and end ({@code ""}, {@code "/"} and {@code "b"} → {@code "/"}, {@code "/b/"}). */
    private static String folder(String path) {
        String p = path == null ? "" : path.strip();
        if (!p.startsWith("/")) p = "/" + p;
        return p.endsWith("/") ? p : p + "/";
    }

    private static boolean bool(String raw, boolean fallback) {
        String v = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        if (v.equals("1") || v.equals("true")) return true;
        if (v.equals("0") || v.equals("false")) return false;
        return fallback;
    }
}
