package payalert;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.PlayerSkinDrawer;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.util.DefaultSkinHelper;
import net.minecraft.client.util.SkinTextures;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.RotationAxis;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class PayAlert implements ClientModInitializer {
    // Matches server messages like "Steve paid you $ 100M."
    static final Pattern PAID = Pattern.compile("^\\W*(\\.?\\w{2,20}) paid you \\$\\s?([\\d,]+(?:\\.\\d+)?)\\s?([KMBT]?)", Pattern.CASE_INSENSITIVE);
    static final double MIN = 100;

    record Alert(String name, double amount) {}
    final ArrayDeque<Alert> queue = new ArrayDeque<>();
    Alert current;
    int variant, last;
    int age;
    double total;

    @Override
    public void onInitializeClient() {
        ClientReceiveMessageEvents.GAME.register((msg, overlay) -> {
            if (!overlay) read(msg.getString().replaceAll("§.", ""));
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        HudRenderCallback.EVENT.register((ctx, counter) -> render(ctx, counter.getTickDelta(false)));
        // /payalert 100M  -> preview without real money
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
            ClientCommandManager.literal("payalert").then(
                ClientCommandManager.argument("amount", StringArgumentType.word()).executes(c -> {
                    String me = c.getSource().getPlayer().getName().getString();
                    read(me + " paid you $" + StringArgumentType.getString(c, "amount"));
                    return 1;
                }))));
    }

    void read(String text) {
        Matcher m = PAID.matcher(text);
        if (!m.find()) return;
        double v = Double.parseDouble(m.group(2).replace(",", ""));
        v *= switch (m.group(3).toUpperCase()) { case "K" -> 1e3; case "M" -> 1e6; case "B" -> 1e9; case "T" -> 1e12; default -> 1.0; };
        total += v;
        if (v >= MIN && queue.size() < 20) queue.add(new Alert(m.group(1), v));
    }

    // tier 0..7: $100, $10K, $1M, $10M, $100M, $1B, $2B, $5B
    static final double[] TIERS = {100, 1e4, 1e6, 1e7, 1e8, 1e9, 2e9, 5e9};
    static int tier(double v) { int i = 0; while (i < 7 && v >= TIERS[i + 1]) i++; return i; }
    static int duration(double v) { return new int[]{40, 50, 60, 70, 100, 130, 150, 200}[tier(v)]; }

    void tick(MinecraftClient mc) {
        if (mc.world == null || mc.isPaused()) return;
        if (current != null && ++age >= duration(current.amount)) current = null;
        if (current == null && !queue.isEmpty()) {
            current = queue.poll();
            age = 0;
            variant = last = (last + 1 + new java.util.Random().nextInt(3)) % 4; // never the same twice in a row
            var sound = tier(current.amount) >= 4 ? SoundEvents.UI_TOAST_CHALLENGE_COMPLETE : SoundEvents.ENTITY_PLAYER_LEVELUP;
            mc.getSoundManager().play(PositionedSoundInstance.master(sound, 1.0f));
        }
    }

    static String money(double v) {
        String[] s = {"", "K", "M", "B", "T"};
        int i = 0;
        while (v >= 1000 && i < 4) { v /= 1000; i++; }
        return "$" + (Math.round(v * 10) % 10 == 0 ? String.valueOf(Math.round(v)) : String.format(java.util.Locale.US, "%.1f", v)) + s[i];
    }

    static void text(DrawContext ctx, String s, int x, int y, float scale, int color) {
        MatrixStack m = ctx.getMatrices();
        m.push();
        m.translate(x, y, 0);
        m.scale(scale, scale, 1);
        ctx.drawCenteredTextWithShadow(MinecraftClient.getInstance().textRenderer, s, 0, 0, color);
        m.pop();
    }

    static void head(DrawContext ctx, String name, int x, int y, int size) {
        var net = MinecraftClient.getInstance().getNetworkHandler();
        PlayerListEntry e = net == null ? null : net.getPlayerListEntry(name);
        SkinTextures skin = e != null ? e.getSkinTextures() : DefaultSkinHelper.getSkinTextures(UUID.nameUUIDFromBytes(name.getBytes()));
        PlayerSkinDrawer.draw(ctx, skin, x - size / 2, y - size / 2, size);
    }

    static int hueShift(int argb, float by) {
        float[] hsb = java.awt.Color.RGBtoHSB(argb >> 16 & 255, argb >> 8 & 255, argb & 255, null);
        float sat = Math.max(hsb[1], 0.55f); // so gray cards change color too
        return 0xFF000000 | java.awt.Color.HSBtoRGB(hsb[0] + by, sat, hsb[2]);
    }

    static void gear(DrawContext ctx, int x, int y, int r, float angle, int color) {
        MatrixStack m = ctx.getMatrices();
        for (int i = 0; i < 16; i++) {
            m.push();
            m.translate(x, y, 0);
            m.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(i * 22.5f + angle));
            ctx.fill(r - 8, -r / 5, r, r / 5, color);
            ctx.fill(r / 4, -2, r - 8, 2, color);
            ctx.fill(r - 14, -r / 6, r - 8, r / 6, color);
            m.pop();
        }
    }

    void render(DrawContext ctx, float delta) {
        int w = ctx.getScaledWindowWidth(), h = ctx.getScaledWindowHeight();
        if (total > 0) text(ctx, "RECEIVED " + money(total), w - 55, 6, 1.2f, 0xFFFFDD33);
        Alert a = current;
        if (a == null) return;
        float t = age + delta, left = duration(a.amount) - t;
        float in = Math.min(1, t / 10f), out = Math.min(1, Math.max(0, left / 10f));
        float pop = (1 - (float) Math.pow(1 - in, 3)) * out;
        if (pop < 0.05f) return;

        int n = tier(a.amount);
        if (n < 4) { // side cards: each tier is bigger, brighter and has more sparks
            int[] border = {0xFFB0B0B0, 0xFF55FF55, 0xFF55DDFF, 0xFF3CFFB0};
            float k = 0.7f + n * 0.15f;
            int sparks = n * 8, rings = n / 2, col = border[n];
            if (n == 0) { // small payments: $100, $500, $1K, $5K
                int step = a.amount >= 5000 ? 3 : a.amount >= 1000 ? 2 : a.amount >= 500 ? 1 : 0;
                k = 0.6f + step * 0.06f;
                sparks = step * 3;
                rings = step == 3 ? 1 : 0;
                col = new int[]{0xFFB0B0B0, 0xFFE08A4A, 0xFFE8F4FF, 0xFFFFD83D}[step];
            }
            if (n == 1 && a.amount >= 1e5) { // $100K and $500K steps
                boolean half = a.amount >= 5e5;
                k = half ? 0.98f : 0.92f;
                sparks = half ? 20 : 14;
                rings = 1;
                col = half ? 0xFFFF5555 : 0xFFB070FF;
            }
            int cw = (int) (100 * k), ch = (int) (80 * k);
            int x = w - (int) ((cw + 10) * pop), y = h / 2 - ch / 2;
            ctx.fill(x, y, x + cw, y + ch, 0xD0101C22);
            int bright = col;
            if (variant > 0) col = hueShift(col, variant * 0.25f);
            if (variant == 3) rings = (int) (t / 5) % 3; // pulsing border
            for (int i = 0; i <= rings; i++) ctx.drawBorder(x - i * 2, y - i * 2, cw + i * 4, ch + i * 4, col);
            head(ctx, a.name, x + cw / 2, y + (int) (18 * k), (int) (24 * k));
            text(ctx, money(a.amount), x + cw / 2, y + (int) (36 * k), 2.5f * k, col);
            text(ctx, a.name, x + cw / 2, y + (int) (64 * k), k, 0xFFFFFFFF);
            for (int i = 0; i < sparks + (variant == 0 ? 0 : 6); i++) {
                int sx = x - 8 + (i * 29) % (cw + 16);
                int rise = (int) ((t * (1 + i % 3) + i * 17) % (ch + 20));
                int sy = variant == 2 ? y - 10 + rise : y + ch - rise; // variant 2: falling
                int size = variant == 2 ? 4 : variant == 1 ? 1 : 2;
                ctx.fill(sx, sy, sx + size, sy + (variant == 1 ? 7 : size), variant == 3 ? bright : col);
            }
            return;
        }

        int[] bgs = {0x5A3300, 0x061A2E, 0x0A1440, 0x14001E};
        int[] accents = {0xFFFFB41E, 0xFFB070FF, 0xFFC9A040, 0xFFFF4FD8};
        int[] colors = {0xFFFFE27A, 0xFFFFFFFF, 0xFFFFD75E, 0xFFFFFFFF};
        String[] tags = {"THE MIDAS TOUCH", "REALITY BROKE", "TIME IS MONEY", "LEGENDARY"};
        int bg = bgs[n - 4], accent = accents[n - 4], color = colors[n - 4];
        String tag = tags[n - 4];
        if (n == 7) { // rainbow finale
            accent = 0xFF000000 | java.awt.Color.HSBtoRGB(t / 40f, 0.8f, 1f);
            color = 0xFF000000 | java.awt.Color.HSBtoRGB(t / 40f + 0.5f, 0.35f, 1f);
        }

        if (variant > 0) {
            bg = hueShift(0xFF000000 | bg, variant * 0.25f) & 0xFFFFFF;
            accent = hueShift(accent, variant * 0.25f);
        }

        ctx.fill(0, 0, w, h, ((int) (0xD8 * pop) << 24) | bg);

        MatrixStack m = ctx.getMatrices();
        float reach = Math.max(w, h);
        int rays = 12 + (n - 4) * 8;
        for (int i = 0; i < rays; i++) {
            m.push();
            m.translate(w / 2f, h / 2f, 0);
            m.multiply(RotationAxis.POSITIVE_Z.rotationDegrees(i * 360f / rays + t * (n - 3) * (variant % 2 == 0 ? 1 : -1)));
            ctx.fill(30, -2, (int) (reach * pop), 2, (accent & 0xFFFFFF) | 0x38000000);
            int d = (int) ((t * (3 + i % 4) + i * 37) % reach);
            ctx.fill(d, 8, d + 3 + i % 5, 11 + i % 5, accent);
            m.pop();
        }
        if (n >= 6) { // turning gears
            gear(ctx, 0, h, h / 3, t * 2, accent);
            gear(ctx, w, 0, h / 3, -t * 2, accent);
        }
        if (n >= 5) for (int i = 0; i < (n - 4) * 50; i++) { // confetti
            int cx = (i * 97) % w, cy = (int) ((t * (2 + i % 4) + i * 53) % h);
            int c = 0xFF000000 | java.awt.Color.HSBtoRGB(i / 17f, 0.7f, 1f);
            ctx.fill(cx, cy, cx + 3, cy + 5, c);
        }
        for (int i = 0; variant > 0 && i < 40; i++) { // extra effect: 1 rain, 2 bubbles, 3 sparkles
            int px = (i * 131) % w;
            int move = (int) ((t * (4 + i % 3) + i * 71) % h);
            if (variant == 1) ctx.fill(px, move, px + 1, move + 14, accent);
            else if (variant == 2) ctx.drawBorder(px, h - move, 4 + i % 6, 4 + i % 6, accent);
            else if (((int) t / 4 + i) % 3 == 0) {
                int py = (i * 59) % h;
                ctx.fill(px - 4, py, px + 5, py + 1, color);
                ctx.fill(px, py - 4, px + 1, py + 5, color);
            }
        }
        if (t < 8) ctx.fill(0, 0, w, h, (int) (255 * (1 - t / 8f)) << 24 | 0xFFFFFF); // opening flash

        float s = Math.min(w / 110f, h / 48f) * pop * (1 + 0.03f * (float) Math.sin(t / 3));
        int headSize = (int) (h * 0.18f * pop);
        head(ctx, a.name, w / 2, (int) (h * 0.2f + Math.sin(t / 6) * 4), headSize);
        text(ctx, money(a.amount), w / 2, (int) (h * 0.34f), s, color);
        text(ctx, a.name, w / 2, (int) (h * 0.34f + 10 * s), s * 0.45f, 0xFFFFFFFF);
        text(ctx, tag, w / 2, (int) (h * 0.34f + 15.5f * s), s * 0.22f, accent);
    }
}
