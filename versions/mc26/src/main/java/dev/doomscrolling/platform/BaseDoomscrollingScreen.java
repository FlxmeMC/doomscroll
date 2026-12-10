package dev.doomscrolling.platform;

import dev.doomscrolling.browser.ShortsBrowserController;
import dev.doomscrolling.ui.LunarHudRenderer;
import dev.doomscrolling.ui.OverlayScreenLogic;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** Everything about the editor screen except drawing, whose signatures changed in Minecraft 26.4. */
abstract class BaseDoomscrollingScreen extends Screen {

	protected final GuardedEditor editor;

	BaseDoomscrollingScreen(Screen parent, ShortsBrowserController controller, LunarHudRenderer hudRenderer) {
		super(Component.translatable("screen.doomscrolling.title"));
		this.editor = new GuardedEditor(
				new OverlayScreenLogic(parent, controller, hudRenderer), hudRenderer::resetInteraction);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	protected void init() {
		super.init();
		clearWidgets();
		editor.init(minecraft, font, width, height);
	}

	@Override
	public void resize(int w, int h) {
		super.resize(w, h);
		init();
	}

	@Override
	public void tick() {
		super.tick();
		editor.tick();
	}

	@Override
	public void onClose() {
		if (!editor.close()) super.onClose();
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean isDoubleClick) {
		if (super.mouseClicked(event, isDoubleClick)) return true;
		return editor.mouseClicked(event.x(), event.y(), event.button());
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (editor.mouseReleased(event.x(), event.y(), event.button())) return true;
		return super.mouseReleased(event);
	}

	@Override
	public void mouseMoved(double mouseX, double mouseY) {
		editor.mouseMoved(mouseX, mouseY);
		super.mouseMoved(mouseX, mouseY);
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
		if (editor.mouseDragged(event.x(), event.y())) return true;
		return super.mouseDragged(event, dragX, dragY);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (editor.mouseScrolled(mouseX, mouseY, scrollY)) return true;
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (editor.keyPressed(event.key(), Mc26Shim.scancode(event), event.modifiers(), event)) return true;
		return super.keyPressed(event);
	}
}
