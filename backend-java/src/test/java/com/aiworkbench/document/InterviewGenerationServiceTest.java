package com.aiworkbench.document;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.aiworkbench.common.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.client.RestClient;

import static com.aiworkbench.document.DocumentAssistantModels.Action.*;
import static org.junit.jupiter.api.Assertions.*;

class InterviewGenerationServiceTest {
    private final ObjectMapper json = new ObjectMapper();
    private final List<JsonNode> requests = new ArrayList<>();
    private final ArrayDeque<String> responses = new ArrayDeque<>();
    private final InterviewGenerationService service = new InterviewGenerationService(
            RestClient.builder().requestInterceptor((request, body, execution) -> {
                assertEquals("/chat/completions", request.getURI().getPath());
                requests.add(json.readTree(body));
                byte[] payload = json.writeValueAsString(Map.of(
                        "choices", List.of(Map.of("message", Map.of("content", responses.removeFirst())))))
                        .getBytes(StandardCharsets.UTF_8);
                var response = new MockClientHttpResponse(payload, HttpStatus.OK);
                response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
                return response;
            }), json, "http://fixture.local", "test-key", "test-model");

    @Test
    void automaticModeRoutesACombinedTaskAndUsesOriginalTextForCitations() {
        responses.add("""
                {"actions":["ORGANIZE","INTERVIEW","INVALID","ORGANIZE"]}
                """);
        responses.add("""
                {"note":{"title":"笔记","summary":"摘要","markdown":"## 知识点"},
                 "questions":[{"question":"什么是 MCP？","answer":"资料中的答案","difficulty":"EASY",
                    "followUps":[{"question":"如何使用？","answer":"参考例子"}],"passageIds":[999,2,2]}]}
                """);
        String original = "开头\n## 关键例子\n原文中的 MCP 例子\n";
        var result = service.assist(AUTO, "MCP", original, "整理笔记，再出题");
        assertEquals(List.of(ORGANIZE, INTERVIEW), result.actions());
        assertEquals("摘要", result.note().summary());
        assertEquals(1, result.questions().getFirst().followUps().size());
        var citations = result.questions().getFirst().citations();
        assertEquals(1, citations.size());
        assertEquals("## 关键例子\n原文中的 MCP 例子\n", citations.getFirst().text());
        assertEquals(2, citations.getFirst().startLine());
        assertEquals(3, citations.getFirst().endLine());
        assertEquals(2, requests.size());
        assertFalse(requests.getFirst().toString().contains("原文中的 MCP 例子"));
    }

    @Test
    void answerRejectsInventedReferences() {
        responses.add("""
                {"answer":{"markdown":"不应展示的结论","insufficientEvidence":false,"passageIds":[99]}}
                """);
        var result = service.assist(ANSWER, "笔记", "已知内容", "能回答吗？");
        assertTrue(result.answer().insufficientEvidence());
        assertTrue(result.answer().citations().isEmpty());
        assertFalse(result.answer().markdown().contains("不应展示"));
        assertEquals(1, requests.size());
    }

    @Test
    void answerUsesRealReference() {
        responses.add("""
                {"answer":{"markdown":"**明确答案**","insufficientEvidence":false,"passageIds":[1]}}
                """);
        var result = service.assist(ANSWER, "笔记", "已知内容", "能回答吗？");
        assertFalse(result.answer().insufficientEvidence());
        assertEquals("**明确答案**", result.answer().markdown());
        assertEquals("已知内容", result.answer().citations().getFirst().text());
    }

    @Test
    void longContextIncludesLaterHeadingsAndPrioritizesQuestionTerms() {
        var content = new StringBuilder();
        for (int i = 1; i <= 35; i++) {
            content.append("## 第").append(i).append("节\n");
            content.append(i == 23 ? "唯一的向量索引解释\n" : "普通资料\n");
            content.append("例子".repeat(480)).append('\n');
        }
        var selected = DocumentContext.select(content.toString(), "向量索引的解释");
        assertTrue(selected.partial());
        assertTrue(selected.passages().size() <= 14);
        assertTrue(selected.passages().stream().anyMatch(passage -> passage.text().contains("唯一的向量索引")));
        assertTrue(selected.passages().getLast().text().contains("## 第35节"));
    }

    @Test
    void oldGenerateEntryPointReturnsCitedDrafts() {
        responses.add("""
                {"questions":[{"question":"题目","answer":"回答","passageIds":[1]}]}
                """);
        var result = service.generate("原标题", "原文");
        assertEquals("原文", result.questions().getFirst().citations().getFirst().text());
        assertFalse(result.partialContext());
    }

    @Test
    void invalidUpstreamJsonReturnsControlledError() {
        responses.add("not json");
        var failure = assertThrows(ApiException.class, () -> service.generate("原标题", "原文"));
        assertEquals(HttpStatus.BAD_GATEWAY, failure.getStatus());
    }
}
