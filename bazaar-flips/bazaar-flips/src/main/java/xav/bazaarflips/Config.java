package xav.bazaarflips;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Options + stats de profit, sauvegardés dans config/bazaarflips.json */
public class Config {
    // ---- Options ----
    public boolean trackProfit = true;
    public boolean chatProfit = true;
    public boolean showMargin = true;
    public boolean showVolume = true;
    public double minHourlyVolume = 200;
    public int top = 10;
    public double taxPct = 1.25;
    public String mode = "NORMAL"; // NORMAL, NPC (NPC -> Bazaar), REVERSE (Bazaar -> NPC), FORGE
    public boolean sniperOn = false;
    public double snipeMinProfit = 500_000;
    public double snipeMinDiscount = 15;
    public double snipeMaxPrice = 0; // 0 = illimité
    public double snipeMaxAge = 0;   // secondes, 0 = illimité
    public double maxCost = 0; // prix max par item/craft (0 = illimité)
    public int forgeMaxHours = 24; // durée max d'un craft Forge (0 = illimité)

    // ---- Stats ----
    public double totalProfit = 0;
    public long trackedTicks = 0;
    public Map<String, double[]> holdings = new HashMap<>(); // item -> {quantité, coût total}

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("bazaarflips.json");
    public static Config I = load();

    static Config load() {
        try {
            if (Files.exists(FILE)) {
                Config c = GSON.fromJson(Files.readString(FILE), Config.class);
                if (c != null) { if (c.holdings == null) c.holdings = new HashMap<>(); return c; }
            }
        } catch (Exception ignored) {}
        return new Config();
    }

    public static void save() {
        try { Files.writeString(FILE, GSON.toJson(I)); } catch (Exception ignored) {}
    }

    public void resetStats() {
        totalProfit = 0; trackedTicks = 0; holdings.clear();
        save();
    }

    public double tax() { return taxPct / 100.0; }

    public static String modeLabel(String m) {
        return switch (m) { case "NPC" -> "NPC → Bazaar"; case "REVERSE" -> "Bazaar → NPC"; case "FORGE" -> "Forge"; case "CRAFT" -> "Craft Bazaar"; default -> "Normal"; };
    }
    public static String nextMode(String m) {
        return switch (m) { case "NORMAL" -> "NPC"; case "NPC" -> "REVERSE"; case "REVERSE" -> "FORGE"; case "FORGE" -> "CRAFT"; default -> "NORMAL"; };
    }
}
