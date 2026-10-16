package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EventAudienceTest {

    final Enrollments enrollments = mock(Enrollments.class);
    final Courses courses = mock(Courses.class);
    final UserAccounts users = mock(UserAccounts.class);
    final EventAudience audience = new EventAudience(enrollments, courses, users);

    static EventStore.Row row(UUID courseId) {
        return new EventStore.Row(UUID.randomUUID(), courseId, "t", null, null, 0, null, null, null, null, null, null,
                null, null, 0, null, null, null, false, null);
    }

    @Test
    void visibleCourseNeedsNoPerUserCheck() {
        UUID c = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID(), actor = UUID.randomUUID();
        when(courses.isHidden(c)).thenReturn(false);
        when(enrollments.enrolledUserIds(c)).thenReturn(List.of(a, b, actor));

        assertThat(audience.recipients(row(c), actor)).containsExactly(a, b);
        verify(courses, never()).isHiddenFor(any(), any());
    }

    @Test
    void hiddenCourseChecksEachUser() {
        UUID c = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
        when(courses.isHidden(c)).thenReturn(true);
        when(enrollments.enrolledUserIds(c)).thenReturn(List.of(a, b));
        when(courses.isHiddenFor(c, a)).thenReturn(false);
        when(courses.isHiddenFor(c, b)).thenReturn(true);

        assertThat(audience.recipients(row(c), null)).containsExactly(a);
    }

    @Test
    void institutionEventGoesToActiveUsers() {
        UUID a = UUID.randomUUID(), actor = UUID.randomUUID();
        when(users.activeUserIds()).thenReturn(List.of(a, actor));

        assertThat(audience.recipients(row(null), actor)).containsExactly(a);
        verifyNoInteractions(courses);
    }
}
