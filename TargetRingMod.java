package com.example.targetring;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.ShaderProgramKeys;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.BufferRenderer;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

/**
 * Target ESP: світиться фіолетово-рожеве кільце, що ходить вгору-вниз по хітбоксу
 * цілі під прицілом, зі шлейфом і яскравою дугою, що обертається, плюс маленька
 * картка з іменем і здоров'ям. Глибина тестується як у ванілі: крізь блоки нічого не видно.
 */
public class TargetRingMod implements ClientModInitializer {
    // ---- Налаштування ----
    static final int   COLOR_A     = 0x8A3CFF; // низ шлейфу (фіолетовий)
    static final int   COLOR_B     = 0xFF4FD8; // голова кільця (рожевий)
    static final int   HURT_COLOR  = 0xFF3030; // спалах при ударі
    static final float PERIOD_SEC  = 1.2f;     // цикл вгору-вниз
    static final float SPIN_SPEED  = 3.0f;     // обертання яскравої дуги (рад/с)
    static final float PADDING     = 0.20f;    // наскільки кільце ширше за хітбокс
    static final int   TRAIL       = 14;       // кількість кілець у шлейфі
    static final float TRAIL_STEP  = 0.02f;    // інтервал шлейфу (с)
    static final long  LINGER_MS   = 300;      // згасання після втрати цілі
    static final boolean TARGET_ONLY_PLAYERS = false; // true = лише гравці
    static final boolean SHOW_CARD = true;     // картка з іменем і здоров'ям
    static final int   SEGMENTS    = 56;
    // шари світіння: {півширина, множник прозорості}
    static final float[][] GLOW = {{0.16f, 0.10f}, {0.09f, 0.22f}, {0.035f, 0.85f}};

    private LivingEntity lastTarget;
    private long lastSeen;

    @Override
    public void onInitializeClient() {
        WorldRenderEvents.LAST.register(this::renderWorld);
        HudRenderCallback.EVENT.register(this::renderCard);
    }

    /** Оновлює ціль і повертає прозорість 0..1 (0 = немає цілі). */
    private float update(MinecraftClient mc, long now) {
        HitResult hit = mc.crosshairTarget;
        if (hit != null && hit.getType() == HitResult.Type.ENTITY
                && ((EntityHitResult) hit).getEntity() instanceof LivingEntity le && le != mc.player
                && (!TARGET_ONLY_PLAYERS || le instanceof net.minecraft.entity.player.PlayerEntity)) {
            lastTarget = le;
            lastSeen = now;
        }
        if (lastTarget == null || lastTarget.isRemoved()) { lastTarget = null; return 0f; }
        float fade = 1f - (now - lastSeen) / (float) LINGER_MS;
        if (fade <= 0f) { lastTarget = null; return 0f; }
        return Math.min(1f, fade);
    }

    private void renderWorld(WorldRenderContext ctx) {
        MinecraftClient mc = MinecraftClient.getInstance();
        long now = System.currentTimeMillis();
        float fade = update(mc, now);
        if (fade <= 0f) return;

        Vec3d cam = ctx.camera().getPos();
        Vec3d pos = lastTarget.getLerpedPos(ctx.tickCounter().getTickDelta(false));
        float h = lastTarget.getHeight();
        float r = lastTarget.getWidth() * 0.5f + PADDING;
        boolean hurt = lastTarget.hurtTime > 0;

        MatrixStack ms = ctx.matrixStack();
        ms.push();
        ms.translate(pos.x - cam.x, pos.y - cam.y, pos.z - cam.z);
        Matrix4f m = ms.peek().getPositionMatrix();

        RenderSystem.setShader(ShaderProgramKeys.POSITION_COLOR);
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(GlStateManager.SrcFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE); // додаткове змішування = світіння
        RenderSystem.disableCull();
        RenderSystem.depthMask(false);

        double t = (now % 100000) / 1000.0;
        for (int i = TRAIL; i >= 0; i--) {
            double tt = t - i * TRAIL_STEP;
            float phase = (float) (0.5 + 0.5 * Math.sin(tt * 2 * Math.PI / PERIOD_SEC));
            float k = 1f - i / (float) (TRAIL + 1);            // 1 = голова, 0 = хвіст
            int color = hurt ? HURT_COLOR : lerpColor(COLOR_A, COLOR_B, k);
            float a = (float) Math.pow(k, 1.6) * fade;
            float spin = (float) (tt * SPIN_SPEED);
            for (float[] g : GLOW) ring(m, phase * h, r, g[0], spin, color, a * g[1]);
        }

        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
        ms.pop();
    }

    private static void ring(Matrix4f m, float y, float r, float hw, float spin, int rgb, float a) {
        float cr = ((rgb >> 16) & 255) / 255f, cg = ((rgb >> 8) & 255) / 255f, cb = (rgb & 255) / 255f;
        BufferBuilder b = Tessellator.getInstance().begin(VertexFormat.DrawMode.TRIANGLE_STRIP, VertexFormats.POSITION_COLOR);
        for (int i = 0; i <= SEGMENTS; i++) {
            double ang = 2 * Math.PI * i / SEGMENTS;
            float c = (float) Math.cos(ang), s = (float) Math.sin(ang);
            // яскрава дуга, що обертається, і слабші ділянки навколо
            float arc = 0.3f + 0.7f * (float) Math.pow(0.5 + 0.5 * Math.cos(ang - spin), 2);
            float va = Math.min(1f, a * arc * 1.6f);
            b.vertex(m, c * (r + hw), y, s * (r + hw)).color(cr, cg, cb, va);
            b.vertex(m, c * (r - hw), y, s * (r - hw)).color(cr, cg, cb, va);
        }
        BufferRenderer.drawWithGlobalProgram(b.end());
    }

    private static int lerpColor(int a, int b, float t) {
        int r = (int) MathHelper.lerp(t, (a >> 16) & 255, (b >> 16) & 255);
        int g = (int) MathHelper.lerp(t, (a >> 8) & 255, (b >> 8) & 255);
        int bl = (int) MathHelper.lerp(t, a & 255, b & 255);
        return (r << 16) | (g << 8) | bl;
    }

    /** Маленька картка під прицілом: ім'я та смужка здоров'я. */
    private void renderCard(DrawContext dc, RenderTickCounter tc) {
        if (!SHOW_CARD) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        float fade = update(mc, System.currentTimeMillis());
        if (fade <= 0f) return;

        int w = 110, hgt = 26;
        int x = dc.getScaledWindowWidth() / 2 - w / 2;
        int y = dc.getScaledWindowHeight() / 2 + 34;
        int bgA = (int) (fade * 170), fgA = (int) (fade * 255);
        dc.fill(x, y, x + w, y + hgt, (bgA << 24) | 0x101018);

        float hp = MathHelper.clamp(lastTarget.getHealth() / Math.max(1f, lastTarget.getMaxHealth()), 0f, 1f);
        dc.fill(x + 6, y + 17, x + w - 6, y + 21, (bgA << 24) | 0x303040);
        dc.fill(x + 6, y + 17, x + 6 + (int) ((w - 12) * hp), y + 21, (fgA << 24) | 0x3B82F6);
        if (fgA > 4) {
            dc.drawText(mc.textRenderer, lastTarget.getName(), x + 6, y + 5, (fgA << 24) | 0xFFFFFF, true);
        }
    }
}
