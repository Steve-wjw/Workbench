package com.aiworkbench.github;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.aiworkbench.common.PageRequest;
import com.aiworkbench.common.PageResponse;
import com.aiworkbench.auth.CurrentUser;
import com.aiworkbench.auth.DataAccess;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import com.aiworkbench.module.ModuleRepository;
import com.aiworkbench.tag.TagRepository;

@Repository
public class GithubRepository {
    private final NamedParameterJdbcTemplate jdbc;
    private final ModuleRepository modules;
    private final TagRepository tagRepository;

    public GithubRepository(NamedParameterJdbcTemplate jdbc) {
        this(jdbc, new ModuleRepository(jdbc), new TagRepository(jdbc));
    }

    @org.springframework.beans.factory.annotation.Autowired
    public GithubRepository(NamedParameterJdbcTemplate jdbc, ModuleRepository modules, TagRepository tags) {
        this.jdbc = jdbc;
        this.modules = modules;
        this.tagRepository = tags;
    }

    public PageResponse<GithubModels.ProjectResponse> findPage(
            GithubModels.Category category, String keyword, PageRequest page) {
        String search = keyword == null ? "" : keyword.trim();
        var params = new MapSqlParameterSource().addValue("category", category.name())
                .addValue("keyword", search).addValue("likeKeyword", "%" + search + "%")
                .addValue("limit", page.size()).addValue("offset", page.offset());
        String filter = """
                FROM core.github_projects
                WHERE category = :category
                  AND %s AND (:keyword = '' OR full_name ILIKE :likeKeyword
                       OR description ILIKE :likeKeyword OR notes ILIKE :likeKeyword)
                """.formatted(DataAccess.visible("github_projects"));
        var items = jdbc.query("SELECT " + DataAccess.columns("github_projects") + " * " + filter + " ORDER BY id DESC LIMIT :limit OFFSET :offset",
                params, (rs, row) -> mapRow(rs));
        Long total = jdbc.queryForObject("SELECT COUNT(*) " + filter, params, Long.class);
        return new PageResponse<>(items, page.page(), page.size(), total == null ? 0 : total);
    }

    public GithubModels.Counts counts() {
        var result = jdbc.query("""
                SELECT COUNT(*) FILTER (WHERE category = 'PERSONAL_DEMO') AS personal_demo,
                       COUNT(*) FILTER (WHERE category = 'LEARNING') AS learning
                FROM core.github_projects
                WHERE %s
                """.formatted(DataAccess.visible("github_projects")), Map.of(), (rs, row) -> new GithubModels.Counts(rs.getLong("personal_demo"), rs.getLong("learning")));
        return result.getFirst();
    }

