package tech.qiantong.qknow.hermes.cognitive.projection;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * H-NSCDS v11 (Phase 16.2, TGL-AP) 全量只读工具证据与语料账本。
 * <p>
 * 彻底替换驱动层此前仅截取前 300 字符的 {@code evidenceSummary}，完整留存所有工具调用返回原文与语料块，
 * 供 {@link BidirectionalLosslessProjector} 在本地执行零外生幻觉双证核验（绝不注入 LLM Prompt，零 Token 开销）。
 * </p>
 */
public class FullEvidenceVault {

    private final CopyOnWriteArrayList<String> entries = new CopyOnWriteArrayList<>();
    private final AtomicLong totalStoredChars = new AtomicLong(0L);

    public void recordToolOutput(String toolName, String rawOutput) {
        if (rawOutput == null || rawOutput.isBlank()) {
            return;
        }
        String prefix = (toolName != null && !toolName.isBlank()) ? "[" + toolName + "]\n" : "";
        String item = prefix + rawOutput;
        entries.add(item);
        totalStoredChars.addAndGet(item.length());
    }

    public void recordCorpusPassages(Collection<String> passages) {
        if (passages == null || passages.isEmpty()) {
            return;
        }
        for (String p : passages) {
            if (p != null && !p.isBlank()) {
                entries.add(p);
                totalStoredChars.addAndGet(p.length());
            }
        }
    }

    public boolean containsCaseInsensitive(String phrase) {
        if (phrase == null || phrase.isBlank()) {
            return false;
        }
        String needle = phrase.trim().toLowerCase(Locale.ROOT);
        for (String item : entries) {
            if (item.toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        return false;
    }

    public boolean containsNormalized(String phrase) {
        if (phrase == null || phrase.isBlank()) {
            return false;
        }
        String needle = normalizeAlphaNumSpaces(phrase);
        if (needle.isEmpty()) {
            return false;
        }
        for (String item : entries) {
            if (normalizeAlphaNumSpaces(item).contains(needle)) {
                return true;
            }
        }
        return false;
    }

    public List<String> snapshotEntries() {
        return List.copyOf(entries);
    }

    public String fullJoinedText() {
        return String.join("\n", entries);
    }

    public long totalStoredChars() {
        return totalStoredChars.get();
    }

    private static String normalizeAlphaNumSpaces(String s) {
        return s.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9\\s]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }
}
