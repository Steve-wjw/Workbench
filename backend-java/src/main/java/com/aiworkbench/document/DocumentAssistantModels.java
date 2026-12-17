package com.aiworkbench.document;

import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class DocumentAssistantModels {
    private DocumentAssistantModels() {}

    public enum Action { AUTO, ORGANIZE, ANSWER, INTERVIEW }

    public record Request(
            @NotNull Action action,
            UUID documentId,
            @Size(max = 240) String title,
            @Size(max = 60_000) String content,
            @Size(max = 2_000) String instruction) {}

    public record Citation(int passageId, int startLine, int endLine, String text) {}
    public record Note(String title, String summary, String markdown) {}
    public record Answer(String markdown, boolean insufficientEvidence, List<Citation> citations) {}

    public record Response(
            List<Action> actions,
            boolean partialContext,
            Note note,
            Answer answer,
            List<InterviewGenerationModels.GeneratedQuestion> questions) {}
}
