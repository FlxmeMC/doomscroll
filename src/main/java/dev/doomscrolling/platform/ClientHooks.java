package dev.doomscrolling.platform;

import com.mojang.blaze3d.platform.InputConstants;
import dev.doomscrolling.browser.ShortsBrowserController;
import dev.doomscrolling.ui.LunarHudRenderer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;

import java.util.ArrayList;
import java.util.List;

/** Version independent side of the key binding, HUD and chat screen hooks. Nothing here throws into the game. */
final class ClientHooks {

	interface KeyRegistrar {
		KeyMapping register(String translationKey, int keyCode);
	}

	private record Binding(KeyMapping key, KeyPress press, Runnable action) {
	}

	private final ShortsBrowserController controller;
	private final LunarHudRenderer hudRenderer;
	private final List<Binding> bindings = new ArrayList<>();

	private final HookGuard tickGuard = new HookGuard("tick");
	private final HookGuard keyGuard = new HookGuard("key");
	private final HookGuard hudGuard = new HookGuard("HUD");
	private final HookGuard chatGuard = new HookGuard("chat");
	private final HookGuard inputGuard;

	ClientHooks(ShortsBrowserController controller, LunarHudRenderer hudRenderer, Runnable openEditor, KeyRegistrar keys) {
		this.controller = controller;
		this.hudRenderer = hudRenderer;
		this.inputGuard = new HookGuard("chat input", hudRenderer::resetInteraction);
		int unbound = InputConstants.UNKNOWN.getValue();
		bind(keys, "toggle_hud", InputConstants.KEY_BACKSLASH, false, controller::toggleHudVisible);
		bind(keys, "next_short", InputConstants.KEY_DOWN, false, controller::nextShort);
		bind(keys, "prev_short", InputConstants.KEY_UP, false, controller::previousShort);
		bind(keys, "play_pause", InputConstants.KEY_RIGHT, false, controller::togglePlayPause);
		bind(keys, "like_short", InputConstants.KEY_LEFT, false, controller::toggleLike);
		bind(keys, "toggle_autoscroll", InputConstants.KEY_APOSTROPHE, false, controller::toggleAutoScroll);
		bind(keys, "toggle_mute", InputConstants.KEY_SEMICOLON, false, controller::toggleMute);
		bind(keys, "open_overlay", InputConstants.KEY_RBRACKET, false, openEditor);
		bind(keys, "cycle_layout", InputConstants.KEY_LBRACKET, false, controller::cycleLayoutMode);
		bind(keys, "switch_platform", unbound, false, controller::cyclePlatform);
		bind(keys, "toggle_comments", InputConstants.KEY_COMMA, false, controller::toggleComments);
		bind(keys, "scroll_comments_down", InputConstants.KEY_PAGEDOWN, true, () -> controller.scrollComments(1));
		bind(keys, "scroll_comments_up", InputConstants.KEY_PAGEUP, true, () -> controller.scrollComments(-1));
		bind(keys, "toggle_hide_from_capture", unbound, false, controller::toggleHideFromCapture);
	}

	private void bind(KeyRegistrar keys, String name, int keyCode, boolean repeats, Runnable action) {
		bindings.add(new Binding(keys.register("key.doomscrolling." + name, keyCode), new KeyPress(repeats), action));
	}

	void tick(Minecraft minecraft) {
		McPlatform platform = McPlatform.get();
		tickGuard.run(() -> controller.tick(minecraft, platform.isOverlayScreen(platform.currentScreen(minecraft))));
		keyGuard.run(() -> {
			boolean screenOpen = platform.currentScreen(minecraft) != null;
			for (Binding binding : bindings) {
				tickKey(binding, screenOpen);
			}
		});
	}

	private static void tickKey(Binding binding, boolean screenOpen) {
		boolean clicked = false;
		while (binding.key.consumeClick()) {
			clicked = true;
		}
		if (screenOpen) {
			binding.press.block();
		} else if (binding.press.fires(clicked, binding.key.isDown())) {
			binding.action.run();
		}
	}

	void renderHud(UiCanvas canvas) {
		hudGuard.run(() -> {
			if (!hudHidden()) {
				hudRenderer.renderHud(canvas);
			}
		});
		canvas.clearScissors();
	}

	void resetInteraction() {
		inputGuard.run(hudRenderer::resetInteraction);
	}

	void chatRender(UiCanvas canvas, Font font, Screen screen, int mouseX, int mouseY) {
		chatGuard.run(() -> {
			if (!chatCardShown()) return;
			hudRenderer.handleMouseMove(mouseX, mouseY, screen.width, screen.height);
			if (hudRenderer.isDraggingOrResizing()) {
				hudRenderer.handleMouseDrag(mouseX, mouseY, screen.width, screen.height);
			}
			hudRenderer.renderCard(canvas, font, canvas.guiWidth(), canvas.guiHeight(), mouseX, mouseY, true, false, false);
		});
		canvas.clearScissors();
	}

	boolean allowChatClick(Screen screen, double mouseX, double mouseY, int button) {
		return !inputGuard.call(() -> chatCardShown()
				&& hudRenderer.handleMouseClick(mouseX, mouseY, button, screen.width, screen.height, true, false), false);
	}

	boolean allowChatDrag(Screen screen, double mouseX, double mouseY) {
		return !inputGuard.call(() -> chatCardShown()
				&& hudRenderer.handleMouseDrag(mouseX, mouseY, screen.width, screen.height), false);
	}

	boolean allowChatRelease() {
		return !inputGuard.call(hudRenderer::handleMouseRelease, false);
	}

	boolean allowChatScroll(Screen screen, double mouseX, double mouseY, double amount) {
		return !inputGuard.call(() -> chatCardShown()
				&& hudRenderer.handleMouseScroll(mouseX, mouseY, amount, screen.width, screen.height), false);
	}

	void shutdown() {
		new HookGuard("shutdown").run(controller::shutdown);
	}

	private boolean chatCardShown() {
		return controller.config().hudVisible && !hudHidden();
	}

	private static boolean hudHidden() {
		return McPlatform.get().isHudHidden(Minecraft.getInstance());
	}
}
