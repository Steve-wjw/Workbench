package com.aiworkbench.auth;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;

import com.aiworkbench.common.ApiException;
import com.aiworkbench.github.GithubClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Executed only by the isolated-cluster runner, never against application data. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=${WORKBENCH_TEST_DATABASE_URL}",
        "spring.datasource.username=${WORKBENCH_TEST_DATABASE_USER}",
        "spring.datasource.password=",
        "workbench.auth.initial-admin-password=Test-bootstrap-2026",
        "workbench.auth.secure-cookie=false",
        "workbench.auth.registration-enabled=true",
        "workbench.llm.api-key=",
        "workbench.data-dir=${WORKBENCH_TEST_DATA_DIR}",
        "server.address=127.0.0.1"
})
@EnabledIfEnvironmentVariable(named = "WORKBENCH_TEST_DATABASE_URL", matches = "jdbc:postgresql://127\\.0\\.0\\.1:55443/postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class V2IntegrationTest {
    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean GithubClient github;
    private Browser admin;
    private static final String PASSWORD = "Test-user-password-2026";

    @BeforeAll void initialize() throws Exception {
        admin = new Browser();
        admin.login("admin", "Test-bootstrap-2026", 200);
        assertTrue(admin.send("GET", "/auth/me", null).path("mustChangePassword").asBoolean());
        admin.send("GET", "/modules", null, 403);
        admin.send("POST", "/auth/password", Map.of("currentPassword", "Test-bootstrap-2026", "newPassword", PASSWORD), 204);
        admin.send("GET", "/auth/me", null, 401);
        admin.login("admin", PASSWORD, 200);
    }

    @BeforeEach void offlineGithub() {
        reset(github);
    }

    @Test void historicalDataAndOwnershipRemainIntact() throws Exception {
        var page = admin.send("GET", "/interview-questions?keyword=legacy", null);
        var question = page.path("items").get(0);
        assertEquals("legacy-answer", question.path("answer").asText());
        assertEquals("legacy-follow-up", question.path("followUpQuestions").asText());
        assertEquals("1", question.path("id").asText());
        assertEquals("ADMIN", question.path("ownership").path("creatorRole").asText());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM core.users WHERE bootstrap_admin", Integer.class));
        assertEquals(5, jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = 'core'
                AND table_name IN ('modules','tags','documents','interview_questions','github_projects')
                AND column_name = 'created_by' AND is_nullable = 'NO'
                """, Integer.class));
    }

    @Test void anonymousAndCsrfRequestsAreRejected() throws Exception {
        var anonymous = new Browser();
        anonymous.send("GET", "/interview-questions", null, 401);
        anonymous.send("POST", "/documents/assistant", Map.of("action", "ORGANIZE", "content", "note"), 401);
        anonymous.send("GET", "/users", null, 401);
        var response = anonymous.raw("POST", "/auth/login", Map.of("username", "admin", "password", PASSWORD), false);
        assertEquals(403, response.statusCode());
        anonymous.send("GET", "/auth/csrf", null);
        assertTrue(anonymous.cookies.getCookieStore().getCookies().stream().allMatch(java.net.HttpCookie::isHttpOnly));
    }

    @Test void registrationCannotEscalateAndPasswordsAreHashed() throws Exception {
        var browser = new Browser();
        String name = username();
        var created = browser.send("POST", "/auth/register", Map.of("username", name, "password", PASSWORD,
                "displayName", "Member", "role", "ADMIN", "status", "ACTIVE"), 201);
        assertEquals("USER", created.path("role").asText());
        String hash = jdbc.queryForObject("SELECT password_hash FROM core.users WHERE username = ?", String.class, name);
        assertNotEquals(PASSWORD, hash);
        assertTrue(hash.startsWith("$2"));
        browser.login(name.toUpperCase(), PASSWORD, 200);
        browser.send("GET", "/users", null, 403);
        browser.send("POST", "/users", Map.of("username", username(), "displayName", "X",
                "password", PASSWORD, "role", "ADMIN"), 403);
    }

    @Test void allFiveResourcesEnforceReadWriteIsolation() throws Exception {
        var a = member();
        var b = member();
        for (String path : new String[]{"/modules", "/tags", "/interview-questions", "/documents", "/github-projects"}) {
            JsonNode shared = create(admin, path);
            JsonNode own = create(a, path);
            JsonNode hidden = create(b, path);
            String id = own.path("id").asText(), sharedId = shared.path("id").asText(), hiddenId = hidden.path("id").asText();
            assertFalse(a.send("GET", path + "/" + sharedId, null).path("ownership").path("canEdit").asBoolean());
            assertTrue(a.send("GET", path + "/" + id, null).path("ownership").path("canEdit").asBoolean());
            a.send("GET", path + "/" + hiddenId, null, 404);
            var patch = patch(path);
            a.send("PATCH", path + "/" + sharedId, patch, 403);
            a.send("DELETE", path + "/" + sharedId, null, 403);
            a.send("PATCH", path + "/" + hiddenId, patch, 404);
            a.send("DELETE", path + "/" + hiddenId, null, 404);
            a.send("PATCH", path + "/" + id, patch, 200);
            String query = path.equals("/github-projects") ? "?category=LEARNING&size=100" : "?size=100";
            var page = a.send("GET", path + query, null);
            assertFalse(page.path("items").findValuesAsText("id").contains(hiddenId));
            assertEquals(page.path("items").size(), page.path("total").asInt());
            admin.send("GET", path + "/" + hiddenId, null, 200);
            admin.send("PATCH", path + "/" + hiddenId, patch, 200);
            a.send("DELETE", path + "/" + id, null, 204);
            admin.send("DELETE", path + "/" + hiddenId, null, 204);
        }
    }

    @Test void privateReferencesAreRejectedAndSharedReferencesAreUsable() throws Exception {
        var a = member();
        var b = member();
        String privateModule = create(b, "/modules").path("id").asText();
        String privateTag = create(b, "/tags").path("id").asText();
        String sharedModule = create(admin, "/modules").path("id").asText();
        String sharedTag = create(admin, "/tags").path("id").asText();
        for (String path : new String[]{"/interview-questions", "/documents", "/github-projects"}) {
            var base = new java.util.HashMap<>(payload(path));
            base.put("moduleId", privateModule);
            a.send("POST", path, base, 400);
            base.put("moduleId", sharedModule);
            base.put("tagIds", java.util.List.of(privateTag));
            a.send("POST", path, base, 400);
            base.put("tagIds", java.util.List.of(sharedTag));
            var saved = a.send("POST", path, base, 201);
            assertEquals(sharedTag, saved.path("tags").get(0).path("id").asText());
            a.send("PATCH", path + "/" + saved.path("id").asText(), Map.of("moduleId", privateModule), 400);
        }
        a.send("POST", "/tags", Map.of("name", "Child", "parentId", privateTag), 400);
        a.send("POST", "/tags", Map.of("name", "Child", "parentId", sharedTag), 201);
        a.send("POST", "/documents/import", Map.of("title", "Import", "markdown", "Content", "moduleId", privateModule), 400);
    }

    @Test void indexingAndGithubSyncCannotMutateSharedOrHiddenRows() throws Exception {
        var a = member();
        var b = member();
        for (var actor : java.util.List.of(admin, b)) {
            var doc = create(actor, "/documents");
            var project = create(actor, "/github-projects");
            int status = actor == admin ? 403 : 404;
            a.send("POST", "/documents/" + doc.path("id").asText() + "/reindex", Map.of(), status);
            a.send("POST", "/github-projects/" + project.path("id").asText() + "/sync", Map.of(), status);
            a.send("GET", "/documents/" + doc.path("id").asText() + "/jobs", null, actor == admin ? 200 : 404);
            if (actor == b) a.send("POST", "/documents/" + doc.path("id").asText() + "/generate-interview-questions", Map.of(), 404);
        }
    }

    @Test void assistantRespectsDocumentVisibilityAndValidatesSource() throws Exception {
        var member = member();
        var other = member();
        String hidden = create(other, "/documents").path("id").asText();
        String shared = create(admin, "/documents").path("id").asText();
        member.send("POST", "/documents/assistant", Map.of("action", "ORGANIZE", "documentId", hidden), 404);
        member.send("POST", "/documents/assistant", Map.of("action", "ORGANIZE", "documentId", shared), 502);
        member.send("POST", "/documents/assistant", Map.of("action", "ORGANIZE", "documentId", shared, "content", "extra"), 400);
        member.send("POST", "/documents/assistant", Map.of("action", "ANSWER", "content", "note"), 400);
    }

    @Test void batchQuestionsRollBackOnInvisibleTaxonomyAndSaveFollowUps() throws Exception {
        var member = member();
        String privateModule = create(member(), "/modules").path("id").asText();
        String firstQuestion = "batch-" + UUID.randomUUID();
        var first = Map.of("question", firstQuestion, "answer", "answer", "sourceType", "DOCUMENT",
                "followUpQuestions", "{\"version\":1,\"items\":[{\"question\":\"Why?\",\"answer\":\"Context\"}]}");
        var second = Map.of("question", "Second", "answer", "answer", "moduleId", privateModule);
        member.send("POST", "/interview-questions/batch", Map.of("questions", java.util.List.of(first, second)), 400);
        assertEquals(0L, member.send("GET", "/interview-questions?keyword=" + firstQuestion, null).path("total").asLong());
        var result = member.send("POST", "/interview-questions/batch", Map.of("questions", java.util.List.of(first)), 201);
        assertEquals("DOCUMENT", result.get(0).path("sourceType").asText());
        assertEquals(first.get("followUpQuestions"), result.get(0).path("followUpQuestions").asText());
        assertTrue(result.get(0).path("ownership").path("canEdit").asBoolean());
    }

    @Test void multipartImportEnforcesClassificationBeforeWritingFiles() throws Exception {
        var a = member();
        var b = member();
        String hiddenModule = create(b, "/modules").path("id").asText();
        String sharedModule = create(admin, "/modules").path("id").asText();
        String sharedTag = create(admin, "/tags").path("id").asText();
        long before = jdbc.queryForObject("SELECT COUNT(*) FROM core.documents", Long.class);
        a.uploadMarkdown(hiddenModule, sharedTag, 400);
        assertEquals(before, jdbc.queryForObject("SELECT COUNT(*) FROM core.documents", Long.class));
        var imported = a.uploadMarkdown(sharedModule, sharedTag, 201);
        var document = imported.path("document");
        assertEquals(a.send("GET", "/auth/me", null).path("id").asLong(),
                document.path("ownership").path("createdBy").asLong());
        assertEquals(sharedTag, document.path("tags").get(0).path("id").asText());
        assertTrue(java.nio.file.Files.isRegularFile(java.nio.file.Path.of(document.path("sourcePath").asText())));
        b.send("GET", "/documents/" + document.path("id").asText(), null, 404);
    }

    @Test void deduplicationNeverDisclosesOtherMembersContent() throws Exception {
        var a = member();
        var b = member();
        String content = "Unique import " + UUID.randomUUID();
        var body = Map.of("title", "Imported", "markdown", content);
        var first = a.send("POST", "/documents/import", body, 201);
        var second = b.send("POST", "/documents/import", body, 201);
        assertFalse(second.path("duplicate").asBoolean());
        assertNotEquals(first.path("document").path("id"), second.path("document").path("id"));
        assertTrue(a.send("POST", "/documents/import", body, 201).path("duplicate").asBoolean());
        String url = "https://github.com/test/" + UUID.randomUUID();
        var project = Map.of("category", "LEARNING", "repositoryUrl", url);
        a.send("POST", "/github-projects", project, 201);
        b.send("POST", "/github-projects", project, 201);
        a.send("POST", "/github-projects", project, 409);
        assertEquals(1, a.send("GET", "/github-projects/counts", null).path("learning").asInt()
                - jdbc.queryForObject("SELECT COUNT(*) FROM core.github_projects WHERE category='LEARNING' AND created_by IN (SELECT id FROM core.users WHERE role='ADMIN')", Integer.class));
    }

    @Test void logoutPasswordChangeAndDisableInvalidateSessions() throws Exception {
        var user = member();
        var me = user.send("GET", "/auth/me", null);
        user.send("POST", "/auth/logout", Map.of(), 204);
        user.send("GET", "/auth/me", null, 401);
        user.login(me.path("username").asText(), PASSWORD, 200);
        var second = new Browser();
        second.login(me.path("username").asText(), PASSWORD, 200);
        user.send("POST", "/auth/password", Map.of("currentPassword", PASSWORD, "newPassword", "Replacement-password-2026"), 204);
        second.send("GET", "/auth/me", null, 401);
        user.login(me.path("username").asText(), "Replacement-password-2026", 200);
        admin.send("PATCH", "/users/" + me.path("id").asText() + "/status", Map.of("status", "DISABLED"), 204);
        user.send("GET", "/auth/me", null, 401);
        user.login(me.path("username").asText(), "Replacement-password-2026", 401);
    }

    @Test void repeatedBadPasswordsLockTheAccountWithoutLeakingCredentials() throws Exception {
        var user = member();
        String name = user.send("GET", "/auth/me", null).path("username").asText();
        var browser = new Browser();
        for (int i = 0; i < 5; i++) browser.login(name, "Incorrect-password-2026", 401);
        browser.login(name, PASSWORD, 401);
        assertNotNull(jdbc.queryForObject("SELECT locked_until FROM core.users WHERE username = ?",
                java.time.OffsetDateTime.class, name));
    }

    @Test void sessionsStoreOnlyDigestsAndCannotBeForged() throws Exception {
        var user = member();
        var token = user.cookies.getCookieStore().getCookies().stream()
                .filter(cookie -> cookie.getName().equals(AuthController.COOKIE)).findFirst().orElseThrow();
        assertTrue(token.isHttpOnly());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM core.user_sessions WHERE token_hash = ?", Integer.class, token.getValue()));
        jdbc.update("UPDATE core.user_sessions SET expires_at = CURRENT_TIMESTAMP - INTERVAL '1 second' WHERE user_id = ?",
                user.send("GET", "/auth/me", null).path("id").asLong());
        user.send("GET", "/auth/me", null, 401);
    }

    @Test void tagRecommendationsAndUsageCountsRespectVisibility() throws Exception {
        var a = member();
        var b = member();
        String name = "Tag_" + UUID.randomUUID();
        String tag = admin.send("POST", "/tags", Map.of("name", name), 201).path("id").asText();
        String hiddenName = "Hidden_" + UUID.randomUUID();
        b.send("POST", "/tags", Map.of("name", hiddenName), 201);
        a.send("POST", "/documents", Map.of("title", "Own", "content", "A", "tagIds", java.util.List.of(tag)), 201);
        b.send("POST", "/documents", Map.of("title", "Hidden", "content", "B", "tagIds", java.util.List.of(tag)), 201);
        assertEquals(1, a.send("GET", "/tags/" + tag, null).path("usageCount").asInt());
        assertEquals(2, admin.send("GET", "/tags/" + tag, null).path("usageCount").asInt());
        var recommended = a.send("POST", "/tags/recommend", Map.of("content", name + " " + hiddenName));
        assertTrue(recommended.findValuesAsText("id").contains(tag));
        assertFalse(recommended.findValuesAsText("name").contains(hiddenName));
    }

    @Test void usersCannotCascadeDeleteClassificationsUsedByOthers() throws Exception {
        var a = member();
        String module = create(a, "/modules").path("id").asText();
        String tag = create(a, "/tags").path("id").asText();
        admin.send("POST", "/documents", Map.of("title", "Shared dependent", "content", "A",
                "moduleId", module, "tagIds", java.util.List.of(tag)), 201);
        a.send("DELETE", "/modules/" + module, null, 409);
        a.send("DELETE", "/tags/" + tag, null, 409);
    }

    @Test void bootstrapInitializationNeverOverwritesAnExistingPassword() throws Exception {
        var template = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc);
        var initializer = new AdminInitializer(template,
                new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(12), "Different-bootstrap-2026");
        String before = jdbc.queryForObject("SELECT password_hash FROM core.users WHERE bootstrap_admin", String.class);
        initializer.run(new org.springframework.boot.DefaultApplicationArguments(new String[0]));
        assertEquals(before, jdbc.queryForObject("SELECT password_hash FROM core.users WHERE bootstrap_admin", String.class));
        var disabled = new AuthService(template, new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(12), false, 12);
        assertThrows(ApiException.class, () -> disabled.register(new AuthModels.Registration(username(), PASSWORD, "Test")));
    }

    @Test void corsRejectsUntrustedOrigins() throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/csrf"))
                .header("Origin", "https://untrusted.example").GET().build();
        assertEquals(403, HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    private String username() { return "u_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20); }
    private Browser member() throws Exception {
        var browser = new Browser();
        String name = username();
        browser.send("POST", "/auth/register", Map.of("username", name, "password", PASSWORD, "displayName", name), 201);
        browser.login(name, PASSWORD, 200);
        return browser;
    }
    private Map<String, Object> payload(String path) {
        String name = "Test-" + UUID.randomUUID();
        return switch (path) {
            case "/modules", "/tags" -> Map.of("name", name);
            case "/documents" -> Map.of("title", name, "content", name);
            case "/interview-questions" -> Map.of("question", name, "answer", "**Answer**", "followUpQuestions",
                    "{\"version\":1,\"items\":[{\"question\":\"Follow-up\",\"answer\":\"`Markdown`\"}]}");
            default -> Map.of("category", "LEARNING", "repositoryUrl", "https://github.com/test/" + UUID.randomUUID());
        };
    }
    private Map<String, Object> patch(String path) {
        return switch (path) {
            case "/modules", "/tags" -> Map.of("name", "Updated");
            case "/documents" -> Map.of("title", "Updated");
            case "/interview-questions" -> Map.of("answer", "Updated");
            default -> Map.of("notes", "Updated");
        };
    }
    private JsonNode create(Browser browser, String path) throws Exception { return browser.send("POST", path, payload(path), 201); }

    private class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient client = HttpClient.newBuilder().cookieHandler(cookies).build();
        String csrf;
        void login(String name, String password, int expected) throws Exception {
            send("POST", "/auth/login", Map.of("username", name, "password", password), expected);
            csrf = null;
        }
        JsonNode send(String method, String path, Object body) throws Exception { return send(method, path, body, 200); }
        JsonNode send(String method, String path, Object body, int expected) throws Exception {
            var response = raw(method, path, body, true);
            assertEquals(expected, response.statusCode(), method + " " + path + ": " + response.body());
            if (path.equals("/auth/password") || path.equals("/auth/logout")) csrf = null;
            return response.body().isBlank() ? json.createObjectNode() : json.readTree(response.body());
        }
        HttpResponse<String> raw(String method, String path, Object body, boolean withCsrf) throws Exception {
            if (withCsrf && !method.equals("GET") && csrf == null) {
                csrf = send("GET", "/auth/csrf", null).path("token").asText();
            }
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                    .header("Content-Type", "application/json");
            if (withCsrf && !method.equals("GET")) request.header("X-XSRF-TOKEN", csrf);
            request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
        JsonNode uploadMarkdown(String moduleId, String tagId, int expected) throws Exception {
            if (csrf == null) csrf = send("GET", "/auth/csrf", null).path("token").asText();
            String boundary = "WorkbenchBoundary" + UUID.randomUUID().toString().replace("-", "");
            String body = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"moduleId\"\r\n\r\n"
                    + moduleId + "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"tagIds\"\r\n\r\n"
                    + tagId + "\r\n--" + boundary
                    + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"fixture.md\"\r\n"
                    + "Content-Type: text/markdown\r\n\r\n# Upload " + UUID.randomUUID() + "\r\n\r\n**Answer**"
                    + "\r\n--" + boundary + "--\r\n";
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/documents/import"))
                    .header("X-XSRF-TOKEN", csrf).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(expected, response.statusCode(), response.body());
            return json.readTree(response.body());
        }
    }
}
