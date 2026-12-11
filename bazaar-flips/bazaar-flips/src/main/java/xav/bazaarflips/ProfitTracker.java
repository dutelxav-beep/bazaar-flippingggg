package xav.bazaarflips;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Lit les messages [Bazaar] du chat pour calculer le profit réalisé (coût moyen par item). */
public class ProfitTracker {
    // Ordres réclamés
    private static final Pattern CLAIM_SELL = Pattern.compile("\\[Bazaar\\] Claimed ([\\d,.]+) coins from selling ([\\d,]+)x (.+) at ([\\d,.]+) each!");
    private static final Pattern CLAIM_BUY  = Pattern.compile("\\[Bazaar\\] Claimed ([\\d,]+)x (.+) worth ([\\d,.]+) coins bought for ([\\d,.]+) each!");
    // Instant buy / sell
    private static final Pattern INSTA_BUY  = Pattern.compile("\\[Bazaar\\] Bought ([\\d,]+)x (.+) for ([\\d,.]+) coins!");
    private static final Pattern INSTA_SELL = Pattern.compile("\\[Bazaar\\] Sold ([\\d,]+)x (.+) for ([\\d,.]+) coins!");

    static double num(String s) { return Double.parseDouble(s.replace(",", "")); }

    public static void onMessage(String msg) {
        Config c = Config.I;
        if (!c.trackProfit || !msg.startsWith("[Bazaar]")) return;
        Matcher m;
        try {
            if ((m = CLAIM_BUY.matcher(msg)).find())       buy(m.group(2), num(m.group(1)), num(m.group(3)));
            else if ((m = INSTA_BUY.matcher(msg)).find())  buy(m.group(2), num(m.group(1)), num(m.group(3)));
            else if ((m = CLAIM_SELL.matcher(msg)).find()) sell(m.group(3), num(m.group(2)), num(m.group(1)));
            else if ((m = INSTA_SELL.matcher(msg)).find()) sell(m.group(2), num(m.group(1)), num(m.group(3)));
        } catch (NumberFormatException ignored) {}
    }

    static void buy(String item, double qty, double totalCost) {
        double[] h = Config.I.holdings.computeIfAbsent(item, k -> new double[2]);
        h[0] += qty; h[1] += totalCost;
        Config.save();
    }

    static void sell(String item, double qty, double proceeds) {
        double[] h = Config.I.holdings.get(item);
        if (h == null || h[0] <= 0) return; // coût inconnu (acheté avant le suivi) -> ignoré
        double known = Math.min(qty, h[0]);
        double avg = h[1] / h[0];
        double profit = proceeds * (known / qty) - known * avg;
        h[0] -= known; h[1] -= known * avg;
        if (h[0] <= 0.0001) Config.I.holdings.remove(item);
        Config.I.totalProfit += profit;
        Config.save();
        if (Config.I.chatProfit)
            BazaarFlipsMod.say(String.format("%s%s §7(%s) §8| §7Total: §a%s",
                profit >= 0 ? "§a+" : "§c", BazaarFlipsMod.fmt(profit), item, BazaarFlipsMod.fmt(Config.I.totalProfit)));
    }

    public static String time() {
        long s = Config.I.trackedTicks / 20;
        return String.format("%dh %02dm %02ds", s / 3600, (s % 3600) / 60, s % 60);
    }

    public static double perHour() {
        double hours = Config.I.trackedTicks / 20.0 / 3600.0;
        return hours < 0.001 ? 0 : Config.I.totalProfit / hours;
    }
}
