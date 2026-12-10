package mcai.core.control;

import java.util.List;
import java.util.Map;

/** Read-only world-awareness providers shared by embedded tools and broker replies. */
public interface Providers {
    interface Players {
        List<Map<String, Object>> players();
    }

    interface World {
        Map<String, Object> world();
    }

    /** Registry catalog backing search_registry; kind is "block" or "entity". */
    interface Registry {
        List<String> ids(String kind);
    }
}
