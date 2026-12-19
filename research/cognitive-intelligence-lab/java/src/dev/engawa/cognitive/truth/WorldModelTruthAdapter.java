package dev.engawa.cognitive.truth;

import dev.engawa.world.BeliefEngine;
import dev.engawa.world.Ev;
import dev.engawa.world.WorldModel;

import java.util.ArrayList;
import java.util.List;

/**
 * Integration helper between the existing {@code dev.engawa.world} Dynamic World Model and the truth
 * maintenance engine. It only reads {@link WorldModel} / {@link Ev}; the existing engine is never
 * modified or replaced.
 */
public final class WorldModelTruthAdapter {
    private WorldModelTruthAdapter() {}

    public static String nodeId(String eventId) { return "ev:" + eventId; }

    public static String propositionOf(Ev ev) {
        String et = ev.eventType == null ? "" : ev.eventType;
        switch (et) {
            case "location":
                if (ev.has("person") && ev.has("place")) return "location(" + ev.a("person") + ")=" + ev.a("place");
                break;
            case "possession":
                if (ev.has("owner") && ev.has("object")) return "possesses(" + ev.a("owner") + "," + ev.a("object") + ")";
                break;
            case "emotion":
                if (ev.has("person") && ev.has("emotion")) return "emotion(" + ev.a("person") + ")=" + ev.a("emotion");
                break;
            case "relation":
                if (ev.has("a") && ev.has("b") && ev.has("relation")) {
                    return "relation(" + ev.a("a") + "," + ev.a("b") + ")=" + ev.a("relation");
                }
                break;
            case "statement": case "claim": case "confirmation": case "observation": case "action":
                if (ev.has("topic") && ev.has("value")) return "topic(" + ev.a("topic") + ")=" + ev.a("value");
                break;
            default:
                break;
        }
        return et + "#" + ev.eventId;
    }

    /**
     * Adapts one {@link Ev} into the TMS as an observed evidence node. Ev retractions retract the target
     * evidence node instead of creating a derived node. Returns the created/observed node id, or null.
     */
    public static String observeEv(TruthMaintenanceEngine engine, Ev ev, long at) {
        if (ev == null) return null;
        boolean retraction = ev.retractsEventId != null && !ev.retractsEventId.isEmpty();
        if (retraction) {
            engine.retractEvidence(nodeId(ev.retractsEventId), at);
            if ("retracted".equals(ev.state) || "misrecognition".equals(ev.state) || "retraction".equals(ev.eventType)) return null;
        }
        if ("retracted".equals(ev.state) || "misrecognition".equals(ev.state)) return null;
        String nid = nodeId(ev.eventId);
        engine.observe(nid, propositionOf(ev), ev.confidence, "ev:" + ev.eventId, at);
        return nid;
    }

    /**
     * Ingests every event of an existing WorldModel visible as of {@code (asKnownAt, eventTimeCap)} into
     * the TMS. The WorldModel is only read, never mutated.
     */
    public static List<String> ingestWorldModel(TruthMaintenanceEngine engine, WorldModel wm, long asKnownAt, long eventTimeCap) {
        List<String> created = new ArrayList<>();
        for (Ev ev : wm.events.values()) {
            if (ev.availableMs > asKnownAt || ev.mediaMs > eventTimeCap) continue;
            String nid = observeEv(engine, ev, Math.max(0L, ev.availableMs));
            if (nid != null) created.add(nid);
        }
        return created;
    }

    /**
     * Projects a WorldModel belief into the TMS. When the WorldModel's independent evidence nodes were
     * already ingested and are IN, the projection is a DERIVED node justified by them (so retracting an
     * evidence node invalidates the projection); otherwise it is added as an observed projection.
     */
    public static String projectBelief(TruthMaintenanceEngine engine, WorldModel wm, String variable,
                                       long asKnownAt, long eventTimeCap, long at) {
        BeliefEngine.Result r = wm.currentBelief(variable, asKnownAt, eventTimeCap);
        if (r == null || r.value == null) return null;
        String nid = "belief:" + variable + "=" + r.value;
        if (engine.node(nid) != null) return nid;
        List<String> ants = new ArrayList<>();
        List<String> src = r.independentIds.isEmpty() ? r.evidenceIds : r.independentIds;
        for (String eid : src) {
            String e = nodeId(eid);
            if (engine.node(e) != null && engine.isIn(e) && !ants.contains(e)) ants.add(e);
        }
        if (!ants.isEmpty()) {
            double ruleConf = Math.max(0.05, Math.min(0.99, r.confidence));
            engine.addJustification("wm-projection:" + nid, ants, nid, ruleConf,
                    "WorldModel belief projection " + variable, at);
            return nid;
        }
        engine.observe(nid, variable + "=" + r.value, r.confidence, "wm:" + variable, at);
        return nid;
    }
}
