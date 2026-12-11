package xav.bazaarflips;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public class FlipsScreen extends Screen {
    private static final double[] VOLS = {50, 100, 200, 500, 1000};
    private static final int[] TOPS = {5, 10, 15, 20};
    private static final double[] TAXES = {1.25, 1.125, 1.0};

    private Button profitBtn, timeBtn, rateBtn;

    public FlipsScreen() { super(Component.literal("Bazaar Flips")); }

    private static String onOff(boolean b) { return b ? "§aON" : "§cOFF"; }

    private Button add(int x, int y, int w, Component label, Button.OnPress press) {
        Button b = Button.builder(label, press).bounds(x, y, w, 20).build();
        addRenderableWidget(b);
        return b;
    }

    @Override
    protected void init() {
        Config c = Config.I;
        int w = 150, left = width / 2 - 155, right = width / 2 + 5;
        int y0 = Math.max(10, height / 2 - 100), step = 24;

        // ---- Colonne gauche : options ----
        add(left, y0, w, Component.literal("§6§lOptions"), b -> {}).active = false;
        add(left, y0 + step, w, Component.literal("Suivi profit: " + onOff(c.trackProfit)), b -> {
            c.trackProfit = !c.trackProfit; b.setMessage(Component.literal("Suivi profit: " + onOff(c.trackProfit)));
        });
        add(left, y0 + step * 2, w, Component.literal("Profit dans chat: " + onOff(c.chatProfit)), b -> {
            c.chatProfit = !c.chatProfit; b.setMessage(Component.literal("Profit dans chat: " + onOff(c.chatProfit)));
        });
        add(left, y0 + step * 3, w, Component.literal("Afficher marge %: " + onOff(c.showMargin)), b -> {
            c.showMargin = !c.showMargin; b.setMessage(Component.literal("Afficher marge %: " + onOff(c.showMargin)));
        });
        add(left, y0 + step * 4, w, Component.literal("Afficher volume: " + onOff(c.showVolume)), b -> {
            c.showVolume = !c.showVolume; b.setMessage(Component.literal("Afficher volume: " + onOff(c.showVolume)));
        });
        add(left, y0 + step * 5, w, Component.literal("Volume min: §e" + (int) c.minHourlyVolume + "/h"), b -> {
            c.minHourlyVolume = next(VOLS, c.minHourlyVolume); b.setMessage(Component.literal("Volume min: §e" + (int) c.minHourlyVolume + "/h"));
        });
        add(left, y0 + step * 6, w, Component.literal("Nb de flips: §e" + c.top), b -> {
            int i = 0; for (int k = 0; k < TOPS.length; k++) if (TOPS[k] == c.top) i = k;
            c.top = TOPS[(i + 1) % TOPS.length]; b.setMessage(Component.literal("Nb de flips: §e" + c.top));
        });
        add(left, y0 + step * 7, w, Component.literal("Taxe: §e" + c.taxPct + "%"), b -> {
            c.taxPct = next(TAXES, c.taxPct); b.setMessage(Component.literal("Taxe: §e" + c.taxPct + "%"));
        });

        // ---- Colonne droite : stats ----
        add(right, y0, w, Component.literal("§6§lProfit"), b -> {}).active = false;
        profitBtn = add(right, y0 + step, w, Component.empty(), b -> {}); profitBtn.active = false;
        timeBtn   = add(right, y0 + step * 2, w, Component.empty(), b -> {}); timeBtn.active = false;
        rateBtn   = add(right, y0 + step * 3, w, Component.empty(), b -> {}); rateBtn.active = false;
        add(right, y0 + step * 4, w, Component.literal("§cReset les stats"), b -> { c.resetStats(); refresh(); });

        add(right, y0 + step * 5, w, Component.literal("Mode: §e" + Config.modeLabel(c.mode)), b -> {
            c.mode = Config.nextMode(c.mode); b.setMessage(Component.literal("Mode: §e" + Config.modeLabel(c.mode)));
        });

        add(width / 2 - 100, y0 + step * 8 + 6, 200, Component.literal("Fermer"), b -> onClose());
        refresh();
    }

    private static double next(double[] arr, double cur) {
        for (int i = 0; i < arr.length; i++) if (Math.abs(arr[i] - cur) < 1e-9) return arr[(i + 1) % arr.length];
        return arr[0];
    }

    private void refresh() {
        if (profitBtn == null) return;
        profitBtn.setMessage(Component.literal("Total: §a" + BazaarFlipsMod.fmt(Config.I.totalProfit)));
        timeBtn.setMessage(Component.literal("Temps: §b" + ProfitTracker.time()));
        rateBtn.setMessage(Component.literal("Par heure: §a" + BazaarFlipsMod.fmt(ProfitTracker.perHour())));
    }

    @Override
    public void tick() { refresh(); }

    @Override
    public void onClose() { Config.save(); super.onClose(); }
}
