package mcai.core.control;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;

/**
 * Curated aesthetics checklists served by build_guide (read-only, no session,
 * no LLM). Mirrors the TS BUILD_GUIDE map in mcp-server/src/tools/handlers.ts
 * 1:1; keep both copies in sync.
 */
public final class BuildGuide {
    public static final List<String> TOPICS = List.of(
        "composition", "palette", "lighting", "proportions", "detailing", "loop");

    public static final Map<String, String> BUILD_GUIDE = Map.ofEntries(
        Map.entry("composition", String.join("\n",
            "composition - checks",
            "- Silhouette before surface: vary the roofline (gable/chimney/dormer); break long facades with a wing/porch/tower. A single extruded box is the clearest AI tell.",
            "- Rule of thirds: entrance or dominant feature near 1/3 of the facade width; perfectly centered symmetry reads stamped, asymmetric massing reads built.",
            "- Scale: 1 block ~ 1 m, player ~1.8 blocks; cozy room 5-7 across, hall 9-12. Doors feel small at build scale - trust the numbers.",
            "- Must read at 64+ blocks; fix massing in blockout before any detail.")),
        Map.entry("palette", String.join("\n",
            "palette - checks",
            "- Pick 3-5 base blocks + 1 accent before placing anything and stay inside that set (e.g. stone bricks + andesite + deepslate bricks, dark oak accent).",
            "- Texture variance without new colors: stairs/slabs/wall versions of the same family give depth for free.",
            "- Avoid noise: max ~6 materials per facade; repeat window modules and pilaster rhythms, one accent per sightline.",
            "- Depth: windows inset 1, doors in a 1-block reveal, eaves/floors overhang 1; frame openings (trapdoor shutters, stair sills).")),
        Map.entry("lighting", String.join("\n",
            "lighting - checks",
            "- Lanterns (torches early) every 6-8 blocks along paths, corridors and under eaves; spacing consistency beats fixture variety.",
            "- Hide the light: hanging lanterns under eaves ({hanging:\"true\"}), light blocks recessed behind stairs/slabs; confirm ids with search_registry (kind block, query light).",
            "- Night readability: interiors and paths reach light level 8+; check get_world_state; one night capture_view only if the host supports vision.")),
        Map.entry("proportions", String.join("\n",
            "proportions - checks",
            "- Floor height 4-5 blocks floor-to-ceiling (plan_layout floor_height 4-5; manual wall_run with the floor row at the base).",
            "- Doorway 1x2: wall_run opening {width:1, height:2, type:\"door\"}.",
            "- Window rhythm every 3 blocks (plan_layout window_spacing 3; manual openings at offsets 3, 6, 9...); 2x2 typical, wall height >= opening height + 1.",
            "- Set the wall base one row above the floor block so the door threshold is flush - a 1-block door lip is the most common proportion bug.")),
        Map.entry("detailing", String.join("\n",
            "detailing - checks (after verify_plan PASS)",
            "- Add a deliberate second layer: fences/walls as trim and railings; trapdoors as shutters, hatches and lids.",
            "- Buttons at head height as fake hardware, one per 3-4 blocks; banners via states ({rotation:\"8\"}) beside doors.",
            "- Item frames (spawn_item_frame) for maps/shops, one lived-in corner per room; armor stands (spawn_armor_stand, arms:true, pose standing|sitting|salute|sleeping|reading, held_item) for guards and vignettes.",
            "- Detail the primary sightline (approach + entrance) at one element per 3-4 blocks; leave backs and hidden faces plain.")),
        Map.entry("loop", String.join("\n",
            "loop - canonical build loop",
            "1. Recon: session_start (reserve site); get_heightmap, get_world_state, search_registry.",
            "2. Blockout: plan_layout dry run (no apply) -> ops + summary; or hand-authored wall_run/floor_slab/fill_box ops.",
            "3. Apply: apply_ops (<=256 ops/call) in engine order clear_foundation -> floor_slab -> wall_run -> fill_box.",
            "4. Verify: verify_plan PASS/FAIL in text (block ids only, states ignored); scan_region/get_block for reads.",
            "5. Detail: apply_ops set_block with states; spawn_armor_stand/spawn_item_frame/spawn_display/summon_mob.",
            "6. Polish: replace_blocks palette passes; undo_last for fixes.",
            "7. Evidence: capture_view only at start and end (vision budget, max 2); never per step."))
    );

    private BuildGuide() {
    }

    /** Reply body: one topic, or every topic in TOPICS order joined by a blank line. */
    public static ObjectNode reply(String topic) {
        ObjectNode out = ToolRouter.MAPPER.createObjectNode();
        if (topic == null || topic.isEmpty()) {
            ArrayNode topics = out.putArray("topics");
            TOPICS.forEach(topics::add);
            StringBuilder all = new StringBuilder();
            for (String t : TOPICS) {
                if (all.length() > 0) {
                    all.append("\n\n");
                }
                all.append(BUILD_GUIDE.get(t));
            }
            out.put("content", all.toString());
        } else {
            out.put("topic", topic);
            out.put("content", BUILD_GUIDE.get(topic));
        }
        return out;
    }
}
