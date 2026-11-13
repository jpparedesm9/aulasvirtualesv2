package cloud.aulasvirtuales.lms.grading.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.grading.ActivityGradeSource;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityColumn;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.Closed;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.State;
import cloud.aulasvirtuales.lms.material.ItemKind;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** La fachada une las fuentes: columnas en el orden del curso, una llamada por fuente para las celdas y los cierres de todas. */
class ActivityGradesFacadeTest {

    static final Instant NOW = Instant.parse("2099-03-01T12:00:00Z");
    final UUID course = UUID.randomUUID();
    final UUID other = UUID.randomUUID();
    final UUID ana = UUID.randomUUID();
    final UUID beto = UUID.randomUUID();

    @Test
    void mixesTwoSourcesAndSortsBySectionAndPosition() {
        ActivityColumn a11 = column(ItemKind.ASSIGNMENT, 1, 1);
        ActivityColumn a23 = column(ItemKind.ASSIGNMENT, 2, 3);
        ActivityColumn b12 = column(ItemKind.FORUM, 1, 2);       // otro tipo cualquiera: la fachada no mira el tipo
        ActivityColumn b21 = column(ItemKind.FORUM, 2, 1);
        ActivityColumn bOther = column(ItemKind.FORUM, 0, 0);
        Fake first = new Fake(ItemKind.ASSIGNMENT, Map.of(course, List.of(a11, a23)));
        Fake second = new Fake(ItemKind.FORUM, Map.of(course, List.of(b12, b21), other, List.of(bOther)));
        ActivityGradesFacade grades = new ActivityGradesFacade(List.of(first, second));

        assertThat(grades.columns(course, NOW)).containsExactly(a11, b12, b21, a23);
        Map<UUID, List<ActivityColumn>> both = grades.columns(List.of(course, other), NOW);
        assertThat(both.get(course)).containsExactly(a11, b12, b21, a23);
        assertThat(both.get(other)).containsExactly(bOther);
        assertThat(grades.columns(UUID.randomUUID(), NOW)).isEmpty();
    }

    @Test
    void cellsCallEachSourceOnceAndMergeEveryPerson() {
        UUID task = UUID.randomUUID();
        UUID quiz = UUID.randomUUID();
        ActivityCell graded = new ActivityCell(State.GRADED, new BigDecimal("8"), "Bien", NOW);
        ActivityCell missed = new ActivityCell(State.MISSED, null, null, null);
        Fake first = new Fake(ItemKind.ASSIGNMENT, Map.of());
        first.cells = Map.of(ana, Map.of(task, graded), beto, Map.of());
        Fake second = new Fake(ItemKind.FORUM, Map.of());
        second.cells = Map.of(ana, Map.of(quiz, missed));
        ActivityGradesFacade grades = new ActivityGradesFacade(List.of(first, second));

        Map<UUID, Map<UUID, ActivityCell>> cells = grades.cells(course, List.of(ana, beto), NOW);
        assertThat(cells.get(ana)).containsEntry(task, graded).containsEntry(quiz, missed).hasSize(2);
        assertThat(cells).containsKey(beto);
        assertThat(cells.get(beto)).isEmpty();
        assertThat(first.cellsCalls).isEqualTo(1);
        assertThat(second.cellsCalls).isEqualTo(1);

        first.cellsOf = Map.of(course, Map.of(task, graded));
        second.cellsOf = Map.of(course, Map.of(quiz, missed), other, Map.of(quiz, missed));
        Map<UUID, Map<UUID, ActivityCell>> mine = grades.cellsOf(ana, List.of(course, other), NOW);
        assertThat(mine.get(course)).containsEntry(task, graded).containsEntry(quiz, missed);
        assertThat(mine.get(other)).containsOnlyKeys(quiz);
        assertThat(first.cellsOfCalls).isEqualTo(1);
        assertThat(second.cellsOfCalls).isEqualTo(1);
    }

    @Test
    void closedBetweenConcatenatesEverySource() {
        Closed task = new Closed(course, UUID.randomUUID(), null, false, NOW);
        Closed quiz = new Closed(course, UUID.randomUUID(), ana, false, NOW);
        Fake first = new Fake(ItemKind.ASSIGNMENT, Map.of());
        first.closed = List.of(task);
        Fake second = new Fake(ItemKind.FORUM, Map.of());
        second.closed = List.of(quiz);

        assertThat(new ActivityGradesFacade(List.of(first, second)).closedBetween(NOW.minusSeconds(60), NOW)).containsExactly(task, quiz);
    }

    static ActivityColumn column(ItemKind kind, int sectionPosition, int position) {
        return new ActivityColumn(UUID.randomUUID(), kind, kind + " " + sectionPosition + "." + position, BigDecimal.TEN, null, null, true, true, null,
                sectionPosition, position);
    }

    /** Fuente falsa que cuenta cuántas veces se le piden las celdas. */
    static final class Fake implements ActivityGradeSource {
        final ItemKind kind;
        final Map<UUID, List<ActivityColumn>> columns;
        Map<UUID, Map<UUID, ActivityCell>> cells = Map.of();
        Map<UUID, Map<UUID, ActivityCell>> cellsOf = Map.of();
        List<Closed> closed = List.of();
        int cellsCalls, cellsOfCalls;

        Fake(ItemKind kind, Map<UUID, List<ActivityColumn>> columns) {
            this.kind = kind;
            this.columns = columns;
        }

        @Override public ItemKind kind() { return kind; }

        @Override public List<ActivityColumn> columns(UUID courseId, Instant now) { return columns.getOrDefault(courseId, List.of()); }

        @Override
        public Map<UUID, List<ActivityColumn>> columns(Collection<UUID> courseIds, Instant now) {
            Map<UUID, List<ActivityColumn>> out = new java.util.LinkedHashMap<>();
            for (UUID c : courseIds) if (columns.containsKey(c)) out.put(c, columns.get(c));
            return out;
        }

        @Override
        public Map<UUID, Map<UUID, ActivityCell>> cells(UUID courseId, Collection<UUID> userIds, Instant now) {
            cellsCalls++;
            return cells;
        }

        @Override
        public Map<UUID, Map<UUID, ActivityCell>> cellsOf(UUID userId, Collection<UUID> courseIds, Instant now) {
            cellsOfCalls++;
            return cellsOf;
        }

        @Override public List<Closed> closedBetween(Instant after, Instant upTo) { return closed; }
    }
}
