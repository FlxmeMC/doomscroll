package dev.doomscrolling.platform;

import dev.doomscrolling.browser.ShortsBrowserController;
import dev.doomscrolling.ui.LunarHudRenderer;
import dev.doomscrolling.web.FrameSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

public interface McPlatform {

	static McPlatform get() {
		return PlatformImpl.INSTANCE;
	}

	Object registerArgbTexture(String name, int width, int height, int[] argbPixels);

	VideoTexture createVideoTexture(String name);

	/** ARGB pixels of a texture made by {@link #registerArgbTexture}, or null. Do not modify. */
	default int[] texturePixels(Object id) {
		return TextureRegistry.pixels(id);
	}

	default int textureWidth(Object id) {
		return TextureRegistry.width(id);
	}

	default int textureHeight(Object id) {
		return TextureRegistry.height(id);
	}

	/** Last frame source uploaded into a texture made by {@link #createVideoTexture}, or null. */
	default FrameSource textureFrames(Object id) {
		return TextureRegistry.frames(id);
	}

	Screen currentScreen(Minecraft mc);

	void setScreen(Minecraft mc, Screen screen);

	boolean isOverlayScreen(Screen screen);

	/** The vanilla HUD is switched off (F1). The HUD hook and the chat card are skipped meanwhile. */
	boolean isHudHidden(Minecraft mc);

	Screen createOverlayScreen(Screen parent, ShortsBrowserController controller, LunarHudRenderer hudRenderer);

	void registerClientHooks(ShortsBrowserController controller, LunarHudRenderer hudRenderer, Runnable openEditor);
}
