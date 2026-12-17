package com.aiworkbench.document;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

final class DocumentContext {
    private static final int CHUNK_SIZE = 1_000;
    private static final int MAX_CHUNKS = 14;
    private static final Pattern TERMS = Pattern.compile("[a-z0-9_]+|\\p{IsHan}+");
    private static final Pattern HEADING = Pattern.compile("^ {0,3}#{1,6}\\h+\\S", Pattern.MULTILINE);

    record Passage(int id, int startLine, int endLine, String text) {}
    record Selection(List<Passage> passages, boolean partial) {}

    static Selection select(String content, String question) {
        List<Passage> passages = split(content);
        if (passages.size() <= MAX_CHUNKS) return new Selection(passages, false);

        Set<Integer> ids = new HashSet<>();
        Set<String> query = terms(question);
        if (!query.isEmpty()) {
            passages.stream()
                    .map(passage -> new Ranked(passage.id(), relevance(query, passage.text())))
                    .filter(ranked -> ranked.score() > 0)
                    .sorted(Comparator.comparingInt(Ranked::score).reversed())
                    .limit(MAX_CHUNKS - 4)
                    .forEach(ranked -> ids.add(ranked.id()));
        }
        // Spread the remaining selections across the document, including the last passage.
        int samples = MAX_CHUNKS - ids.size();
        for (int i = 0; i < samples; i++) {
            int index = (int) ((long) i * (passages.size() - 1) / (samples - 1));
            ids.add(passages.get(index).id());
        }
        return new Selection(passages.stream().filter(passage -> ids.contains(passage.id())).toList(), true);
    }

    private static List<Passage> split(String content) {
        List<Passage> result = new ArrayList<>();
        int start = 0;
        int startLine = 1;
        var headings = HEADING.matcher(content);
        int heading = headings.find() ? headings.start() : content.length();
        while (start < content.length()) {
            while (heading <= start) heading = headings.find() ? headings.start() : content.length();
            int end = Math.min(start + CHUNK_SIZE, heading);
            if (end < heading) {
                for (int i = end - 1; i >= start + CHUNK_SIZE / 2; i--) {
                    if (content.charAt(i) == '\n') {
                        end = i + 1;
                        break;
                    }
                }
                if (Character.isLowSurrogate(content.charAt(end))) end--;
            }
            String text = content.substring(start, end);
            int lineBreaks = (int) text.chars().filter(ch -> ch == '\n').count();
            if (!text.isBlank()) {
                int endLine = startLine + lineBreaks - (text.endsWith("\n") ? 1 : 0);
                result.add(new Passage(result.size() + 1, startLine, endLine, text));
            }
            start = end;
            startLine += lineBreaks;
        }
        return List.copyOf(result);
    }

    private static int relevance(Set<String> query, String text) {
        Set<String> available = terms(text);
        return (int) query.stream().filter(available::contains).count();
    }

    private static Set<String> terms(String text) {
        Set<String> result = new HashSet<>();
        var matcher = TERMS.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            String term = matcher.group();
            if (term.length() > 1 && Character.UnicodeScript.of(term.charAt(0)) == Character.UnicodeScript.HAN) {
                for (int i = 0; i < term.length() - 1; i++) {
                    result.add(term.substring(i, i + 2));
                }
            } else {
                result.add(term);
            }
        }
        return result;
    }

    private record Ranked(int id, int score) {}
}
