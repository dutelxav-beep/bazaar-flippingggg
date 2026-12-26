package xav.bazaarflips;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public class SnipeScreen extends Screen {
    private static final double[] PROFITS = {100_000, 250_000, 500_000, 1_000_000, 5_000_000};
    private static final double[] DISCOUNTS = {10, 15, 20, 30, 40};
    private static final double[] AGES = {0, 30, 60, 120, 300};
    private static final double[] MAXES = {0, 1_000_000, 10_000_000, 100_000_000, 1_000_000_000};

    public SnipeScreen() { super(Component.literal("Auction Sniper")); }

    private static String onOff(boolean b) { return b ? "§aON" : "§cOFF"; }
    private static String age(double v) { return v <= 0 ? "illimité" : (int) v + "s"; }
    private static String max(double v) { return v <= 0 ? "illimité" : BazaarFlipsMod.fmt(v); }

    private static double next(double[] arr, double cur) {
        for (int i = 0; i < arr.length; i++) if (Math.abs(arr[i] - cur) < 1e-9) return arr[(i + 1) % arr.length];
        return arr[0];
    }

    private Button add(int x, int y, int w, Component label, Button.OnPress press) {
        Button b = Button.builder(label, press).bounds(x, y, w, 20).build();
        addRenderableWidget(b);
        return b;
    }

    @Override
    protected void init() {
        Config c = Config.I;
        int w = 200, x = width / 2 - 100, y0 = Math.max(10, height / 2 - 70), step = 24;

        add(x, y0, w, Component.literal("§6§lAuction Sniper"), b -> {}).active = false;
        add(x, y0 + step, w, Component.literal("Sniper: " + onOff(c.sniperOn)), b -> {
            Sniper.setOn(!c.sniperOn); b.setMessage(Component.literal("Sniper: " + onOff(c.sniperOn)));
        });
        add(x, y0 + step * 2, w, Component.literal("Profit min: §e" + BazaarFlipsMod.fmt(c.snipeMinProfit)), b -> {
            c.snipeMinProfit = next(PROFITS, c.snipeMinProfit); b.setMessage(Component.literal("Profit min: §e" + BazaarFlipsMod.fmt(c.snipeMinProfit)));
        });
        add(x, y0 + step * 3, w, Component.literal("Remise min: §e" + (int) c.snipeMinDiscount + "%"), b -> {
            c.snipeMinDiscount = next(DISCOUNTS, c.snipeMinDiscount); b.setMessage(Component.literal("Remise min: §e" + (int) c.snipeMinDiscount + "%"));
        });
        add(x, y0 + step * 4, w, Component.literal("Prix max: §e" + max(c.snipeMaxPrice)), b -> {
            c.snipeMaxPrice = next(MAXES, c.snipeMaxPrice); b.setMessage(Component.literal("Prix max: §e" + max(c.snipeMaxPrice)));
        });
        add(x, y0 + step * 5, w, Component.literal("Âge max annonce: §e" + age(c.snipeMaxAge)), b -> {
            c.snipeMaxAge = next(AGES, c.snipeMaxAge); b.setMessage(Component.literal("Âge max annonce: §e" + age(c.snipeMaxAge)));
        });
        add(x, y0 + step * 6 + 6, w, Component.literal("Fermer"), b -> onClose());
    }

    @Override
    public void onClose() { Config.save(); super.onClose(); }
}
