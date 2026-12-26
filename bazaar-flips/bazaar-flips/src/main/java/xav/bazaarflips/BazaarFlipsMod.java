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
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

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

    record Flip(String name, double buyOrder, double sellOrder, double profit, double marginPct, double hourlyVol, double score, double hours) {}

    private static List<Flip> cache = List.of();
    private static String cacheMode = "";
    private static long cacheTime = 0;
    private static Map<String, Double> npcSellCache = null; // prix de vente aux NPC (API Hypixel)
    private static boolean openMenu = false;
    private static boolean openSnipe = false;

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

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            var root = ClientCommands.literal("snipe")
                .executes(ctx -> { Sniper.toggle(); return 1; })
                .then(ClientCommands.literal("menu").executes(ctx -> { openSnipe = true; return 1; }));
            for (int i = 1; i <= 5; i++) {
                final int n = i;
                root = root.then(ClientCommands.literal(String.valueOf(n)).executes(ctx -> { Sniper.open(n); return 1; }));
            }
            dispatcher.register(root);
        });
        Sniper.start();

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (openSnipe) { openSnipe = false; mc.setScreenAndShow(new SnipeScreen()); }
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
        double maxCost = Config.I.maxCost;
        if (maxCost > 0) out.removeIf(f -> f.buyOrder() > maxCost);
        out.sort(Comparator.comparingDouble(Flip::score).reversed());
        int top = Config.I.top;
        cache = out.size() > top ? new ArrayList<>(out.subList(0, top)) : out;
        cacheMode = mode;
        cacheTime = System.currentTimeMillis();
        return cache;
    }

    static List<Flip> compute(String mode, JsonObject products, Map<String, Double> npcSell) {
        Config c = Config.I;
        if (mode.equals("FORGE")) return computeForge(products);
        if (mode.equals("CRAFT")) return computeCraft(products);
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
            out.add(new Flip(pretty(id), cost, sellShown, profit, profit / cost * 100, hourly, score, 0));
        }
        return out;
    }


    // ---------- Forge ----------

    record ForgeRecipe(String id, String name, double count, int duration, Map<String, Double> inputs) {}
    private static List<ForgeRecipe> forgeRecipes = null;

    /** Recettes de la Forge (données NotEnoughUpdates-REPO, licence MIT), dans forge_recipes.json. */
    static List<ForgeRecipe> forgeRecipes() {
        if (forgeRecipes != null) return forgeRecipes;
        List<ForgeRecipe> out = new ArrayList<>();
        try (var in = BazaarFlipsMod.class.getResourceAsStream("/forge_recipes.json")) {
            for (JsonElement el : JsonParser.parseString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonArray()) {
                JsonObject o = el.getAsJsonObject();
                Map<String, Double> inputs = new HashMap<>();
                for (Map.Entry<String, JsonElement> i : o.getAsJsonObject("inputs").entrySet()) inputs.put(i.getKey(), i.getValue().getAsDouble());
                out.add(new ForgeRecipe(o.get("id").getAsString(), o.get("name").getAsString(),
                    o.get("count").getAsDouble(), o.get("duration").getAsInt(), inputs));
            }
        } catch (Exception ignored) {}
        return forgeRecipes = out;
    }

    /** Matériaux achetés en buy order sur le Bazaar, résultat vendu en sell order. Seulement les recettes 100% Bazaar. */
    static List<Flip> computeForge(JsonObject products) {
        Config c = Config.I;
        List<Flip> out = new ArrayList<>();
        for (ForgeRecipe r : forgeRecipes()) {
            double hours = r.duration() / 3600.0;
            if (c.forgeMaxHours > 0 && hours > c.forgeMaxHours) continue;

            JsonObject outProd = products.has(r.id()) ? products.getAsJsonObject(r.id()) : null;
            if (outProd == null) continue; // résultat vendu à l'Hôtel des ventes: pas géré
            JsonObject oq = outProd.getAsJsonObject("quick_status");
            if (Math.min(oq.get("buyMovingWeek").getAsDouble(), oq.get("sellMovingWeek").getAsDouble()) < 500) continue;

            double cost = 0;
            boolean ok = true;
            for (Map.Entry<String, Double> in : r.inputs().entrySet()) {
                if (in.getKey().equals("SKYBLOCK_COIN")) { cost += in.getValue(); continue; }
                JsonObject p = products.has(in.getKey()) ? products.getAsJsonObject(in.getKey()) : null;
                if (p == null) { ok = false; break; } // matériau pas sur le Bazaar
                cost += in.getValue() * (p.getAsJsonObject("quick_status").get("sellPrice").getAsDouble() + 0.1);
            }
            if (!ok || cost <= 0) continue;

            double unit = oq.get("buyPrice").getAsDouble() - 0.1;
            double revenue = unit * r.count() * (1 - c.tax());
            double profit = revenue - cost;
            if (profit <= 0) continue;

            out.add(new Flip(r.name(), cost, unit * r.count(), profit, profit / cost * 100, 0, profit / hours, hours));
        }
        return out;
    }


    // ---------- Craft Bazaar (acheter les matériaux, crafter, revendre) ----------

    record CraftRecipe(String id, String name, double count, Map<String, Double> inputs) {}
    private static List<CraftRecipe> craftRecipes = null;
    static final double MIN_CRAFTS_PER_HOUR = 2;
    static final double MAX_SANE_MARGIN = 300; // au-delà: prix probablement faussés

    /** Recettes de craft (données NotEnoughUpdates-REPO, licence MIT), dans craft_recipes.json. */
    static List<CraftRecipe> craftRecipes() {
        if (craftRecipes != null) return craftRecipes;
        List<CraftRecipe> out = new ArrayList<>();
        try (var in = BazaarFlipsMod.class.getResourceAsStream("/craft_recipes.json")) {
            for (JsonElement el : JsonParser.parseString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonArray()) {
                JsonObject o = el.getAsJsonObject();
                Map<String, Double> inputs = new HashMap<>();
                for (Map.Entry<String, JsonElement> i : o.getAsJsonObject("inputs").entrySet()) inputs.put(i.getKey(), i.getValue().getAsDouble());
                out.add(new CraftRecipe(o.get("id").getAsString(), o.get("name").getAsString(), o.get("count").getAsDouble(), inputs));
            }
        } catch (Exception ignored) {}
        return craftRecipes = out;
    }

    /** Matériaux en buy order, résultat en sell order. Le score = profit par craft × crafts/heure réalistes
     *  (limités par le volume des matériaux ET du résultat). */
    static List<Flip> computeCraft(JsonObject products) {
        Config c = Config.I;
        List<Flip> out = new ArrayList<>();
        for (CraftRecipe r : craftRecipes()) {
            if (!products.has(r.id())) continue;
            JsonObject oq = products.getAsJsonObject(r.id()).getAsJsonObject("quick_status");
            double perHour = oq.get("buyMovingWeek").getAsDouble() / 168.0 / r.count(); // ventes qui remplissent ton sell order

            double cost = 0;
            boolean ok = true;
            for (Map.Entry<String, Double> in : r.inputs().entrySet()) {
                if (!products.has(in.getKey())) { ok = false; break; } // matériau pas sur le Bazaar
                JsonObject q = products.getAsJsonObject(in.getKey()).getAsJsonObject("quick_status");
                cost += in.getValue() * (q.get("sellPrice").getAsDouble() + 0.1);
                perHour = Math.min(perHour, q.get("sellMovingWeek").getAsDouble() / 168.0 / in.getValue()); // offres qui remplissent ton buy order
            }
            if (!ok || cost <= 0 || perHour < MIN_CRAFTS_PER_HOUR) continue;

            double unit = oq.get("buyPrice").getAsDouble() - 0.1;
            double revenue = unit * r.count() * (1 - c.tax());
            double profit = revenue - cost;
            double margin = profit / cost * 100;
            if (profit <= 0 || margin > MAX_SANE_MARGIN) continue;

            out.add(new Flip(r.name(), cost, unit * r.count(), profit, margin, perHour, profit * perHour, 0));
        }
        return out;
    }

    // ---------- Affichage ----------

    static void show(List<Flip> flips) {
        Config c = Config.I;
        if (flips.isEmpty()) {
            say("§eAucun flip trouvé en mode " + Config.modeLabel(cacheMode)
                + (cacheMode.equals("NPC") ? ". Ajoute des items dans config/bazaarflips-npc.json ou baisse le volume min."
                : cacheMode.equals("FORGE") ? ". Augmente la durée max Forge dans /flips menu." : ". Baisse le volume min dans /flips menu."));
            return;
        }
        if (cacheMode.equals("FORGE")) {
            say("§6§l=== Top " + flips.size() + " flips : Forge ===");
            int n = 1;
            for (Flip f : flips) {
                StringBuilder sb = new StringBuilder(String.format("§e%d. §f%s §7| §aCoût %s §7→ §cVente %s §7| §2+%s",
                    n++, f.name(), fmt(f.buyOrder()), fmt(f.sellOrder()), fmt(f.profit())));
                if (c.showMargin) sb.append(String.format(" §7(%.1f%%)", f.marginPct()));
                sb.append(String.format(" §7| §b%s §7| §a%s/h", durationLabel(f.hours()), fmt(f.score())));
                say(sb.toString());
            }
            return;
        }
        if (cacheMode.equals("CRAFT")) {
            say("§6§l=== Top " + flips.size() + " flips : Craft Bazaar ===");
            int n = 1;
            for (Flip f : flips) {
                StringBuilder sb = new StringBuilder(String.format("§e%d. §f%s §7| §aCoût %s §7→ §cVente %s §7| §2+%s",
                    n++, f.name(), fmt(f.buyOrder()), fmt(f.sellOrder()), fmt(f.profit())));
                if (c.showMargin) sb.append(String.format(" §7(%.1f%%)", f.marginPct()));
                if (c.showVolume) sb.append(" §7| ").append(fmt(f.hourlyVol())).append(" crafts/h");
                sb.append(" §7| §a").append(fmt(f.score())).append("/h");
                say(sb.toString());
            }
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

    static String durationLabel(double hours) {
        if (hours >= 48) return String.format("%.1fj", hours / 24);
        if (hours >= 1) return String.format("%.1fh", hours);
        return String.format("%.0fmin", hours * 60);
    }

    static void say(String msg) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> { if (mc.player != null) chat(mc, Component.literal(msg)); });
    }

    /** Message cliquable: un clic exécute la commande (ex: /viewauction <uuid>). Si l'API des clics a changé, affiche le message normal. */
    static void sayClickable(String msg, String command) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.player == null) return;
            Component out = Component.literal(msg);
            try {
                Class<?> evClass = Class.forName("net.minecraft.network.chat.ClickEvent");
                Class<?> runCmd = Class.forName("net.minecraft.network.chat.ClickEvent$RunCommand");
                Object ev = runCmd.getConstructor(String.class).newInstance(command);
                Object style = Style.class.getMethod("withClickEvent", evClass).invoke(Style.EMPTY, ev);
                MutableComponent mc2 = Component.literal(msg);
                out = mc2.withStyle((Style) style);
            } catch (Throwable ignored) {}
            chat(mc, out);
        });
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
