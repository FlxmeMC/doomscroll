package dev.doomscrolling.platform;

import dev.doomscrolling.browser.ShortsBrowserController;
import dev.doomscrolling.ui.LunarHudRenderer;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import org.jetbrains.annotations.NotNull;

final class DoomscrollingScreen extends BaseDoomscrollingScreen {

	DoomscrollingScreen(Screen parent, ShortsBrowserController controller, LunarHudRenderer hudRenderer) {
		super(parent, controller, hudRenderer);
	}

	@Override
	public void extractBackground(@NotNull GuiGraphicsExtractor g) {
		editor.renderBackground(new Mc26Canvas(g));
	}

	@Override
	public void extractRenderState(@NotNull GuiGraphicsExtractor g) {
		super.extractRenderState(g);
		editor.render(new Mc26Canvas(g), g.mouseX(), g.mouseY());
	}
}
