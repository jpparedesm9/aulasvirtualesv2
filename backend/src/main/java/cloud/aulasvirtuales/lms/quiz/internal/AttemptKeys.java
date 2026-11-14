package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.OptionOrder;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.OptionOrder.Key;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import cloud.aulasvirtuales.lms.quiz.internal.grading.Response;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Identificadores opacos por intento (puro). El estudiante nunca ve los ids del banco: quien escribe la pregunta los elige (p. ej.
 * {@code 1, 2, 3} en un ordenar) y delatarían la clave. Al empezar, cada opción, elemento, enunciado de emparejar y respuesta suelta
 * recibe una clave aleatoria propia del intento ({@link Key}: {@code key} se muestra, {@code ref} es el id del banco o, en las
 * respuestas de emparejar, su texto). Lo guardado sigue en la forma del banco (la que corrigen {@code Graders} y la recalificación):
 * la respuesta se traduce al entrar ({@link #toBank}) y al salir ({@link #toShown}).
 */
final class AttemptKeys {

    private AttemptKeys() { }

    /**
     * El orden del intento con sus claves. Opción múltiple: barajada si lo piden el cuestionario y la pregunta. Ordenar: siempre
     * barajado y, con 3 o más elementos, nunca en el orden correcto (con 2, al azar: si no, siempre saldría el inverso). Emparejar: los enunciados (barajados como las opciones) y las respuestas sueltas sin
     * repetir, siempre barajadas. Las demás preguntas no tienen orden (nulo).
     */
    static OptionOrder build(QuestionData data, boolean shuffleOptions, Random random) {
        Set<String> used = new HashSet<>();
        return switch (data) {
            case QuestionData.Choice ch -> new OptionOrder(keys(shuffled(ch.options().stream().map(QuestionData.Choice.Option::id).toList(),
                    shuffleOptions && ch.shuffle(), random), used, random), null);
            case QuestionData.Ordering o -> {
                List<String> correct = o.items().stream().map(QuestionData.Ordering.OrderItem::id).toList();
                List<String> order = shuffled(correct, true, random);
                // Con 3 o más, nunca el correcto (sin tocarlo no suma). Con 2, forzarlo mostraría siempre el inverso: delataría la
                // respuesta, así que va a cara o cruz.
                if (order.size() > 2 && order.equals(correct)) Collections.rotate(order, 1);
                yield new OptionOrder(keys(order, used, random), null);
            }
            case QuestionData.Matching m -> {
                Set<String> answers = new LinkedHashSet<>();
                m.pairs().forEach(p -> answers.add(p.answer()));
                if (m.distractors() != null) answers.addAll(m.distractors());
                yield new OptionOrder(keys(shuffled(m.pairs().stream().map(QuestionData.Matching.Pair::id).toList(), shuffleOptions, random),
                        used, random), keys(shuffled(List.copyOf(answers), true, random), used, random));
            }
            default -> null;
        };
    }

    /** La respuesta que manda el estudiante (claves del intento) en la forma del banco; {@link IllegalArgumentException} si una clave no es de la pregunta. */
    static Response toBank(OptionOrder order, Response shown) {
        return translate(order, shown, Key::key, Key::ref);
    }

    /** La respuesta guardada (forma del banco) con las claves del intento; lo que ya no está en el orden se omite. */
    static Response toShown(OptionOrder order, Response bank) {
        try {
            return translate(order, bank, Key::ref, Key::key);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Response translate(OptionOrder order, Response r, Function<Key, String> from, Function<Key, String> to) {
        if (r == null || order == null) return r;
        Map<String, String> items = map(order.order(), from, to);
        return switch (r) {
            case Response.Chosen c -> new Response.Chosen(c.optionIds() == null ? null
                    : c.optionIds().stream().map(id -> lookup(items, id)).collect(Collectors.toCollection(LinkedHashSet::new)));
            case Response.Ordered o -> new Response.Ordered(o.itemIds() == null ? null
                    : o.itemIds().stream().map(id -> lookup(items, id)).toList());
            case Response.Matched m -> {
                if (m.pairIdToAnswer() == null) yield new Response.Matched(null);
                Map<String, String> answers = map(order.answers(), from, to);
                Map<String, String> out = new LinkedHashMap<>();
                m.pairIdToAnswer().forEach((k, v) -> out.put(lookup(items, k), lookup(answers, v)));
                yield new Response.Matched(out);
            }
            default -> r;
        };
    }

    private static Map<String, String> map(List<Key> keys, Function<Key, String> from, Function<Key, String> to) {
        Map<String, String> out = new LinkedHashMap<>();
        if (keys != null) keys.forEach(k -> out.put(from.apply(k), to.apply(k)));
        return out;
    }

    private static String lookup(Map<String, String> map, String id) {
        String v = id == null ? null : map.get(id);
        if (v == null) throw new IllegalArgumentException("Clave desconocida");
        return v;
    }

    private static List<Key> keys(List<String> refs, Set<String> used, Random random) {
        List<Key> out = new ArrayList<>(refs.size());
        for (String ref : refs) {
            String key;
            do {
                byte[] b = new byte[6];
                random.nextBytes(b);
                key = HexFormat.of().formatHex(b);
            } while (!used.add(key));
            out.add(new Key(key, ref));
        }
        return out;
    }

    private static List<String> shuffled(List<String> ids, boolean shuffle, Random random) {
        List<String> out = new ArrayList<>(ids);
        if (shuffle) Collections.shuffle(out, random);
        return out;
    }
}
