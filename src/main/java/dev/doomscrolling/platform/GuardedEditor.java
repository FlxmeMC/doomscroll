package dev.doomscrolling.platform;

import dev.doomscrolling.ui.OverlayScreenLogic;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

/** The editor logic behind guards, shared by the screens of all versions. */
final class GuardedEditor {

	private final OverlayScreenLogic logic;
	private final HookGuard render = new HookGuard("editor render");
	private final HookGuard input;

	GuardedEditor(OverlayScreenLogic logic, Runnable resetInteraction) {
		this.logic = logic;
		this.input = new HookGuard("editor", resetInteraction);
	}

	void init(Minecraft minecraft, Font font, int width, int height) {
		input.run(() -> logic.init(minecraft, font, width, height));
	}

	void tick() {
		input.run(logic::tick);
	}

	/** False when the screen still has to be closed. */
	boolean close() {
		return input.run(logic::onClose);
	}

	void renderBackground(UiCanvas canvas) {
		render.run(() -> logic.renderBackground(canvas));
	}

	void render(UiCanvas canvas, int mouseX, int mouseY) {
		render.run(() -> logic.render(canvas, mouseX, mouseY));
		canvas.clearScissors();
	}

	boolean mouseClicked(double mouseX, double mouseY, int button) {
		return input.call(() -> logic.mouseClicked(mouseX, mouseY, button), false);
	}

	boolean mouseReleased(double mouseX, double mouseY, int button) {
		return input.call(() -> logic.mouseReleased(mouseX, mouseY, button), false);
	}

	void mouseMoved(double mouseX, double mouseY) {
		input.run(() -> logic.mouseMoved(mouseX, mouseY));
	}

	boolean mouseDragged(double mouseX, double mouseY) {
		return input.call(() -> logic.mouseDragged(mouseX, mouseY), false);
	}

	boolean mouseScrolled(double mouseX, double mouseY, double amount) {
		return input.call(() -> logic.mouseScrolled(mouseX, mouseY, amount), false);
	}

	boolean keyPressed(int key, int scancode, int modifiers, Object rawEvent) {
		return input.call(() -> logic.keyPressed(key, scancode, modifiers, rawEvent), false);
	}
}
