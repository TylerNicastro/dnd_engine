import java.util.*;

public class FeatureMovementTest {
    private static Map<String, Object> activation(String type, List<String> values, int number, String who) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("type", type);
        a.put("values", values);
        if (number > 0) a.put("number", number);
        a.put("who", Collections.singletonMap("values", Collections.singletonList(who)));
        return a;
    }

    private static Map<String, Object> feature(String name, Map<String, Object> activation) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("name", name);
        f.put("kind", ClassFeatures.K_FEATURE);
        f.put("level", 1);
        f.put("activations", Collections.singletonList(activation));
        return f;
    }

    private static Map<String, Object> condition(String type, String value, String who) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("type", type);
        c.put("values", Collections.singletonList(value));
        c.put("who", Collections.singletonMap("values", Collections.singletonList(who)));
        return c;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) {
        FeatureSim.boot();
        Map<String, Object> fighter = ClassData.get("Fighter");
        List<Object> classFeatures = (List<Object>) fighter.get("features");
        classFeatures.add(feature("Movement Test", activation(FeatureSchema.A_MOVE,
                Collections.<String>emptyList(), 0, "Self")));
        classFeatures.add(feature("Enemy Movement Test", activation(FeatureSchema.A_MOVE,
                Collections.<String>emptyList(), 0, "Any Enemy")));
        Map<String, Object> toward = feature("Moved Toward Test", activation(FeatureSchema.A_MOVE,
                Collections.<String>emptyList(), 0, "Self"));
        toward.put("condition", Arrays.asList(
                condition(FeatureSchema.C_MOVE, FeatureSchema.V_TOWARD, "Self"),
                condition(FeatureSchema.C_IS, FeatureSchema.V_IS_ENEMY, "Target")));
        classFeatures.add(toward);
        classFeatures.add(feature("Proximity Enter Test", activation(FeatureSchema.A_PROXIMITY,
                Collections.singletonList("Enter"), 10, "Any Enemy")));
        classFeatures.add(feature("Proximity Exit Test", activation(FeatureSchema.A_PROXIMITY,
                Collections.singletonList("Exit"), 10, "Any Enemy")));
        ClassFeatures.clearCache();

        FeatureSim sim = new FeatureSim(1);
        sim.setup(FeatureSim.character("Fighter", "", Collections.<String, String>emptyMap()));
        sim.firedKeys.clear();

        FeatureRuntime.fireMove(sim.pc);
        check(sim.firedKeys.contains("Fighter:Movement Test"), "Move activation did not fire for the mover");

        sim.firedKeys.clear();
        FeatureRuntime.fireMove(sim.foe);
        check(sim.firedKeys.contains("Fighter:Enemy Movement Test"), "Move activation did not fire for an enemy moving");

        sim.firedKeys.clear();
        Map<CombatPanel.Tok, int[]> start = new LinkedHashMap<>();
        start.put(sim.pc, new int[]{5, 5});
        start.put(sim.foe, new int[]{10, 5});
        sim.pc.x = 8;
        sim.foe.x = 10;
        FeatureRuntime.fireMove(sim.pc, start);
        check(sim.firedKeys.contains("Fighter:Moved Toward Test"), "Moved Toward Target did not match a closer enemy");

        sim.firedKeys.clear();
        start.put(sim.pc, new int[]{8, 5});
        sim.pc.x = 5;
        FeatureRuntime.fireMove(sim.pc, start);
        check(!sim.firedKeys.contains("Fighter:Moved Toward Test"), "Moved Toward Target matched movement away from the target");

        sim.firedKeys.clear();
        FeatureRuntime.proximityChanges(sim.foe, sim.pc, 12, 11);
        check(sim.firedKeys.isEmpty(), "Proximity fired without crossing its threshold");
        FeatureRuntime.proximityChanges(sim.foe, sim.pc, 15, 10);
        check(sim.firedKeys.contains("Fighter:Proximity Enter Test"), "Proximity Enter did not fire");

        sim.firedKeys.clear();
        FeatureRuntime.proximityChanges(sim.foe, sim.pc, 10, 15);
        check(sim.firedKeys.contains("Fighter:Proximity Exit Test"), "Proximity Exit did not fire");
        System.out.println("Movement and proximity activation tests passed.");
    }
}
