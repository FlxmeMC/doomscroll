package dev.doomscrolling.platform;

import com.mojang.blaze3d.platform.cursor.CursorType;
import com.mojang.blaze3d.platform.cursor.CursorTypes;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;

final class Mc26Shim {

	private Mc26Shim() {
	}

	static Screen currentScreen(Minecraft mc) {
		return mc.gui.screen();
	}

	static void setScreen(Minecraft mc, Screen screen) {
		mc.gui.setScreen(screen);
	}

	static boolean isHudHidden(Minecraft mc) {
		return mc.gui.hud.isHidden();
	}

	static int scancode(KeyEvent event) {
		return event.keycode();
	}

	static CursorType resizeNwseCursor() {
		return CursorTypes.RESIZE_ALL;
	}

	static CursorType resizeNeswCursor() {
		return CursorTypes.RESIZE_ALL;
	}
}
