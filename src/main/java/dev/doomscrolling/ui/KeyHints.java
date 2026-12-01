package dev.doomscrolling.ui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;

/** Hint texts that name the key the user really bound. Render thread only. */
public final class KeyHints {

	private static final String OPEN_EDITOR = "key.doomscrolling.open_overlay";

	private KeyHints() {
	}

	public static String openEditor(String purpose) {
		String key = KeyMapping.createNameSupplier(OPEN_EDITOR).get().getString();
		return key.equals(InputConstants.UNKNOWN.getDisplayName().getString())
				? "Open the editor to " + purpose
				: "Press " + key + " to " + purpose;
	}
}
