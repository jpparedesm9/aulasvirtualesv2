package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.access.RoleView;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.GroupRef;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Implementación JDBC de {@link CourseGroups}: SQL directo sobre {@code course_group}, {@code course_group_member} y
 * {@code enrollment}; la RLS acota la institución. Aquí vive la regla de visibilidad por paralelo.
 */
@Component
@Transactional(readOnly = true)
class CourseGroupQueries implements CourseGroups {
    private static final String SEPARATE = "SEPARATE";

    private final JdbcClient jdbc;
    private final Courses courses;
    private final Permissions permissions;

    CourseGroupQueries(JdbcTemplate template, Courses courses, Permissions permissions) {
        this.jdbc = JdbcClient.create(template);
        this.courses = courses;
        this.permissions = permissions;
    }

    @Override
    public List<GroupRef> of(UUID courseId) {
        return jdbc.sql("SELECT id, name FROM course_group WHERE course_id = :course ORDER BY sort_order, lower(name), name, id")
                .param("course", courseId).query(CourseGroupQueries::ref).list();
    }

    @Override
    public List<GroupRef> groupsOf(UUID userId, UUID courseId) {
        return jdbc.sql("""
                SELECT g.id, g.name FROM course_group g JOIN course_group_member m ON m.group_id = g.id
                WHERE g.course_id = :course AND m.user_id = :user
                ORDER BY g.sort_order, lower(g.name), g.name, g.id""")
                .param("course", courseId).param("user", userId).query(CourseGroupQueries::ref).list();
    }

    @Override
    public Map<UUID, List<GroupRef>> groupsByUser(UUID courseId, Collection<UUID> userIds) {
        if (userIds.isEmpty()) return Map.of();
        Map<UUID, List<GroupRef>> out = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT m.user_id, g.id, g.name FROM course_group_member m JOIN course_group g ON g.id = m.group_id
                WHERE m.course_id = :course AND m.user_id IN (:users)
                ORDER BY g.sort_order, lower(g.name), g.name, g.id""")
                .param("course", courseId).param("users", List.copyOf(userIds))
                .query((rs, n) -> out.computeIfAbsent(rs.getObject("user_id", UUID.class), k -> new ArrayList<>()).add(ref(rs, n)))
                .list();
        return out;
    }

    @Override
    public boolean isRestricted(UUID viewerId, UUID courseId) {
        return restricted(viewerId, courses.require(courseId));
    }

    @Override
    public List<UUID> visibleStudentIds(UUID viewerId, UUID courseId, UUID group) {
        return students(viewerId, courses.require(courseId), group, null);
    }

    @Override
    public boolean canSeeStudent(UUID viewerId, UUID courseId, UUID studentId) {
        return !students(viewerId, courses.require(courseId), null, studentId).isEmpty();
    }

    @Override
    public boolean seesGroup(UUID viewerId, UUID courseId, UUID groupId) {
        if (groupId == null || NO_GROUP.equals(groupId)) return false;
        CourseView c = courses.require(courseId);
        boolean inCourse = jdbc.sql("SELECT EXISTS(SELECT 1 FROM course_group WHERE id = :group AND course_id = :course)")
                .param("group", groupId).param("course", courseId).query(Boolean.class).single();
        if (!inCourse) return false;
        boolean member = jdbc.sql("SELECT EXISTS(SELECT 1 FROM course_group_member WHERE group_id = :group AND user_id = :user)")
                .param("group", groupId).param("user", viewerId).query(Boolean.class).single();
        if (member) return true;
        boolean staff = permissions.has(viewerId, Capabilities.ENROL_VIEW, c.nodeId())
                || permissions.has(viewerId, Capabilities.ASSIGNMENT_GRADE, c.nodeId());
        return staff && !restricted(viewerId, c);       // un restringido solo ve los suyos, y esos ya eran «miembro»
    }

    // ================================================================== regla

    private boolean restricted(UUID viewerId, CourseView c) {
        if (!SEPARATE.equals(c.groupMode())) return false;
        if (permissions.has(viewerId, Capabilities.GROUP_ACCESS_ALL, c.nodeId())) return false;
        List<String> teacherRoles = rolesOf("EDITING_TEACHER", "TEACHER");
        if (teacherRoles.isEmpty()) return false;
        return jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM enrollment e WHERE e.course_id = :course AND e.user_id = :user
                              AND e.effective AND e.role_code IN (:roles))
                   AND EXISTS(SELECT 1 FROM course_group_member m WHERE m.course_id = :course AND m.user_id = :user)""")
                .param("course", c.id()).param("user", viewerId).param("roles", teacherRoles).query(Boolean.class).single();
    }

    /**
     * Estudiantes con matrícula vigente (la misma definición que {@code Enrollments.enrolledStudentIds}), acotados a los
     * paralelos de quien mira si está restringido, y luego a {@code group}. {@code only} reduce la consulta a una persona.
     */
    private List<UUID> students(UUID viewerId, CourseView c, UUID group, UUID only) {
        List<String> studentRoles = rolesOf("STUDENT");
        if (studentRoles.isEmpty()) return List.of();
        StringBuilder sql = new StringBuilder("""
                SELECT DISTINCT e.user_id FROM enrollment e
                WHERE e.course_id = :course AND e.effective AND e.role_code IN (:roles)""");
        if (only != null) sql.append(" AND e.user_id = :only");
        if (restricted(viewerId, c)) {
            sql.append(" ").append("""
                    AND EXISTS (SELECT 1 FROM course_group_member s JOIN course_group_member v ON v.group_id = s.group_id
                                 WHERE s.course_id = e.course_id AND s.user_id = e.user_id AND v.user_id = :viewer)""");
        }
        if (NO_GROUP.equals(group)) {
            sql.append(" AND NOT EXISTS (SELECT 1 FROM course_group_member n WHERE n.course_id = e.course_id AND n.user_id = e.user_id)");
        } else if (group != null) {
            sql.append(" AND EXISTS (SELECT 1 FROM course_group_member g WHERE g.course_id = e.course_id AND g.user_id = e.user_id AND g.group_id = :group)");
        }
        sql.append(" ORDER BY e.user_id");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).param("course", c.id()).param("roles", studentRoles);
        if (only != null) spec = spec.param("only", only);
        if (sql.indexOf(":viewer") >= 0) spec = spec.param("viewer", viewerId);
        if (sql.indexOf(":group") >= 0) spec = spec.param("group", group);
        return spec.query(UUID.class).list();
    }

    private List<String> rolesOf(String... archetypes) {
        List<String> wanted = List.of(archetypes);
        Predicate<RoleView> match = r -> wanted.contains(r.archetype());
        return permissions.courseRoles().stream().filter(match).map(RoleView::code).toList();
    }

    private static GroupRef ref(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new GroupRef(rs.getObject("id", UUID.class), rs.getString("name"));
    }
}
