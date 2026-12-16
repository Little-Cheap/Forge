package com.forge.runtime.knowledge;

import java.util.ArrayList;
import java.util.List;

/**
 * 纯文本 / Markdown 分块：按空行段落聚合，超长段落按句末标点切分，块间保留少量重叠。
 * 标题行（# 开头）优先作为新块起点，保证引用片段具备上下文。
 */
public final class TextChunker {

    public static final int MAX_CHUNKS = 4000;

    private static final String SENTENCE_BOUNDARY = "。！？!?；;\n";

    private TextChunker() {
    }

    public static List<String> chunk(String raw, int maxChars, int overlap) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        int limit = Math.max(100, maxChars);
        int overlapChars = Math.max(0, Math.min(overlap, limit / 2));
        String text = normalize(raw);

        List<String> pieces = new ArrayList<>();
        for (String block : text.split("\n{2,}")) {
            String trimmed = block.strip();
            if (!trimmed.isEmpty()) {
                pieces.addAll(splitLongBlock(trimmed, limit));
            }
        }

        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String piece : pieces) {
            boolean heading = piece.startsWith("#");
            boolean overflow = current.length() > 0 && current.length() + piece.length() + 1 > limit;
            boolean headingBreak = heading && current.length() >= limit / 2;
            if (overflow || headingBreak) {
                flush(chunks, current);
                if (overlapChars > 0 && !chunks.isEmpty()) {
                    String tail = tail(chunks.get(chunks.size() - 1), overlapChars);
                    if (!tail.isEmpty()) {
                        current.append(tail).append('\n');
                    }
                }
            }
            if (current.length() > 0) {
                current.append('\n');
            }
            current.append(piece);
        }
        flush(chunks, current);

        if (chunks.size() > MAX_CHUNKS) {
            return new ArrayList<>(chunks.subList(0, MAX_CHUNKS));
        }
        return chunks;
    }

    private static void flush(List<String> chunks, StringBuilder current) {
        String value = current.toString().strip();
        current.setLength(0);
        if (!value.isEmpty()) {
            chunks.add(value);
        }
    }

    private static List<String> splitLongBlock(String block, int limit) {
        List<String> pieces = new ArrayList<>();
        String remaining = block;
        while (remaining.length() > limit) {
            int cut = lastBoundary(remaining, limit);
            pieces.add(remaining.substring(0, cut).strip());
            remaining = remaining.substring(cut).strip();
        }
        if (!remaining.isEmpty()) {
            pieces.add(remaining);
        }
        return pieces;
    }

    private static int lastBoundary(String text, int limit) {
        for (int i = Math.min(limit, text.length()) - 1; i >= limit / 2; i--) {
            if (SENTENCE_BOUNDARY.indexOf(text.charAt(i)) >= 0) {
                return i + 1;
            }
        }
        return Math.min(limit, text.length());
    }

    private static String tail(String chunk, int overlap) {
        if (chunk.length() <= overlap) {
            return chunk;
        }
        String tail = chunk.substring(chunk.length() - overlap);
        int newline = tail.indexOf('\n');
        if (newline >= 0 && newline + 1 < tail.length()) {
            return tail.substring(newline + 1);
        }
        return tail;
    }

    static String normalize(String raw) {
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');
        text = text.replace("\u0000", "");
        StringBuilder builder = new StringBuilder(text.length());
        for (String line : text.split("\n", -1)) {
            builder.append(line.stripTrailing()).append('\n');
        }
        return builder.toString().replaceAll("\n{3,}", "\n\n").strip();
    }
}
