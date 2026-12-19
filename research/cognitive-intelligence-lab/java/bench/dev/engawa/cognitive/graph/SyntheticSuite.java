package dev.engawa.cognitive.graph;

import dev.engawa.episodic.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Deterministic synthetic graph-memory suite. Three independent splits:
 * <ul>
 *   <li>{@code dev}: main vocabulary, used to train/calibrate the relevance predictor and gates.</li>
 *   <li>{@code test}: main vocabulary, independent seeds (same distribution, unseen items).</li>
 *   <li>{@code holdout}: unseen vocabulary + different relation/query wording ("unknown environment"), sharing only
 *       template function words with dev/test. Entity/attribute/value/place tokens have zero overlap with dev/test.</li>
 * </ul>
 * Item types: single_hop, paraphrase, multi_hop (bridge entity two-hop), multi_session (two evidence sessions),
 * knowledge_update (superseded old fact), abstention_oov and abstention_nearmiss.
 *
 * <p>Embedding id convention (for external TSV vectors): passages {@code syn:<itemId>:p<index>} (index = position in
 * {@link SynItem#passages}) and queries {@code syn:<itemId>:q}.
 */
public final class SyntheticSuite {
    public static final long DEFAULT_SEED = 20261219L;
    public static final long BASE_TIME = 1_690_000_000_000L; // 2023-07-25
    public static final long DAY_MS = 86_400_000L;

    public static final class SynPassage {
        public String externalId = "", content = "", sessionId = "", role = "user";
        public int turnIdx = 0;
        public long eventTime = 0, createdAt = 0;
        public boolean hasAnswer = false;
        public int supersedesIdx = -1;
    }

    public static final class SynItem {
        public String id = "", split = "", type = "", query = "", queryId = "";
        public boolean answerable = true;
        public long now = 0;
        public List<SynPassage> passages = new ArrayList<>();
        public List<Integer> answerIdxs = new ArrayList<>();
        public List<Integer> evidenceIdxs = new ArrayList<>();
        public int staleIdx = -1;
        public int updateOldIdx = -1, updateNewIdx = -1;
    }

    // ------------------------------------------------------------------ vocabularies

    private static final class Vocab {
        String[] persons, objects, places, colors, values, attrs, orgs, bridges, plurals;
        String kernel; // "main" | "holdout"
    }

    private static final class Words {
        String inherit, keep, donate, contribute, buy, buyQuery, doctorPassage, doctorQuery, current, change, favorite,
                total, sold, reserved, setAside, benefit, wordShip;
    }

    static final Vocab MAIN = new Vocab();
    static final Vocab HOLDOUT = new Vocab();
    static final Words W_MAIN = new Words();
    static final Words W_HO = new Words();

    static {
        MAIN.kernel = "main";
        MAIN.persons = new String[]{"Mira", "Julian", "Hana", "Omar", "Priya", "Elena", "Tomas", "Nadia", "Felix",
                "Ingrid", "Rafael", "Keiko", "Simon", "Leila", "Victor", "Anika", "Marcus", "Sofia", "Declan", "Yuna"};
        MAIN.objects = new String[]{"lantern", "compass", "violin", "kettle", "telescope", "satchel", "typewriter", "globe",
                "harmonica", "barometer", "chessboard", "kaleidoscope", "pitcher", "metronome", "sextant", "gramophone",
                "locket", "spyglass", "tambourine", "inkwell", "armchair", "mantelpiece"};
        MAIN.places = new String[]{"attic", "harbor", "greenhouse", "library", "observatory", "bakery", "boathouse", "courtyard",
                "lighthouse", "market", "orchard", "pottery", "rooftop", "station", "vineyard", "workshop", "cloister",
                "pavilion", "quarry", "terrace"};
        MAIN.colors = new String[]{"amber", "cobalt", "crimson", "ivory", "jade", "lavender", "ochre", "scarlet", "silver",
                "turquoise", "violet", "copper", "saffron", "charcoal"};
        MAIN.values = new String[]{"cardamom", "marigold", "obsidian", "willow", "pebble", "indigo", "hazelnut", "citrine",
                "juniper", "maple", "quartz", "ginger", "cedar", "sorrel", "linen", "velvet", "clover", "almond", "sandalwood",
                "bergamot", "nutmeg", "paprika", "vanilla", "cinnamon"};
        MAIN.attrs = new String[]{"drink", "dish", "instrument", "flower", "tea", "pastry", "song", "hobby", "destination",
                "fabric", "spice", "paint", "book", "game", "project", "mentor", "recipe", "keepsake"};
        MAIN.orgs = new String[]{"Lantern Club", "Harbor Choir", "Juniper Press", "Cedar Society", "Beacon Foundation",
                "Orchard Fellowship", "Marigold Theater", "Compass Alliance", "Blue Heron Fund", "Copper Kite Lab"};
        MAIN.bridges = new String[]{"Zephyr Key", "Silver Finch", "Copper Kite", "Marigold Crown", "Blue Heron", "Northwind",
                "Iron Kestrel", "Amber Loom", "Glass Sparrow", "Golden Loom", "Velvet Anchor", "Crimson Bell"};
        MAIN.plurals = new String[]{"blankets", "lanterns", "pastries", "paintings", "seedlings", "postcards", "baskets", "mugs",
                "candles", "scarves", "pillows", "pots"};

        HOLDOUT.kernel = "holdout";
        HOLDOUT.persons = new String[]{"Zorvel", "Quenrix", "Plovar", "Brindal", "Corvane", "Daxil", "Elowen", "Fennick",
                "Galvira", "Ivorra", "Jorvak", "Kestrela", "Lorvyn", "Tamsin"};
        HOLDOUT.objects = new String[]{"orrerry", "calyx", "plinth", "tessera", "astrolabe", "bellows", "crucible", "diptych",
                "armillary", "quern", "sistrum", "tabor", "xebec", "zither", "abacus", "lanthorn", "padlock", "vamplate"};
        HOLDOUT.places = new String[]{"menagerie", "scriptorium", "cistern", "pergola", "rotunda", "solarium", "foundry",
                "granary", "aviary", "belfry", "cellar", "dovecote", "estuary", "fjord", "kilnhouse", "workyard"};
        HOLDOUT.colors = new String[]{"vermilion", "cerulean", "chartreuse", "gamboge", "mauve", "puce", "russet", "sable",
                "taupe", "umber", "viridian", "madder"};
        HOLDOUT.values = new String[]{"sorghum", "farro", "spelt", "quinoa", "millet", "amaranth", "buckwheat", "rye", "barley",
                "safflower", "sumac", "tamarind", "fenugreek", "galangal", "horseradish", "jicama", "kohlrabi", "loquat",
                "medlar", "persimmon"};
        HOLDOUT.attrs = new String[]{"implement", "vessel", "botanical", "mineral", "textile", "libation", "concoction", "gadget",
                "relic", "talisman", "beverage", "confection", "melody", "pastime", "fabrication", "curio"};
        HOLDOUT.orgs = new String[]{"Vermilion Tribunal", "Cerulean League", "Scriptorium Guild", "Foundry Union",
                "Granary Trust", "Solarium Council", "Bellows Assembly", "Crucible Order"};
        HOLDOUT.bridges = new String[]{"Vermilion Sigil", "Cerulean Prism", "Russet Reliquary", "Sable Armillary",
                "Taupe Cipher", "Umber Plinth", "Mauve Tessera", "Puce Calyx"};
        HOLDOUT.plurals = new String[]{"tapestries", "crucibles", "calyxes", "abacuses", "zithers", "querns", "tesserae",
                "armillaries", "orrerries", "astrolabes"};

        W_MAIN.inherit = "inherited"; W_MAIN.keep = "kept"; W_MAIN.donate = "donated"; W_MAIN.contribute = "contributed";
        W_MAIN.buy = "purchased"; W_MAIN.buyQuery = "buy"; W_MAIN.doctorPassage = "physician"; W_MAIN.doctorQuery = "doctor";
        W_MAIN.current = "current"; W_MAIN.change = "changed"; W_MAIN.favorite = "favorite"; W_MAIN.total = "total";
        W_MAIN.sold = "sold"; W_MAIN.reserved = "reserved"; W_MAIN.setAside = "set aside"; W_MAIN.benefit = "benefit";
        W_MAIN.wordShip = "shelter";

        W_HO.inherit = "received"; W_HO.keep = "stored"; W_HO.donate = "gave"; W_HO.contribute = "provided";
        W_HO.buy = "acquired"; W_HO.buyQuery = "get"; W_HO.doctorPassage = "apothecary"; W_HO.doctorQuery = "healer";
        W_HO.current = "present"; W_HO.change = "updated"; W_HO.favorite = "preferred"; W_HO.total = "combined";
        W_HO.sold = "handed"; W_HO.reserved = "held"; W_HO.setAside = "put away"; W_HO.benefit = "gathering";
        W_HO.wordShip = "hostel";
    }

    private static Set<String> vocabTokens(Vocab v) {
        Set<String> s = new HashSet<>();
        for (String[] arr : new String[][]{v.persons, v.objects, v.places, v.colors, v.values, v.attrs, v.orgs, v.bridges, v.plurals}) {
            for (String x : arr) for (String t : x.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) if (!t.isEmpty()) s.add(t);
        }
        return s;
    }

    public static int vocabOverlapCount() {
        Set<String> a = vocabTokens(MAIN), b = vocabTokens(HOLDOUT);
        int n = 0;
        for (String t : b) if (a.contains(t)) n++;
        return n;
    }

    public static List<String> vocabOverlapTokens() {
        Set<String> a = vocabTokens(MAIN), b = vocabTokens(HOLDOUT);
        List<String> out = new ArrayList<>();
        for (String t : b) if (a.contains(t)) out.add(t);
        return out;
    }

    private static final String[] OOV_PREFIX = {"Vex", "Quor", "Plen", "Zum", "Krav", "Thorn", "Bren", "Drosk", "Felm", "Grib", "Yorv", "Skel"};
    private static final String[] OOV_SUFFIX = {"ilorn", "vath", "drix", "ilo", "essa", "iquol", "ozar", "ythex", "umbra", "elyn"};

    // ------------------------------------------------------------------ generation

    public static List<SynItem> build(long seed) {
        if (vocabOverlapCount() > 0) throw new IllegalStateException("dev/holdout vocab overlap: " + vocabOverlapTokens());
        List<SynItem> out = new ArrayList<>();
        int[] devCounts = {12, 12, 15, 12, 12, 8, 8};   // single, paraphrase, multi_hop, multi_session, ku, oov, nearmiss
        int[] testCounts = {16, 16, 20, 16, 16, 10, 10};
        int[] hoCounts = {8, 8, 10, 8, 8, 6, 6};
        out.addAll(buildSplit(seed ^ 0x1111L, "dev", MAIN, W_MAIN, devCounts, 0));
        out.addAll(buildSplit(seed ^ 0x2222L, "test", MAIN, W_MAIN, testCounts, 100));
        out.addAll(buildSplit(seed ^ 0x3333L, "holdout", HOLDOUT, W_HO, hoCounts, 200));
        return out;
    }

    private static final String[] TYPES = {"single_hop", "paraphrase", "multi_hop", "multi_session", "knowledge_update", "abstention_oov", "abstention_nearmiss"};

    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    private static List<SynItem> buildSplit(long splitSeed, String split, Vocab v, Words w, int[] counts, int idOffset) {
        List<String> typeBag = new ArrayList<>();
        for (int t = 0; t < TYPES.length; t++) for (int i = 0; i < counts[t]; i++) typeBag.add(TYPES[t]);
        Random orderRng = new Random(mix(splitSeed + 77));
        Collections.shuffle(typeBag, orderRng);
        String prefix = split.equals("dev") ? "dev" : split.equals("test") ? "test" : "ho";
        List<SynItem> items = new ArrayList<>();
        for (int i = 0; i < typeBag.size(); i++) {
            String type = typeBag.get(i);
            String id = String.format(Locale.ROOT, "%s_%04d", prefix, i + 1);
            Random rng = new Random(mix(splitSeed + i * 1000003L + type.hashCode()));
            items.add(buildItem(id, split, type, v, w, rng, i));
        }
        return items;
    }

    private static final class Draft {
        String content, role = "user";
        boolean hasAnswer = false;
        int session;
        int idx = -1;
        int supersedes = -1;
        String kind = "";
    }

    private static final int N_SESSIONS = 9;

    private static SynItem buildItem(String id, String split, String type, Vocab v, Words w, Random rng, int itemOrdinal) {
        SynItem it = new SynItem();
        it.id = id; it.split = split; it.type = type; it.queryId = "syn:" + id + ":q";
        it.answerable = !type.startsWith("abstention");
        it.now = BASE_TIME + 32 * DAY_MS;
        List<List<Draft>> sessions = new ArrayList<>();
        for (int s = 0; s < N_SESSIONS; s++) sessions.add(new ArrayList<>());
        List<Draft> special = new ArrayList<>();
        String person = pick(v.persons, rng);
        int[] used = new int[1];

        switch (type) {
            case "single_hop": {
                String attr = pick(v.attrs, rng);
                String val = pick(v.values, rng);
                String place = pick(v.places, rng);
                Draft g = new Draft(); g.kind = "gold"; g.hasAnswer = true; g.session = 3;
                int variant = rng.nextInt(3);
                if (variant == 0) {
                    g.content = person + "'s " + w.favorite + " " + attr + " is " + val + ", according to a note kept in the " + place + ".";
                    it.query = "What is " + person + "'s " + w.favorite + " " + attr + "?";
                } else if (variant == 1) {
                    String org = pick(v.orgs, rng);
                    g.content = person + " chose " + val + " as the " + attr + " for the " + org + " annual exhibition.";
                    it.query = "Which " + attr + " did " + person + " choose for the " + org + "?";
                } else {
                    g.content = "In the " + place + " workshop, " + person + " labeled the " + attr + " sample as " + val + ".";
                    it.query = "What " + attr + " did " + person + " label in the " + place + " workshop?";
                }
                sessions.get(g.session).add(g); special.add(g);
                it.answerIdxs.add(-1); it.evidenceIdxs.add(-1);
                used[0] = 1;
                addFillers(sessions, v, w, rng, it, person, attr, -1, 36 + rng.nextInt(7));
                break;
            }
            case "paraphrase": {
                String obj = pick(v.objects, rng);
                String color = pick(v.colors, rng);
                String place = pick(v.places, rng);
                Draft g = new Draft(); g.kind = "gold"; g.hasAnswer = true; g.session = 4;
                boolean hard = rng.nextBoolean();
                if (hard) {
                    g.content = person + " " + w.buy + " a " + color + " " + obj + " from a retired " + w.doctorPassage + " in " + place + ".";
                    it.query = "What did " + person + " " + w.buyQuery + " from the " + w.doctorQuery + "?";
                } else {
                    g.content = person + " " + w.buy + " a " + color + " " + obj + " at the " + place + " market.";
                    it.query = "Where did " + person + " " + w.buyQuery + " the " + color + " " + obj + "?";
                }
                sessions.get(g.session).add(g); special.add(g);
                // hard distractors about the same person (never in the gold session, shorter than the gold sentence)
                for (int k = 0; k < 11; k++) {
                    Draft d = new Draft(); d.kind = "hard_distractor";
                    d.session = otherSession(rng, 4);
                    String o2 = pick2(v.objects, rng, obj);
                    String pl2 = pick2(v.places, rng, place);
                    d.content = person + " " + w.donate + " an old " + o2 + " to the " + pl2 + " " + w.benefit + ".";
                    sessions.get(d.session).add(d);
                }
                it.answerIdxs.add(-1); it.evidenceIdxs.add(-1);
                used[0] = 1;
                addFillers(sessions, v, w, rng, it, person, "§", -1, 22 + rng.nextInt(6));
                break;
            }
            case "multi_hop": {
                String obj = pick(v.objects, rng);
                String bridge = pick(v.bridges, rng);
                String place = pick(v.places, rng);
                String color = pick(v.colors, rng);
                String org = pick(v.orgs, rng);
                Draft a = new Draft(); a.kind = "support"; a.session = 2;
                a.content = person + " " + w.inherit + " a rare " + obj + " known as the " + bridge + " from a distant relative.";
                Draft b = new Draft(); b.kind = "gold"; b.hasAnswer = true; b.session = 6;
                b.content = "The " + bridge + " is " + w.keep + " in the " + place + " beside a " + color + " cabinet for the " + org + " annual exhibition.";
                it.query = "Where is the " + obj + " that " + person + " " + w.inherit + " " + w.keep + "?";
                sessions.get(a.session).add(a); sessions.get(b.session).add(b);
                special.add(a); special.add(b);
                it.evidenceIdxs.add(-1); it.evidenceIdxs.add(-1);
                it.answerIdxs.add(-1);
                // parallel distractors outside the two gold sessions: they lexically match the query verb ("kept" /
                // "inherited") but are not connected to the person/bridge; BM25 fills its top-10 with them, while PPR
                // reaches the answer passage through the bridge entity.
                for (int k = 0; k < 12; k++) {
                    Draft d = new Draft(); d.kind = "parallel";
                    d.session = otherSession(rng, 2, 6);
                    d.content = "The " + pick2(v.bridges, rng, bridge) + " is " + w.keep + " in the " + pick(v.places, rng)
                            + " beside a " + pick(v.colors, rng) + " cabinet.";
                    sessions.get(d.session).add(d);
                }
                for (int k = 0; k < 8; k++) {
                    Draft d = new Draft(); d.kind = "parallel";
                    d.session = otherSession(rng, 2, 6);
                    d.content = pick2(v.persons, rng, person) + " " + w.inherit + " a rare " + pick2(v.objects, rng, obj)
                            + " known as the " + pick2(v.bridges, rng, bridge) + " from a distant relative.";
                    sessions.get(d.session).add(d);
                }
                used[0] = 2;
                addFillers(sessions, v, w, rng, it, person, "§", -1, 12 + rng.nextInt(4));
                break;
            }
            case "multi_session": {
                String pl1 = pick(v.places, rng), pl2 = pick2(v.places, rng, pl1);
                String items = pick(v.plurals, rng);
                int n1 = 3 + rng.nextInt(9), n2 = 3 + rng.nextInt(9);
                Draft a = new Draft(); a.kind = "gold"; a.hasAnswer = true; a.session = 3;
                Draft b = new Draft(); b.kind = "gold"; b.hasAnswer = true; b.session = 7;
                a.content = "For the " + pl1 + " " + w.wordShip + " drive, " + person + " " + w.donate + " " + n1 + " handmade " + items + ".";
                b.content = "At the " + pl2 + " charity " + w.benefit + ", " + person + " " + w.contribute + " " + n2 + " more " + items + ".";
                it.query = "How many " + items + " did " + person + " " + w.donate + " and " + w.contribute + " in " + w.total + "?";
                sessions.get(a.session).add(a); sessions.get(b.session).add(b);
                special.add(a); special.add(b);
                it.evidenceIdxs.add(-1); it.evidenceIdxs.add(-1);
                it.answerIdxs.add(-1); it.answerIdxs.add(-1);
                // hard distractors: same person + same items, different verbs/places
                for (int k = 0; k < 3; k++) {
                    Draft d = new Draft(); d.kind = "hard_distractor";
                    d.session = 0 + rng.nextInt(N_SESSIONS);
                    if (k == 0) d.content = person + " " + w.sold + " " + (2 + rng.nextInt(7)) + " " + items + " at the " + pick(v.places, rng) + " flea market.";
                    else if (k == 1) d.content = "A neighbor asked " + person + " to repair " + (2 + rng.nextInt(6)) + " " + items + " near the " + pick(v.places, rng) + ".";
                    else d.content = "The " + pick(v.places, rng) + " " + w.reserved + " " + (2 + rng.nextInt(6)) + " " + items + " for " + person + "'s birthday table.";
                    sessions.get(d.session).add(d);
                }
                used[0] = 2;
                addFillers(sessions, v, w, rng, it, person, "§", -1, 34 + rng.nextInt(6));
                break;
            }
            case "knowledge_update": {
                String attr = pick(v.attrs, rng);
                String v1 = pick(v.values, rng), v2 = pick2(v.values, rng, v1);
                String place = pick(v.places, rng);
                Draft oldP = new Draft(); oldP.kind = "old"; oldP.session = 2;
                oldP.content = person + "'s " + attr + " was " + v1 + " before the " + place + " trip.";
                Draft newP = new Draft(); newP.kind = "new"; newP.hasAnswer = true; newP.session = 6; newP.supersedes = 0; // resolved later
                newP.content = person + " " + w.change + " " + attr + ": it is now " + v2 + " instead of " + v1 + ".";
                it.query = "What is " + person + "'s " + w.current + " " + attr + "?";
                sessions.get(oldP.session).add(oldP); sessions.get(newP.session).add(newP);
                special.add(oldP); special.add(newP);
                it.evidenceIdxs.add(-1); it.answerIdxs.add(-1);
                it.updateOldIdx = -2; it.updateNewIdx = -3; // markers to resolve
                used[0] = 2;
                addFillers(sessions, v, w, rng, it, person, attr, -1, 36 + rng.nextInt(7));
                break;
            }
            case "abstention_oov": {
                String attr = pick(v.attrs, rng);
                String oovP = nonce(rng), oovPl = nonce(rng);
                it.query = "What is " + oovP + "'s " + w.favorite + " " + attr + " in the " + oovPl + "?";
                it.answerable = false;
                used[0] = 0;
                addFillers(sessions, v, w, rng, it, person, "§", -1, 36 + rng.nextInt(7));
                break;
            }
            case "abstention_nearmiss": {
                String a1 = pick(v.attrs, rng), a2 = pick2(v.attrs, rng, a1);
                String v1 = pick(v.values, rng), v2 = pick(v.values, rng);
                String other = pick2(v.persons, rng, person);
                Draft p1 = new Draft(); p1.kind = "near_person"; p1.session = 2;
                p1.content = person + "'s " + a1 + " is " + v1 + ".";
                Draft p2 = new Draft(); p2.kind = "near_attr"; p2.session = 6;
                p2.content = other + "'s " + a2 + " is " + v2 + ".";
                it.query = "What is " + person + "'s " + a2 + "?";
                it.answerable = false;
                sessions.get(p1.session).add(p1); sessions.get(p2.session).add(p2);
                // extra hard distractors: person with other attrs, other people with target attr a2
                for (int k = 0; k < 2; k++) {
                    Draft d = new Draft(); d.kind = "hard_distractor"; d.session = rng.nextInt(N_SESSIONS);
                    if (k == 0) d.content = person + "'s " + pick2(v.attrs, rng, a2) + " is " + pick(v.values, rng) + ".";
                    else d.content = pick2(v.persons, rng, person) + "'s " + a2 + " is " + pick(v.values, rng) + ".";
                    sessions.get(d.session).add(d);
                }
                used[0] = 0;
                // fillers must never contain person + a2 together
                List<String> forbidBigrams = Arrays.asList((person + " 's " + a2).toLowerCase(Locale.ROOT), (person + " " + a2).toLowerCase(Locale.ROOT));
                fillWithForbidden(sessions, v, w, rng, person, forbidBigrams, 36 + rng.nextInt(7), a2);
                break;
            }
            default: throw new IllegalArgumentException(type);
        }

        // fill every session to 4-5 passages with fillers (except abstention_nearmiss already filled)
        if (!type.equals("abstention_nearmiss")) {
            // handled by addFillers inside cases
        }

        // ---- assemble sessions: shuffle inside each session, flatten chronologically
        List<Draft> ordered = new ArrayList<>();
        for (int s = 0; s < N_SESSIONS; s++) {
            List<Draft> list = sessions.get(s);
            Collections.shuffle(list, rng);
            for (int t = 0; t < list.size(); t++) {
                Draft d = list.get(t);
                d.idx = ordered.size();
                ordered.add(d);
                SynPassage sp = new SynPassage();
                sp.externalId = "syn:" + id + ":p" + d.idx;
                sp.content = d.content;
                sp.sessionId = id + "_s" + s;
                sp.turnIdx = t;
                sp.role = "user";
                sp.eventTime = BASE_TIME + s * 2 * DAY_MS + t * 1000L;
                sp.createdAt = sp.eventTime;
                sp.hasAnswer = d.hasAnswer;
                it.passages.add(sp);
            }
        }
        // resolve gold references
        Draft gold = null, support = null, oldP = null, newP = null;
        for (Draft d : special) {
            if (d.kind.equals("gold")) gold = d;
            else if (d.kind.equals("support")) support = d;
            else if (d.kind.equals("old")) oldP = d;
            else if (d.kind.equals("new")) newP = d;
        }
        switch (type) {
            case "single_hop": case "paraphrase":
                it.answerIdxs.set(0, gold.idx); it.evidenceIdxs.set(0, gold.idx); break;
            case "multi_hop":
                it.evidenceIdxs.set(0, support.idx); it.evidenceIdxs.set(1, gold.idx);
                it.answerIdxs.set(0, gold.idx); break;
            case "multi_session": {
                List<Draft> gs = new ArrayList<>();
                for (Draft d : special) if (d.kind.equals("gold")) gs.add(d);
                gs.sort((a, b) -> Integer.compare(a.idx, b.idx));
                it.evidenceIdxs.set(0, gs.get(0).idx); it.evidenceIdxs.set(1, gs.get(1).idx);
                it.answerIdxs.set(0, gs.get(0).idx); it.answerIdxs.set(1, gs.get(1).idx);
                break;
            }
            case "knowledge_update":
                it.updateOldIdx = oldP.idx; it.updateNewIdx = newP.idx; it.staleIdx = oldP.idx;
                it.answerIdxs.set(0, newP.idx); it.evidenceIdxs.set(0, newP.idx);
                it.passages.get(newP.idx).supersedesIdx = oldP.idx;
                // new passage becomes known (created_at) one day after its event time (still before later sessions? keep = event time for clean comparison)
                break;
            default: break;
        }
        return it;
    }

    private static void addFillers(List<List<Draft>> sessions, Vocab v, Words w, Random rng, SynItem it, String person, String avoidAttr, int dummy, int targetTotal) {
        fillWithForbidden(sessions, v, w, rng, person, new ArrayList<>(), targetTotal, avoidAttr);
        // top up to at least 4 passages per session
        for (int s = 0; s < N_SESSIONS; s++) {
            while (sessions.get(s).size() < 4) {
                Draft d = new Draft(); d.session = s; d.content = filler(v, w, rng, person, avoidAttr, null);
                sessions.get(s).add(d);
            }
        }
    }

    private static void fillWithForbidden(List<List<Draft>> sessions, Vocab v, Words w, Random rng, String person,
                                          List<String> forbidBigrams, int targetTotal, String avoidAttr) {
        int total = 0;
        for (List<Draft> l : sessions) total += l.size();
        int guard = 0;
        while (total < targetTotal && guard++ < 400) {
            int s = rng.nextInt(N_SESSIONS);
            if (sessions.get(s).size() >= 6) continue;
            Draft d = new Draft(); d.session = s;
            d.content = filler(v, w, rng, person, avoidAttr, null);
            String norm = d.content.toLowerCase(Locale.ROOT);
            boolean bad = false;
            for (String f : forbidBigrams) if (norm.contains(f)) { bad = true; break; }
            if (bad) continue;
            sessions.get(s).add(d);
            total++;
        }
        for (int s = 0; s < N_SESSIONS; s++) {
            while (sessions.get(s).size() < 3) {
                Draft d = new Draft(); d.session = s;
                d.content = filler(v, w, rng, person, avoidAttr, null);
                String norm = d.content.toLowerCase(Locale.ROOT);
                boolean bad = false;
                for (String f : forbidBigrams) if (norm.contains(f)) { bad = true; break; }
                if (bad) continue;
                sessions.get(s).add(d);
            }
        }
    }

    private static String filler(Vocab v, Words w, Random rng, String mainPerson, String avoidAttr, String avoidPerson) {
        String q = pick(v.persons, rng);
        int guard = 0;
        while ((q.equals(mainPerson) || q.equals(avoidPerson)) && guard++ < 20) q = pick(v.persons, rng);
        String attr = pick(v.attrs, rng);
        guard = 0;
        while ((attr.equals(avoidAttr) || attr.equals("§")) && guard++ < 20) attr = pick(v.attrs, rng);
        String val = pick(v.values, rng);
        String color = pick(v.colors, rng);
        String obj = pick(v.objects, rng);
        String obj2 = pick2(v.objects, rng, obj);
        String place = pick(v.places, rng);
        String place2 = pick2(v.places, rng, place);
        String org = pick(v.orgs, rng);
        int variant = rng.nextInt(10);
        switch (variant) {
            case 0: return q + "'s " + w.favorite + " " + attr + " is " + val + ".";
            case 1: return q + " keeps a " + color + " " + obj + " in the " + place + ".";
            case 2: return "During the " + place + " festival, " + q + " displayed a " + color + " " + obj + ".";
            case 3: return q + " wrote a note about " + val + " and " + attr + " near the " + place + ".";
            case 4: return "The " + org + " asked " + q + " to bring " + val + " to the " + place + " meeting.";
            case 5: return "A " + color + " " + obj + " was left beside the " + place + " entrance by " + q + ".";
            case 6: return q + " placed a " + color + " " + obj2 + " on the " + place + " shelf.";
            case 7: return "Every " + "spring, " + q + " visits the " + place2 + " to buy " + val + ".";
            case 8: return "The " + org + " left its " + color + " " + obj + " inside the " + place + ".";
            default: return q + " mentioned that the " + place + " " + attr + " reminds them of " + val + ".";
        }
    }

    private static String pick(String[] a, Random r) { return a[r.nextInt(a.length)]; }

    private static int otherSession(Random r, int... exclude) {
        int s = r.nextInt(N_SESSIONS);
        int guard = 0;
        outer:
        while (guard++ < 100) {
            for (int e : exclude) if (s == e) { s = r.nextInt(N_SESSIONS); continue outer; }
            return s;
        }
        return s;
    }

    private static String pick2(String[] a, Random r, String not) {
        String x = pick(a, r);
        int guard = 0;
        while (x.equals(not) && guard++ < 30) x = pick(a, r);
        return x;
    }

    private static String nonce(Random r) {
        return OOV_PREFIX[r.nextInt(OOV_PREFIX.length)] + OOV_SUFFIX[r.nextInt(OOV_SUFFIX.length)];
    }

    // ------------------------------------------------------------------ export

    public static Map<String, Object> toJson(List<SynItem> items, long seed) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("suite", "engawa_graph_memory_synthetic_v1");
        root.put("seed", seed);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("embedding_id_conventions", "passages: syn:<item_id>:p<index>; queries: syn:<item_id>:q");
        meta.put("embedding_tsv_format", "id<TAB>space-separated floats   OR   id<TAB>b64:<base64 little-endian float32>");
        meta.put("dev_holdout_vocab_overlap_tokens", vocabOverlapCount());
        meta.put("note", "dev/test share the main vocabulary; holdout uses unseen entity/attribute/value/place pools and different relation/query wording; template function words are shared");
        root.put("meta", meta);
        Map<String, Object> counts = new LinkedHashMap<>();
        for (SynItem it : items) counts.merge(it.split, 1, (a, b) -> ((Number) a).intValue() + ((Number) b).intValue());
        root.put("split_counts", counts);
        List<Object> arr = new ArrayList<>();
        for (SynItem it : items) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", it.id); m.put("split", it.split); m.put("type", it.type);
            m.put("query", it.query); m.put("query_id", it.queryId); m.put("answerable", it.answerable);
            m.put("now", it.now);
            List<Object> ps = new ArrayList<>();
            for (SynPassage p : it.passages) {
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("external_id", p.externalId); pm.put("content", p.content); pm.put("session_id", p.sessionId);
                pm.put("turn_idx", p.turnIdx); pm.put("role", p.role); pm.put("event_time", p.eventTime);
                pm.put("created_at", p.createdAt); pm.put("has_answer", p.hasAnswer);
                if (p.supersedesIdx >= 0) pm.put("supersedes_external_id", it.passages.get(p.supersedesIdx).externalId);
                ps.add(pm);
            }
            m.put("passages", ps);
            List<String> ans = new ArrayList<>();
            for (int i : it.answerIdxs) if (i >= 0) ans.add(it.passages.get(i).externalId);
            m.put("answer_passages", ans);
            List<String> ev = new ArrayList<>();
            for (int i : it.evidenceIdxs) if (i >= 0) ev.add(it.passages.get(i).externalId);
            m.put("evidence_passages", ev);
            if (it.staleIdx >= 0) m.put("stale_passage", it.passages.get(it.staleIdx).externalId);
            List<String> gs = new ArrayList<>();
            for (int i : it.answerIdxs) if (i >= 0) { String s = it.passages.get(i).sessionId; if (!gs.contains(s)) gs.add(s); }
            m.put("gold_sessions", gs);
            arr.add(m);
        }
        root.put("items", arr);
        return root;
    }

    public static void export(Path path, List<SynItem> items, long seed) throws Exception {
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        Files.writeString(path, Json.stringify(toJson(items, seed)), StandardCharsets.UTF_8);
    }
}
