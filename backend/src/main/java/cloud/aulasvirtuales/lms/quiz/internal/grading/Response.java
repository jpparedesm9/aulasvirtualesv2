package cloud.aulasvirtuales.lms.quiz.internal.grading;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Respuesta de una persona a una casilla; el discriminador {@code type} elige el record. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = Response.Chosen.class, name = "chosen"),
    @JsonSubTypes.Type(value = Response.Bool.class, name = "bool"),
    @JsonSubTypes.Type(value = Response.Text.class, name = "text"),
    @JsonSubTypes.Type(value = Response.Matched.class, name = "matched"),
    @JsonSubTypes.Type(value = Response.Ordered.class, name = "ordered")
})
public sealed interface Response {

    record Chosen(Set<String> optionIds) implements Response {}

    record Bool(Boolean value) implements Response {}

    /** Respuesta corta, numérica y ensayo. */
    record Text(String value) implements Response {}

    record Matched(Map<String, String> pairIdToAnswer) implements Response {}

    record Ordered(List<String> itemIds) implements Response {}
}
