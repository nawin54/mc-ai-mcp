package mcai.core.control;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Shared filter+paging for search_registry (embedded router and broker replies). */
public final class RegistrySearch {
    /** Default and hard per-call cap; keeps the JSON reply well under 4KB. */
    public static final int MAX_LIMIT = 50;

    public record Page(List<String> ids, int total, boolean hasMore) {}

    private RegistrySearch() {}

    public static Page search(List<String> ids, String query, int limit, int page) {
        int lim = limit < 1 || limit > MAX_LIMIT ? MAX_LIMIT : limit;
        int pg = Math.max(0, page);
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<String> hits = new ArrayList<>();
        if (ids != null) {
            for (String id : ids) {
                if (id != null && (q.isEmpty() || id.contains(q))) hits.add(id);
            }
        }
        Collections.sort(hits);
        int total = hits.size();
        int from = (int) Math.min(total, (long) pg * lim);
        int to = Math.min(total, from + lim);
        return new Page(new ArrayList<>(hits.subList(from, to)), total, to < total);
    }
}
