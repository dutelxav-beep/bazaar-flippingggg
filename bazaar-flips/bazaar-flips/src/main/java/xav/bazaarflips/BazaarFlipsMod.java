package xav.bazaarflips;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

public class BazaarFlipsMod implements ClientModInitializer {

    static final double MIN_BUY_PRICE = 1000;      // mode Normal seulement
    static final double NPC_DAILY_LIMIT = 640;     // limite d'achat NPC par jour (mode NPC → Bazaar)
    static final long CACHE_MS = 20_000;
    private static final String BAZAAR_URL = "https://api.hypixel.net/v2/skyblock/bazaar";
    private static final String ITEMS_URL = "https://api.hypixel.net/v2/resources/skyblock/items";
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    record Flip(String name, double buyOrder, double sellOrder, double profit, double marginPct, double hourlyVol, double score) {}

    private static List<Flip> cache = List.of();
    private static String cacheMode = "";
    private static long cacheTime = 0;
    private static Map<String, Double> npcSellCache = null; // prix de vente aux NPC (API Hypixel)
    private static boolean openMenu = false;

    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(ClientCommands.literal("flips")
                .executes(ctx -> { runFlips(); return 1; })
                .then(ClientCommands.literal("menu").executes(ctx -> { openMenu = true; return 1; }))
                .then(ClientCommands.literal("profit").executes(ctx -> {
                    say("§6Profit: §a" + fmt(Config.I.totalProfit) + " §7| Temps: §b" + ProfitTracker.time()
                        + " §7| Par heure: §a" + fmt(ProfitTracker.perHour()));
                    return 1;
                }))));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (openMenu) { openMenu = false; mc.setScreenAndShow(new FlipsScreen()); }
            if (Config.I.trackProfit && mc.player != null) {
                Config.I.trackedTicks++;
                if (Config.I.trackedTicks % 1200 == 0) Config.save();
            }
        });

        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) ProfitTracker.onMessage(message.getString());
        });
    }

    static void runFlips() {
        say("§7Chargement des flips (" + Config.modeLabel(Config.I.mode) + ")...");
        fetchFlips().thenAccept(BazaarFlipsMod::show)
            .exceptionally(e -> { say("§cErreur API: " + e.getMessage()); return null; });
    }

    // ---------- Données ----------

    static CompletableFuture<JsonObject> fetchBazaar() {
        HttpRequest req = HttpRequest.newBuilder(URI.create(BAZAAR_URL)).header("User-Agent", "BazaarFlips/1.0").build();
        return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString())
            .thenApply(r -> JsonParser.parseString(r.body()).getAsJsonObject().getAsJsonObject("products"));
    }

    static CompletableFuture<Map<String, Double>> fetchNpcSell() {
        if (npcSellCache != null) return CompletableFuture.completedFuture(npcSellCache);
        HttpRequest req = HttpRequest.newBuilder(URI.create(ITEMS_URL)).header("User-Agent", "BazaarFlips/1.0").build();
        return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString()).thenApply(r -> {
            Map<String, Double> m = new HashMap<>();
            for (JsonElement el : JsonParser.parseString(r.body()).getAsJsonObject().getAsJsonArray("items")) {
                JsonObject o = el.getAsJsonObject();
                if (o.has("npc_sell_price") && o.has("id")) m.put(o.get("id").getAsString(), o.get("npc_sell_price").getAsDouble());
            }
            npcSellCache = m;
            return m;
        });
    }

    /** Prix d'achat chez les NPC (config/bazaarflips-npc.json, modifiable). Clé = ID du produit Bazaar. */
    static Map<String, Double> npcBuyPrices() {
        Path f = FabricLoader.getInstance().getConfigDir().resolve("bazaarflips-npc.json");
        try {
            if (!Files.exists(f)) {
                Map<String, Double> def = new java.util.LinkedHashMap<>();
                def.put("SAND", 3.0);   // vérifie les prix en jeu avant de flipper
                def.put("FLINT", 6.0);
                Files.writeString(f, GSON.toJson(def));
            }
            Map<String, Double> m = GSON.fromJson(Files.readString(f), new TypeToken<Map<String, Double>>() {}.getType());
            return m == null ? Map.of() : m;
        } catch (Exception e) { return Map.of(); }
    }

    static CompletableFuture<List<Flip>> fetchFlips() {
        String mode = Config.I.mode;
        if (System.currentTimeMillis() - cacheTime < CACHE_MS && mode.equals(cacheMode) && !cache.isEmpty())
            return CompletableFuture.completedFuture(cache);

        return fetchBazaar().thenCompose(products -> {
            if (mode.equals("REVERSE")) return fetchNpcSell().thenApply(npc -> finish(mode, compute(mode, products, npc)));
            return CompletableFuture.completedFuture(finish(mode, compute(mode, products, null)));
        });
    }

    static List<Flip> finish(String mode, List<Flip> out) {
        out.sort(Comparator.comparingDouble(Flip::score).reversed());
        int top = Config.I.top;
        cache = out.size() > top ? new ArrayList<>(out.subList(0, top)) : out;
        cacheMode = mode;
        cacheTime = System.currentTimeMillis();
        return cache;
    }

    static List<Flip> compute(String mode, JsonObject products, Map<String, Double> npcSell) {
        Config c = Config.I;
        Map<String, Double> npcBuy = mode.equals("NPC") ? npcBuyPrices() : Map.of();
        List<Flip> out = new ArrayList<>();

        for (Map.Entry<String, JsonElement> e : products.entrySet()) {
            String id = e.getKey();
            JsonObject q = e.getValue().getAsJsonObject().getAsJsonObject("quick_status");
            double instaBuy = q.get("buyPrice").getAsDouble();
            double instaSell = q.get("sellPrice").getAsDouble();
            double weekly = Math.min(q.get("buyMovingWeek").getAsDouble(), q.get("sellMovingWeek").getAsDouble());
            double hourly = weekly / 168.0;
            if (hourly < c.minHourlyVolume) continue;

            double cost, revenue, score;
            switch (mode) {
                case "NPC" -> { // achat NPC (prix fixe) → vente en sell order sur le Bazaar
                    Double npcPrice = npcBuy.get(id);
                    if (npcPrice == null) continue;
                    cost = npcPrice;
                    revenue = (instaBuy - 0.1) * (1 - c.tax());
                    score = (revenue - cost) * Math.min(hourly, NPC_DAILY_LIMIT / 24.0);
                }
                case "REVERSE" -> { // buy order Bazaar → vente à un NPC (sans taxe)
                    Double npcPrice = npcSell.get(id);
                    if (npcPrice == null) continue;
                    cost = instaSell + 0.1;
                    revenue = npcPrice;
                    score = (revenue - cost) * hourly;
                }
                default -> { // Normal: buy order → sell order
                    cost = instaSell + 0.1;
                    revenue = (instaBuy - 0.1) * (1 - c.tax());
                    if (cost < MIN_BUY_PRICE) continue;
                    score = (revenue - cost) * hourly;
                }
            }
            double profit = revenue - cost;
            if (profit <= 0 || cost <= 0) continue;
            double sellShown = mode.equals("REVERSE") ? revenue : (mode.equals("NPC") ? instaBuy - 0.1 : instaBuy - 0.1);
            out.add(new Flip(pretty(id), cost, sellShown, profit, profit / cost * 100, hourly, score));
        }
        return out;
    }

    // ---------- Affichage ----------

    static void show(List<Flip> flips) {
        Config c = Config.I;
        if (flips.isEmpty()) {
            say("§eAucun flip trouvé en mode " + Config.modeLabel(cacheMode)
                + (cacheMode.equals("NPC") ? ". Ajoute des items dans config/bazaarflips-npc.json ou baisse le volume min." : ". Baisse le volume min dans /flips menu."));
            return;
        }
        String buyLbl = cacheMode.equals("NPC") ? "NPC" : "Buy";
        String sellLbl = cacheMode.equals("REVERSE") ? "NPC" : "Sell";
        say("§6§l=== Top " + flips.size() + " flips : " + Config.modeLabel(cacheMode) + " ===");
        int i = 1;
        for (Flip f : flips) {
            StringBuilder sb = new StringBuilder(String.format("§e%d. §f%s §7| §a%s %s §7→ §c%s %s §7| §2+%s",
                i++, f.name(), buyLbl, fmt(f.buyOrder()), sellLbl, fmt(f.sellOrder()), fmt(f.profit())));
            if (c.showMargin) sb.append(String.format(" §7(%.1f%%)", f.marginPct()));
            if (c.showVolume) sb.append(" §7| ").append(fmt(f.hourlyVol())).append("/h");
            say(sb.toString());
        }
    }

    static void say(String msg) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> { if (mc.player != null) chat(mc, Component.literal(msg)); });
    }

    /** Envoie un message dans le chat local. Par réflexion: les noms de méthodes changent souvent d'une version à l'autre. */
    static void chat(Minecraft mc, Component c) {
        try {
            Object player = mc.player;
            player.getClass().getMethod("sendSystemMessage", Component.class).invoke(player, c);
            return;
        } catch (Throwable ignored) {}
        try {
            Object gui = Minecraft.class.getField("gui").get(mc);
            Object chat = gui.getClass().getMethod("getChat").invoke(gui);
            for (String n : new String[]{"addClientSystemMessage", "addMessage"}) {
                try { chat.getClass().getMethod(n, Component.class).invoke(chat, c); return; }
                catch (NoSuchMethodException ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    static String fmt(double v) {
        double a = Math.abs(v);
        if (a >= 1_000_000) return String.format("%.2fM", v / 1_000_000);
        if (a >= 1_000) return String.format("%.1fk", v / 1_000);
        return String.format("%.1f", v);
    }

    static String pretty(String id) {
        StringBuilder sb = new StringBuilder();
        for (String w : id.toLowerCase().split("_")) {
            if (w.isEmpty()) continue;
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1)).append(' ');
        }
        return sb.toString().trim();
    }
}
