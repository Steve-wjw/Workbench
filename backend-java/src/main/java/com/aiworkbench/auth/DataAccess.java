package com.aiworkbench.auth;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;

import com.aiworkbench.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** SQL fragments use only code-owned aliases and a server-authenticated numeric user ID. */
public final class DataAccess {
    private static final Set<String> TABLES = Set.of("modules", "tags", "documents", "interview_questions", "github_projects");

    private DataAccess() {}

    public record Ownership(Long createdBy, Long ownerId, String creatorName, String creatorRole,
                            boolean canEdit, boolean canDelete) {}

    public static String visible(String alias) {
        var user = CurrentUser.get();
        if (user.admin()) return "TRUE";
        return "(" + alias + ".created_by = " + user.id()
                + " OR EXISTS (SELECT 1 FROM core.users access_creator WHERE access_creator.id = "
                + alias + ".created_by AND access_creator.role = 'ADMIN'))";
    }

    public static String columns(String alias) {
        return alias + ".created_by, " + alias + ".owner_id,"
                + " (SELECT display_name FROM core.users WHERE id = " + alias + ".created_by) AS creator_name,"
                + " (SELECT role FROM core.users WHERE id = " + alias + ".created_by) AS creator_role, ";
    }

    public static Ownership ownership(ResultSet rs) throws SQLException {
        Long creator = rs.getObject("created_by", Long.class);
        var user = CurrentUser.get();
        boolean editable = user.admin() || (creator != null && creator == user.id());
        return new Ownership(creator, rs.getObject("owner_id", Long.class), rs.getString("creator_name"),
                rs.getString("creator_role"), editable, editable);
    }

    /** Call before side effects (file writes, upstream calls, relation/job deletion), not just final UPDATE. */
    public static void requireWrite(NamedParameterJdbcTemplate jdbc, String table, Object id) {
        if (!TABLES.contains(table)) throw new IllegalArgumentException("Unknown resource table");
        var rows = jdbc.query("SELECT created_by FROM core." + table + " WHERE id = :id",
                Map.of("id", id), (rs, row) -> rs.getLong(1));
        var user = CurrentUser.get();
        if (rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "数据不存在或不可访问");
        if (!user.admin() && rows.getFirst() != user.id()) {
            // Do not reveal the existence of another ordinary user's private data.
            Long count = jdbc.queryForObject("SELECT COUNT(*) FROM core." + table + " t WHERE id = :id AND "
                    + visible("t"), Map.of("id", id), Long.class);
            if (count == null || count == 0) {
                throw new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "数据不存在或不可访问");
            }
            throw new ApiException(HttpStatus.FORBIDDEN, "READ_ONLY_RESOURCE", "只能查看管理员创建的数据，不能修改");
        }
    }

    public static void requireSafeTaxonomyDelete(NamedParameterJdbcTemplate jdbc, String table, Object id) {
        var user = CurrentUser.get();
        if (user.admin()) return;
        if (!Set.of("modules", "tags").contains(table)) throw new IllegalArgumentException("Not a taxonomy table");
        // FK inserts take a key-share lock. Block new references until the check and deletion commit.
        jdbc.queryForList("SELECT id FROM core." + table + " WHERE id = :id FOR UPDATE", Map.of("id", id));
        String sql = switch (table) {
            case "modules" -> """
                    SELECT (SELECT COUNT(*) FROM core.documents WHERE module_id = :id AND created_by <> :actor)
                         + (SELECT COUNT(*) FROM core.interview_questions WHERE module_id = :id AND created_by <> :actor)
                         + (SELECT COUNT(*) FROM core.github_projects WHERE module_id = :id AND created_by <> :actor)
                    """;
            case "tags" -> """
                    SELECT (SELECT COUNT(*) FROM core.document_tags r JOIN core.documents d ON d.id = r.document_id
                            WHERE r.tag_id = :id AND d.created_by <> :actor)
                         + (SELECT COUNT(*) FROM core.interview_question_tags r JOIN core.interview_questions q ON q.id = r.question_id
                            WHERE r.tag_id = :id AND q.created_by <> :actor)
                         + (SELECT COUNT(*) FROM core.github_project_tags r JOIN core.github_projects p ON p.id = r.project_id
                            WHERE r.tag_id = :id AND p.created_by <> :actor)
                         + (SELECT COUNT(*) FROM core.tags WHERE parent_id = :id AND created_by <> :actor)
                    """;
            default -> throw new IllegalArgumentException("Not a taxonomy table");
        };
        Long count = jdbc.queryForObject(sql, Map.of("id", id, "actor", user.id()), Long.class);
        if (count != null && count > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "TAXONOMY_IN_USE", "分类已被其他用户的数据引用，请联系管理员处理");
        }
    }
}
