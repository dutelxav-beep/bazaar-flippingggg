package xav.bazaarflips;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Détecte les BIN sous-évalués de l'Hôtel des ventes (API publique Hypixel) et ALERTE dans le chat.
 * Compare avec des annonces VRAIMENT comparables (même ID d'item, étoiles, enchantement ultime, niveau de pet...)
 * en lisant le NBT de chaque item. Aucun achat automatique: c'est toi qui confirmes dans le jeu.
 */
public class Sniper {
    record Auction(String uuid, String name, long price, String bytes, long start) {}
    record Alert(String uuid, String name, long price, long next, long profit, long start) {}

    private static final class Data {
        final Set<String> uuids = new HashSet<>();
        final Map<String, Integer> counts = new HashMap<>();
        final Map<String, PriorityQueue<Auction>> cheapest = new HashMap<>(); // les KEEP moins chers par nom
    }

    static final List<Alert> recent = new CopyOnWriteArrayList<>();
    private static volatile Set<String> seen = null; // null = premier cycle (on mémorise sans alerter)
    private static volatile long lastUpdated = 0;

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private static final String URL = "https://api.hypixel.net/v2/skyblock/auctions?page=";
    static final double AH_FEE = 0.03;   // frais approximatifs de mise en vente + réclamation
    static final int MIN_LISTINGS = 3;   // nb min d'annonces du même nom
    static final int MIN_SAME = 2;       // nb min d'AUTRES annonces vraiment comparables
    static final int KEEP = 20;          // annonces les moins chères gardées en mémoire par nom
    static final int BATCH = 12;         // pages téléchargées en parallèle
    static final int POLL_SECONDS = 3;   // fréquence de vérification de la mise à jour de l'API
    private static final List<String> SKIP = List.of("Rune", "Attribute Shard", "Pet Skin");
    private static final Pattern LVL = Pattern.compile("\\[Lvl (\\d+)]");

    static void start() {
        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "bazaarflips-sniper"); t.setDaemon(true); return t;
        });
        ex.scheduleWithFixedDelay(() -> {
            try { if (Config.I.sniperOn) cycle(); } catch (Throwable ignored) {}
        }, 5, POLL_SECONDS, TimeUnit.SECONDS);
    }

    static void setOn(boolean on) {
        Config.I.sniperOn = on;
        seen = null; lastUpdated = 0; // repart à zéro pour pas alerter sur des vieilles annonces
        Config.save();
    }

    static void toggle() {
        setOn(!Config.I.sniperOn);
        BazaarFlipsMod.say(Config.I.sniperOn ? "§aSniper activé §7(les premières alertes arrivent après ~1-2 minutes)" : "§cSniper désactivé");
    }

    private static JsonObject page(int n) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(URL + n)).timeout(Duration.ofSeconds(25))
            .header("User-Agent", "BazaarFlips/1.0").build();
        return JsonParser.parseString(HTTP.send(req, HttpResponse.BodyHandlers.ofString()).body()).getAsJsonObject();
    }

    private static void collect(JsonObject page, Data d) {
        for (JsonElement el : page.getAsJsonArray("auctions")) {
            JsonObject o = el.getAsJsonObject();
            if (!o.has("bin") || !o.get("bin").getAsBoolean()) continue;
            if (o.has("claimed") && o.get("claimed").getAsBoolean()) continue;
            String uuid = o.get("uuid").getAsString(), name = o.get("item_name").getAsString();
            d.uuids.add(uuid);
            d.counts.merge(name, 1, Integer::sum);
            PriorityQueue<Auction> h = d.cheapest.computeIfAbsent(name,
                k -> new PriorityQueue<>(Comparator.comparingLong(Auction::price).reversed()));
            h.add(new Auction(uuid, name, o.get("starting_bid").getAsLong(), o.get("item_bytes").getAsString(),
                o.has("start") ? o.get("start").getAsLong() : 0));
            if (h.size() > KEEP) h.poll(); // enlève le plus cher
        }
    }

    static void cycle() throws Exception {
        JsonObject p0 = page(0);
        long updated = p0.get("lastUpdated").getAsLong();
        if (updated == lastUpdated) return; // rien de nouveau côté API
        int pages = p0.get("totalPages").getAsInt();

        Data d = new Data();
        collect(p0, d);
        for (int start = 1; start < pages; start += BATCH) {
            List<CompletableFuture<JsonObject>> fs = new ArrayList<>();
            for (int i = start; i < Math.min(pages, start + BATCH); i++) {
                final int pg = i;
                fs.add(CompletableFuture.supplyAsync(() -> { try { return page(pg); } catch (Exception e) { return null; } }));
            }
            for (CompletableFuture<JsonObject> f : fs) {
                JsonObject pj = f.join();
                if (pj != null && pj.has("auctions")) collect(pj, d);
            }
        }
        lastUpdated = updated;
        analyze(d);
    }

    // ---------- Clé de comparaison: deux annonces ne sont comparables que si leur clé est identique ----------

    @SuppressWarnings("unchecked")
    private static Object dig(Object o, String... path) {
        for (String p : path) {
            if (o instanceof Map<?, ?> m) o = m.get(p);
            else if (o instanceof List<?> l && p.equals("0") && !l.isEmpty()) o = l.get(0);
            else return null;
        }
        return o;
    }

    private static String bucketHp(int hp) { return hp >= 11 ? "fuming" : hp >= 10 ? "hpb" : hp > 0 ? "some" : "none"; }

    static String keyOf(Auction a) {
        Map<String, Object> root = Nbt.parse(a.bytes());
        Object ea = dig(root, "i", "0", "tag", "ExtraAttributes");
        if (!(ea instanceof Map<?, ?> m)) return "NAME:" + a.name();
        Object idObj = m.get("id");
        if (!(idObj instanceof String id)) return "NAME:" + a.name();

        StringBuilder k = new StringBuilder(id);
        if (id.equals("PET")) {
            String info = m.get("petInfo") instanceof String s ? s : "";
            try {
                JsonObject pi = JsonParser.parseString(info).getAsJsonObject();
                k.append(':').append(pi.has("type") ? pi.get("type").getAsString() : "?")
                 .append(':').append(pi.has("tier") ? pi.get("tier").getAsString() : "?")
                 .append(':').append(pi.has("heldItem") && !pi.get("heldItem").isJsonNull() ? pi.get("heldItem").getAsString() : "-")
                 .append(':').append(pi.has("candyUsed") && pi.get("candyUsed").getAsInt() > 0 ? "candy" : "nocandy");
            } catch (Exception e) { k.append(":?"); }
            Matcher lv = LVL.matcher(a.name());
            k.append(":lvl").append(lv.find() ? lv.group(1) : "?");
            return k.toString();
        }
        if (m.get("enchantments") instanceof Map<?, ?> en) {
            if (id.equals("ENCHANTED_BOOK") || en.size() <= 1 && id.startsWith("ENCHANTED_BOOK")) {
                new TreeMap<>(en).forEach((n, v) -> k.append(':').append(n).append('=').append(v));
                return k.toString();
            }
            for (Map.Entry<?, ?> e : new TreeMap<>(en).entrySet())
                if (String.valueOf(e.getKey()).startsWith("ultimate_")) k.append(":ult_").append(e.getKey()).append('=').append(e.getValue());
        }
        if (m.get("upgrade_level") instanceof Number n) k.append(":star").append(n.intValue());
        else if (m.get("dungeon_item_level") instanceof Number n) k.append(":star").append(n.intValue());
        if (m.get("rarity_upgrades") instanceof Number n && n.intValue() > 0) k.append(":recomb");
        if (m.get("hot_potato_count") instanceof Number n) k.append(':').append(bucketHp(n.intValue()));
        if (m.get("art_of_war_count") instanceof Number n && n.intValue() > 0) k.append(":aow");
        if (m.get("wood_singularity_count") instanceof Number n && n.intValue() > 0) k.append(":wood");
        return k.toString();
    }

    static void analyze(Data d) {
        Config c = Config.I;
        Set<String> before = seen;
        seen = d.uuids;
        if (before == null) return; // premier cycle: on mémorise seulement

        List<Alert> found = new ArrayList<>();
        outer:
        for (Map.Entry<String, PriorityQueue<Auction>> e : d.cheapest.entrySet()) {
            String name = e.getKey();
            if (d.counts.getOrDefault(name, 0) < MIN_LISTINGS) continue;
            for (String s : SKIP) if (name.contains(s)) continue outer;

            List<Auction> list = new ArrayList<>(e.getValue());
            list.sort(Comparator.comparingLong(Auction::price));
            Map<String, String> keys = new HashMap<>();

            for (Auction a : list) {
                if (before.contains(a.uuid())) continue; // seulement les NOUVELLES annonces
                String k = keys.computeIfAbsent(a.uuid(), u -> keyOf(a));
                long ref = -1; int same = 0;
                for (Auction o : list) {
                    if (o == a) continue;
                    if (!keys.computeIfAbsent(o.uuid(), u -> keyOf(o)).equals(k)) continue;
                    if (ref < 0) ref = o.price(); // la liste est triée: la première est la moins chère
                    same++;
                }
                if (same < MIN_SAME) continue;
                if (a.price() > ref * (1 - c.snipeMinDiscount / 100.0)) continue;
                long profit = (long) (ref * (1 - AH_FEE)) - a.price();
                if (profit < c.snipeMinProfit) continue;
                if (c.snipeMaxPrice > 0 && a.price() > c.snipeMaxPrice) continue;
                if (c.snipeMaxAge > 0 && a.start() > 0 && (System.currentTimeMillis() - a.start()) / 1000.0 > c.snipeMaxAge) continue;
                found.add(new Alert(a.uuid(), a.name(), a.price(), ref, profit, a.start()));
            }
        }
        if (found.isEmpty()) return;

        found.sort(Comparator.comparingLong(Alert::profit).reversed());
        List<Alert> top = found.size() > 5 ? found.subList(0, 5) : found;
        recent.addAll(0, top);
        while (recent.size() > 5) recent.remove(recent.size() - 1);

        int i = 1;
        for (Alert a : top) {
            String msg = String.format("§c§l[SNIPE] §f%s §7| §a%s §7(comparables: §e%s§7) §7| §2+%s §7| %s §7| §e§l[CLIQUE] §b/snipe %d",
                a.name(), BazaarFlipsMod.fmt(a.price()), BazaarFlipsMod.fmt(a.next()), BazaarFlipsMod.fmt(a.profit()), ageLabel(a.start()), i++);
            BazaarFlipsMod.sayClickable(msg, "/viewauction " + a.uuid());
        }
    }

    /** Âge de l'annonce au moment de l'alerte (inclut le retard de l'API). */
    static String ageLabel(long start) {
        if (start <= 0) return "§7âge ?";
        long sec = Math.max(0, (System.currentTimeMillis() - start) / 1000);
        String color = sec <= 45 ? "§a" : sec <= 90 ? "§e" : "§c";
        return color + (sec >= 120 ? (sec / 60) + " min" : sec + "s");
    }

    /** /snipe N: ouvre l'écran d'achat de la Nième alerte (/viewauction). Tu confirmes l'achat toi-même. */
    static void open(int n) {
        if (n < 1 || n > recent.size()) { BazaarFlipsMod.say("§eAucune alerte #" + n); return; }
        runCommand("viewauction " + recent.get(n - 1).uuid());
    }

    static void runCommand(String cmd) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            try {
                Object conn = mc.player.getClass().getField("connection").get(mc.player);
                conn.getClass().getMethod("sendCommand", String.class).invoke(conn, cmd);
            } catch (Throwable t) {
                BazaarFlipsMod.say("§eTape cette commande: §f/" + cmd);
            }
        });
    }
}
