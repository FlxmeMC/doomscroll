package dev.doomscrolling.platform;

import com.mojang.blaze3d.platform.NativeImage;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import java.util.function.Consumer;

/** Drawing calls and events whose signatures differ between Minecraft 26.1 to 26.3 and 26.4. */
final class Mc26Compat {

	interface ScreenDraw {
		void draw(Screen screen, GuiGraphicsExtractor g, int mouseX, int mouseY);
	}

	private Mc26Compat() {
	}

	static void blit(GuiGraphicsExtractor g, Identifier id, int x, int y, int w, int h, int argbTint) {
		g.blit(RenderPipelines.GUI_TEXTURED, id, x, y, 0.0f, 0.0f, w, h, w, h, argbTint);
	}

	static void registerTexture(Identifier id, String label, NativeImage image) {
		Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> label, image));
	}

	/** Not addLast: the last layer (subtitles) is deferred and then drawn on top of open screens. */
	static void registerHud(Identifier id, Consumer<GuiGraphicsExtractor> draw) {
		HudElementRegistry.attachElementAfter(VanillaHudElements.PLAYER_LIST, id, (g, deltaTracker) -> draw.accept(g));
	}

	static void afterExtract(Screen screen, ScreenDraw draw) {
		ScreenEvents.afterExtract(screen).register((scr, g, mouseX, mouseY, tickDelta) -> draw.draw(scr, g, mouseX, mouseY));
	}
}