    public GithubModels.StoredProject findById(Long id) {
        var rows = jdbc.query("SELECT " + DataAccess.columns("github_projects") + " * FROM core.github_projects WHERE id = :id AND " + DataAccess.visible("github_projects"), Map.of("id", id),
                (rs, row) -> new GithubModels.StoredProject(mapRow(rs), rs.getString("etag")));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public boolean exists(GithubModels.Category category, String fullName, Long remoteId, Long excludedId) {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM core.github_projects
                WHERE category = :category
                  AND created_by = :actor
                  AND (lower(full_name) = lower(:fullName)
                       OR (CAST(:remoteId AS bigint) IS NOT NULL AND github_repo_id = :remoteId))
                  AND (CAST(:excludedId AS bigint) IS NULL OR id <> :excludedId)
                """, new MapSqlParameterSource().addValue("category", category.name())
                .addValue("actor", duplicateOwner(excludedId))
                .addValue("fullName", fullName).addValue("remoteId", remoteId).addValue("excludedId", excludedId), Long.class);
        return count != null && count > 0;
    }

    @Transactional
    public GithubModels.ProjectResponse insert(GithubModels.CreateRequest request, GithubAddress address,
                                               GithubClient.Snapshot snapshot, String warning) {
        validateReferences(request.moduleId(), request.tagIds());
        var params = metadataParams(snapshot).addValue("category", request.category().name())
                .addValue("actor", CurrentUser.get().id())
                .addValue("moduleId", request.moduleId())
                .addValue("fullName", snapshot == null ? address.fullName() : snapshot.metadata().fullName())
                .addValue("repositoryUrl", snapshot == null ? address.url() : snapshot.metadata().repositoryUrl())
                .addValue("notes", request.notes() == null ? "" : request.notes())
                .addValue("syncStatus", snapshot == null ? "PENDING" : "SUCCESS").addValue("syncError", warning);
        Long id = jdbc.queryForObject("""
                INSERT INTO core.github_projects
                    (category, full_name, repository_url, github_repo_id, description, language, stars, forks,
                     topics, archived, pushed_at, notes, sync_status, sync_error, etag, last_synced_at, created_by, owner_id, module_id)
                VALUES (:category, :fullName, :repositoryUrl, :githubRepoId, :description, :language, :stars, :forks,
                        CAST(:topics AS text[]), :archived, :pushedAt, :notes, :syncStatus, :syncError, :etag, :lastSyncedAt, :actor, :actor, :moduleId)
                RETURNING id
                """, params, Long.class);
        replaceTags(id, request.tagIds());
        return findById(id).project();
    }

    @Transactional
    public GithubModels.ProjectResponse update(Long id, GithubModels.UpdateRequest request) {
        requireWrite(id);
        validateReferences(request.moduleId(), request.tagIds());
        jdbc.update("""
                UPDATE core.github_projects
                SET category = COALESCE(:category, category), notes = COALESCE(:notes, notes),
                    module_id = COALESCE(:moduleId, module_id),
                    updated_at = CURRENT_TIMESTAMP WHERE id = :id
                """, new MapSqlParameterSource().addValue("id", id)
                .addValue("category", request.category() == null ? null : request.category().name())
                .addValue("moduleId", request.moduleId())
                .addValue("notes", request.notes()));
        if (request.tagIds() != null) replaceTags(id, request.tagIds());
        return findById(id).project();
    }

    public GithubModels.ProjectResponse sync(Long id, GithubClient.Snapshot snapshot) {
        requireWrite(id);
        jdbc.update("""
                UPDATE core.github_projects
                SET full_name = :fullName, repository_url = :repositoryUrl, github_repo_id = :githubRepoId,
                    description = :description, language = :language, stars = :stars, forks = :forks,
                    topics = CAST(:topics AS text[]), archived = :archived, pushed_at = :pushedAt,
                    etag = :etag, last_synced_at = :lastSyncedAt, sync_status = 'SUCCESS', sync_error = NULL,
                    updated_at = CURRENT_TIMESTAMP WHERE id = :id
                """, metadataParams(snapshot).addValue("id", id)
                .addValue("fullName", snapshot.metadata().fullName())
                .addValue("repositoryUrl", snapshot.metadata().repositoryUrl()));
        return findById(id).project();
    }

    public GithubModels.ProjectResponse markFailed(Long id, String warning) {
        requireWrite(id);
        jdbc.update("""
                UPDATE core.github_projects SET sync_status = 'FAILED', sync_error = :warning,
                    updated_at = CURRENT_TIMESTAMP WHERE id = :id
                """, Map.of("id", id, "warning", warning));
        return findById(id).project();
    }

    public boolean delete(Long id) {
        requireWrite(id);
        return jdbc.update("DELETE FROM core.github_projects WHERE id = :id", Map.of("id", id)) > 0;
    }

    public void requireWrite(Long id) {
        DataAccess.requireWrite(jdbc, "github_projects", id);
    }

    private long duplicateOwner(Long excludedId) {
        if (excludedId == null) return CurrentUser.get().id();
        requireWrite(excludedId);
        return jdbc.queryForObject("SELECT created_by FROM core.github_projects WHERE id = :id",
                Map.of("id", excludedId), Long.class);
    }

    private MapSqlParameterSource metadataParams(GithubClient.Snapshot snapshot) {
        var meta = snapshot == null ? null : snapshot.metadata();
        return new MapSqlParameterSource().addValue("githubRepoId", meta == null ? null : meta.githubRepoId())
                .addValue("description", meta == null ? null : meta.description())
                .addValue("language", meta == null ? null : meta.language())
                .addValue("stars", meta == null ? 0L : meta.stars()).addValue("forks", meta == null ? 0L : meta.forks())
                .addValue("topics", meta == null ? new String[0] : meta.topics().toArray(String[]::new))
                .addValue("archived", meta != null && meta.archived()).addValue("pushedAt", meta == null ? null : meta.pushedAt())
                .addValue("etag", snapshot == null ? null : snapshot.etag())
                .addValue("lastSyncedAt", snapshot == null ? null : snapshot.fetchedAt());
    }

    private GithubModels.ProjectResponse mapRow(ResultSet rs) throws SQLException {
        var array = rs.getArray("topics");
        List<String> topics = array == null ? List.of() : Arrays.asList((String[]) array.getArray());
        if (array != null) array.free();
        return new GithubModels.ProjectResponse(rs.getLong("id"), GithubModels.Category.valueOf(rs.getString("category")),
                rs.getString("full_name"), rs.getString("repository_url"), rs.getObject("github_repo_id", Long.class),
                rs.getString("description"), rs.getString("language"), rs.getLong("stars"), rs.getLong("forks"),
                topics, rs.getBoolean("archived"), rs.getObject("pushed_at", OffsetDateTime.class), rs.getString("notes"),
                GithubModels.SyncStatus.valueOf(rs.getString("sync_status")), rs.getString("sync_error"),
                rs.getObject("last_synced_at", OffsetDateTime.class), rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class), rs.getObject("module_id", UUID.class),
                moduleName(rs.getObject("module_id", UUID.class)), tags(rs.getLong("id")), DataAccess.ownership(rs));
    }

    private String moduleName(UUID id) {
        if (id == null) return null;
        var rows = jdbc.query("SELECT name FROM core.modules m WHERE id = :id AND " + DataAccess.visible("m"),
                Map.of("id", id), (rs, row) -> rs.getString("name"));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private List<com.aiworkbench.tag.TagModels.TagResponse> tags(Long id) {
        return tagRepository.findByIds(jdbc.queryForList(
                "SELECT tag_id FROM core.github_project_tags WHERE project_id = :id", Map.of("id", id), UUID.class));
    }

    private void validateReferences(UUID moduleId, List<UUID> tagIds) {
        if (moduleId != null && modules.findById(moduleId) == null) {
            throw new com.aiworkbench.common.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "MODULE_NOT_FOUND", "所属模块不存在或不可使用");
        }
        if (tagIds != null && tagIds.stream().anyMatch(id -> id == null || !tagRepository.exists(id))) {
            throw new com.aiworkbench.common.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "TAG_NOT_FOUND", "关联标签不存在或不可使用");
        }
    }

    private void replaceTags(Long id, List<UUID> tagIds) {
        if (tagIds == null) return;
        jdbc.update("DELETE FROM core.github_project_tags WHERE project_id = :id", Map.of("id", id));
        for (UUID tagId : tagIds.stream().distinct().toList()) {
            jdbc.update("INSERT INTO core.github_project_tags(project_id, tag_id) VALUES (:id, :tag)",
                    Map.of("id", id, "tag", tagId));
        }
    }
}
