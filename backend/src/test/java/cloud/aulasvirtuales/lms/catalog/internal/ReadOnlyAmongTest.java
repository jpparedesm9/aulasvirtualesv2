package cloud.aulasvirtuales.lms.catalog.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.internal.domain.AcademicPeriod;
import cloud.aulasvirtuales.lms.catalog.internal.domain.Course;
import cloud.aulasvirtuales.lms.catalog.internal.repo.AcademicPeriodRepository;
import cloud.aulasvirtuales.lms.catalog.internal.repo.CourseCategoryRepository;
import cloud.aulasvirtuales.lms.catalog.internal.repo.CourseRepository;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

/**
 * {@code readOnlyAmong} lo llaman vistas y repasos frecuentes (el calendario en cada página, la publicación programada, los recordatorios):
 * sin ningún periodo cerrado en la institución responde vacío con una sola consulta pequeña y no carga los cursos.
 */
class ReadOnlyAmongTest {

    final CourseRepository courses = mock(CourseRepository.class);
    final AcademicPeriodRepository periods = mock(AcademicPeriodRepository.class);
    final CatalogService catalog = new CatalogService(mock(CourseCategoryRepository.class), courses, periods, mock(Permissions.class),
            mock(ApplicationEventPublisher.class));

    private static Course course(UUID periodId) {
        Course c = new Course(UUID.randomUUID(), null, 1L, "C" + UUID.randomUUID().toString().substring(0, 6), "Curso");
        c.setPeriodId(periodId);
        return c;
    }

    @Test
    void withoutClosedPeriodsItDoesNotLoadTheCourses() {
        when(periods.findIdsByStatus(AcademicPeriod.Status.CLOSED)).thenReturn(Set.of());
        assertThat(catalog.readOnlyAmong(List.of(UUID.randomUUID(), UUID.randomUUID()))).isEmpty();
        verify(courses, never()).findAllById(any());
    }

    @Test
    void anEmptyListMakesNoQueryAtAll() {
        assertThat(catalog.readOnlyAmong(List.of())).isEmpty();
        verifyNoInteractions(courses, periods);
    }

    @Test
    void withAClosedPeriodOnlyItsCoursesAreReadOnly() {
        UUID closed = UUID.randomUUID();
        Course inClosed = course(closed), inOpen = course(UUID.randomUUID()), without = course(null);
        when(periods.findIdsByStatus(AcademicPeriod.Status.CLOSED)).thenReturn(Set.of(closed));
        when(courses.findAllById(any())).thenReturn(List.of(inClosed, inOpen, without));
        assertThat(catalog.readOnlyAmong(List.of(inClosed.getId(), inOpen.getId(), without.getId()))).containsExactly(inClosed.getId());
    }
}
