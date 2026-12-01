package dev.doomscrolling.platform;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import dev.doomscrolling.DoomscrollingClient;
import dev.doomscrolling.browser.ShortsBrowserController;
import dev.doomscrolling.ui.LunarHudRenderer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import java.util.function.Consumer;

final class PlatformImpl implements McPlatform {

	static final PlatformImpl INSTANCE = new PlatformImpl();
	private static final String KEY_CATEGORY = "key.category.doomscrolling.controls";

	/** In front of every vanilla HUD layer. Each layer is 200 further forward than the previous one. */
	private static final float HUD_Z = 8000.0f;
	/** In front of the chat and its tooltips, behind toasts. */
	private static final float CHAT_Z = 600.0f;

	private PlatformImpl() {
	}

	/** The vanilla HUD and screens leave depth values behind that would hide parts of the card. */
	private static void drawAt(GuiGraphics g, float z, Consumer<Mc1211Canvas> drawing) {
		g.pose().pushPose();
		g.pose().translate(0.0f, 0.0f, z);
		try {
			drawing.accept(new Mc1211Canvas(g));
		} finally {
			g.pose().popPose();
		}
	}

	@Override
	public Object registerArgbTexture(String name, int width, int height, int[] argbPixels) {
		NativeImage image = new NativeImage(width, height, true);
		for (int py = 0; py < height; py++) {
			int row = py * width;
			for (int px = 0; px < width; px++) {
				int argb = argbPixels[row + px];
				int a = (argb >>> 24) & 0xFF;
				int r = (argb >>> 16) & 0xFF;
				int g = (argb >>> 8) & 0xFF;
				int b = argb & 0xFF;
				int abgr = (a << 24) | (b << 16) | (g << 8) | r;
				image.setPixelRGBA(px, py, abgr);
			}
		}
		ResourceLocation id = ResourceLocation.fromNamespaceAndPath(DoomscrollingClient.MOD_ID, name);
		DynamicTexture tex = new DynamicTexture(image);
		Minecraft.getInstance().getTextureManager().register(id, tex);
		TextureRegistry.putPixels(id, width, height, argbPixels);
		return id;
	}

	@Override
	public VideoTexture createVideoTexture(String name) {
		return new Mc1211VideoTexture(ResourceLocation.fromNamespaceAndPath(DoomscrollingClient.MOD_ID, "video/" + name));
	}

	@Override
	public Screen currentScreen(Minecraft mc) {
		return mc.screen;
	}

	@Override
	public void setScreen(Minecraft mc, Screen screen) {
		mc.setScreen(screen);
	}

	@Override
	public boolean isOverlayScreen(Screen screen) {
		return screen instanceof DoomscrollingScreen;
	}

	@Override
	public boolean isHudHidden(Minecraft mc) {
		return mc.options.hideGui;
	}

	@Override
	public Screen createOverlayScreen(Screen parent, ShortsBrowserController controller, LunarHudRenderer hudRenderer) {
		return new DoomscrollingScreen(parent, controller, hudRenderer);
	}

	@Override
	public void registerClientHooks(ShortsBrowserController controller, LunarHudRenderer hudRenderer, Runnable openEditor) {
		ClientHooks hooks = new ClientHooks(controller, hudRenderer, openEditor, (translationKey, keyCode) ->
				KeyBindingHelper.registerKeyBinding(new KeyMapping(
						translationKey,
						InputConstants.Type.KEYSYM,
						keyCode,
						KEY_CATEGORY
				))
		);

		HudRenderCallback.EVENT.register((guiGraphics, deltaTracker) ->
				drawAt(guiGraphics, HUD_Z, hooks::renderHud)
		);

		ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
			if (!(screen instanceof ChatScreen)) {
				return;
			}
			hooks.resetInteraction();

			ScreenEvents.afterRender(screen).register((scr, guiGraphics, mouseX, mouseY, tickDelta) ->
					drawAt(guiGraphics, CHAT_Z, canvas -> hooks.chatRender(canvas, client.font, scr, mouseX, mouseY))
			);

			ScreenMouseEvents.allowMouseClick(screen).register((scr, mouseX, mouseY, button) ->
					hooks.allowChatClick(scr, mouseX, mouseY, button)
			);

			ScreenMouseEvents.allowMouseRelease(screen).register((scr, mouseX, mouseY, button) ->
					hooks.allowChatRelease()
			);

			ScreenMouseEvents.allowMouseScroll(screen).register((scr, mouseX, mouseY, horizontalAmount, verticalAmount) ->
					hooks.allowChatScroll(scr, mouseX, mouseY, verticalAmount)
			);

			ScreenEvents.remove(screen).register(scr -> {
				hooks.resetInteraction();
				Mc1211Canvas.resetCursor();
			});
		});

		ClientTickEvents.END_CLIENT_TICK.register(hooks::tick);
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> hooks.shutdown());
	}
}
