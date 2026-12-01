package dev.doomscrolling.platform;

import com.mojang.blaze3d.platform.NativeImage;
import dev.doomscrolling.DoomscrollingClient;
import dev.doomscrolling.browser.ShortsBrowserController;
import dev.doomscrolling.ui.LunarHudRenderer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

final class PlatformImpl implements McPlatform {

	static final PlatformImpl INSTANCE = new PlatformImpl();

	private PlatformImpl() {
	}

	@Override
	public Object registerArgbTexture(String name, int width, int height, int[] argbPixels) {
		NativeImage image = new NativeImage(width, height, true);
		for (int py = 0; py < height; py++) {
			int row = py * width;
			for (int px = 0; px < width; px++) {
				image.setPixel(px, py, argbPixels[row + px]);
			}
		}
		Identifier id = Identifier.fromNamespaceAndPath(DoomscrollingClient.MOD_ID, name);
		DynamicTexture tex = new DynamicTexture(() -> "doomscrolling_" + name, image);
		Minecraft.getInstance().getTextureManager().register(id, tex);
		TextureRegistry.putPixels(id, width, height, argbPixels);
		return id;
	}

	@Override
	public VideoTexture createVideoTexture(String name) {
		return new McVideoTexture(Identifier.fromNamespaceAndPath(DoomscrollingClient.MOD_ID, "video/" + name));
	}

	@Override
	public Screen currentScreen(Minecraft mc) {
		return Mc26Shim.currentScreen(mc);
	}

	@Override
	public void setScreen(Minecraft mc, Screen screen) {
		Mc26Shim.setScreen(mc, screen);
	}

	@Override
	public boolean isOverlayScreen(Screen screen) {
		return screen instanceof DoomscrollingScreen;
	}

	@Override
	public boolean isHudHidden(Minecraft mc) {
		return Mc26Shim.isHudHidden(mc);
	}

	@Override
	public Screen createOverlayScreen(Screen parent, ShortsBrowserController controller, LunarHudRenderer hudRenderer) {
		return new DoomscrollingScreen(parent, controller, hudRenderer);
	}

	@Override
	public void registerClientHooks(ShortsBrowserController controller, LunarHudRenderer hudRenderer, Runnable openEditor) {
		KeyMapping.Category category = KeyMapping.Category.register(
				Identifier.fromNamespaceAndPath(DoomscrollingClient.MOD_ID, "controls")
		);
		ClientHooks hooks = new ClientHooks(controller, hudRenderer, openEditor, (translationKey, keyCode) ->
				KeyMappingHelper.registerKeyMapping(new KeyMapping(translationKey, keyCode, category))
		);

		// Not addLast: the last layer (subtitles) is deferred and then drawn on top of open screens.
		HudElementRegistry.attachElementAfter(
				VanillaHudElements.PLAYER_LIST,
				Identifier.fromNamespaceAndPath(DoomscrollingClient.MOD_ID, "shorts_hud"),
				(guiGraphics, deltaTracker) -> hooks.renderHud(new Mc26Canvas(guiGraphics))
		);

		ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
			if (!(screen instanceof ChatScreen)) {
				return;
			}
			hooks.resetInteraction();

			ScreenEvents.afterExtract(screen).register((scr, guiGraphics, mouseX, mouseY, tickDelta) ->
					hooks.chatRender(new Mc26Canvas(guiGraphics), client.font, scr, mouseX, mouseY)
			);

			ScreenMouseEvents.allowMouseClick(screen).register((scr, event) ->
					hooks.allowChatClick(scr, event.x(), event.y(), event.button())
			);

			ScreenMouseEvents.allowMouseDrag(screen).register((scr, event, dragX, dragY) ->
					hooks.allowChatDrag(scr, event.x(), event.y())
			);

			ScreenMouseEvents.allowMouseRelease(screen).register((scr, event) ->
					hooks.allowChatRelease()
			);

			ScreenMouseEvents.allowMouseScroll(screen).register((scr, mouseX, mouseY, horizontalAmount, verticalAmount) ->
					hooks.allowChatScroll(scr, mouseX, mouseY, verticalAmount)
			);

			ScreenEvents.remove(screen).register(scr -> hooks.resetInteraction());
		});

		ClientTickEvents.END_CLIENT_TICK.register(hooks::tick);
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> hooks.shutdown());
	}
}
