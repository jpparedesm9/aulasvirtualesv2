package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Cohorts;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EventAudienceTest {

    final Enrollments enrollments = mock(Enrollments.class);
    final Courses courses = mock(Courses.class);
    final UserAccounts users = mock(UserAccounts.class);
    final Cohorts cohorts = mock(Cohorts.class);
    final CourseGroups groups = mock(CourseGroups.class);
    final EventAudience audience = new EventAudience(enrollments, courses, users, cohorts, groups);

    static EventStore.Row row(UUID courseId) { return row(courseId, null); }

    static EventStore.Row row(UUID courseId, UUID cohortId) {
        return new EventStore.Row(UUID.randomUUID(), courseId, "t", null, null, 0, null, null, null, null, null, null,
                null, null, 0, null, null, null, false, cohortId, null, null, null, null);
    }

    static EventStore.Row groupRow(UUID courseId, UUID groupId) { return row(courseId, null).withAudience(null, groupId); }

    @Test
    void visibleCourseNeedsNoPerUserCheck() {
        UUID c = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID(), actor = UUID.randomUUID();
        when(courses.isHidden(c)).thenReturn(false);
        when(enrollments.enrolledUserIds(c)).thenReturn(List.of(a, b, actor));

        assertThat(audience.recipients(row(c), actor)).containsExactly(a, b);
        verify(courses, never()).isHiddenFor(any(), any());
        verifyNoInteractions(cohorts, groups);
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

    @Test
    void includesRejectsAForeignCohortEvenIfEnrolled() {
        UUID c = UUID.randomUUID(), me = UUID.randomUUID(), mine = UUID.randomUUID(), other = UUID.randomUUID();
        when(enrollments.isEnrolled(me, c)).thenReturn(true);
        var viewer = new EventAudience.Viewer(me, Set.of(mine));

        assertThat(audience.includes(row(c, other), viewer)).isFalse();
        assertThat(audience.includes(row(null, other), viewer)).isFalse();
        assertThat(audience.includes(row(c, mine), viewer)).isTrue();
        assertThat(audience.includes(row(c), viewer)).isTrue();
        assertThat(audience.includes(row(null, mine), viewer)).isTrue();
        assertThat(audience.includes(row(null), viewer)).isTrue();
    }

    @Test
    void includesStillNeedsEnrolmentAndAVisibleCourse() {
        UUID c = UUID.randomUUID(), me = UUID.randomUUID(), k = UUID.randomUUID();
        var viewer = new EventAudience.Viewer(me, Set.of(k));
        when(enrollments.isEnrolled(me, c)).thenReturn(false);
        assertThat(audience.includes(row(c, k), viewer)).isFalse();
        when(enrollments.isEnrolled(me, c)).thenReturn(true);
        when(courses.isHiddenFor(c, me)).thenReturn(true);
        assertThat(audience.includes(row(c, k), viewer)).isFalse();
    }

    @Test
    void recipientsWithCohortAreTheIntersectionWithItsMembers() {
        UUID c = UUID.randomUUID(), k = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID(), x = UUID.randomUUID(), actor = UUID.randomUUID();
        when(courses.isHidden(c)).thenReturn(false);
        when(enrollments.enrolledUserIds(c)).thenReturn(List.of(a, b, actor));
        when(cohorts.memberIds(k)).thenReturn(List.of(x, b, actor));
        when(users.activeUserIds()).thenReturn(List.of(a, b, actor));

        assertThat(audience.recipients(row(c, k), actor)).containsExactly(b);
        assertThat(audience.recipients(row(null, k), null)).containsExactly(b, actor);
    }

    @Test
    void includesAsksTheSectionRuleOncePerSectionAndPerViewer() {
        UUID c = UUID.randomUUID(), g = UUID.randomUUID(), other = UUID.randomUUID(), me = UUID.randomUUID();
        when(enrollments.isEnrolled(me, c)).thenReturn(true);
        when(groups.seesGroup(me, c, g)).thenReturn(true);
        when(groups.seesGroup(me, c, other)).thenReturn(false);
        var viewer = new EventAudience.Viewer(me, Set.of());

        assertThat(audience.includes(groupRow(c, g), viewer)).isTrue();
        assertThat(audience.includes(groupRow(c, g), viewer)).isTrue();
        assertThat(audience.includes(groupRow(c, other), viewer)).isFalse();
        assertThat(audience.includes(groupRow(c, other), viewer)).isFalse();
        verify(groups, times(1)).seesGroup(me, c, g);
        verify(groups, times(1)).seesGroup(me, c, other);
    }

    @Test
    void includesStillNeedsEnrolmentEvenIfTheSectionIsSeen() {
        UUID c = UUID.randomUUID(), g = UUID.randomUUID(), me = UUID.randomUUID();
        when(groups.seesGroup(me, c, g)).thenReturn(true);
        when(enrollments.isEnrolled(me, c)).thenReturn(false);
        assertThat(audience.includes(groupRow(c, g), new EventAudience.Viewer(me, Set.of()))).isFalse();
    }

    @Test
    void recipientsWithASectionAreTheEnrolledWhoSeeIt() {
        UUID c = UUID.randomUUID(), g = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID(), actor = UUID.randomUUID();
        when(courses.isHidden(c)).thenReturn(false);
        when(groups.enrolledWhoSeeGroup(c, g)).thenReturn(List.of(a, actor, b));

        assertThat(audience.recipients(groupRow(c, g), actor)).containsExactly(a, b);
        verify(enrollments, never()).enrolledUserIds(any());
        verifyNoInteractions(cohorts);
    }
}
