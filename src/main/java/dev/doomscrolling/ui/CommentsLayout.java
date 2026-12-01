package dev.doomscrolling.ui;

import dev.doomscrolling.config.DoomscrollingConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * Minecraft-free layout helpers for the comments panel and the editor, kept separate so they can be unit tested.
 */
public final class CommentsLayout {

	public static final int MIN_SIDE_WIDTH = 110;
	public static final int MIN_HEIGHT = 170;
	public static final int GAP = 4;
	public static final int BORDER = 1;

	private static final int MIN_CSS_WIDTH = 340;
	private static final int MAX_CSS_WIDTH = 400;
	private static final int SMALLEST_CSS_WIDTH = 240;
	private static final double CSS_PER_GUI = 2.0;
	private static final double MIN_SCALE = 0.75;

	public enum Side {
		RIGHT, LEFT, OVERLAY
	}

	public record Rect(int x, int y, int w, int h) {
		public boolean contains(double mx, double my) {
			return mx >= x && mx < x + w && my >= y && my < y + h;
		}

		public Rect inset(int by) {
			return new Rect(x + by, y + by, Math.max(1, w - by * 2), Math.max(1, h - by * 2));
		}
	}

	public record Panel(Rect rect, Side side) {

		public Rect content() {
			return rect.inset(BORDER);
		}

		/** True on the draggable outer edge (the one away from the card). */
		public boolean onOuterEdge(double mx, double my) {
			if (side == Side.OVERLAY || my < rect.y || my >= rect.y + rect.h) {
				return false;
			}
			return side == Side.RIGHT
					? mx >= rect.x + rect.w - 2 && mx < rect.x + rect.w + 4
					: mx >= rect.x - 4 && mx < rect.x + 2;
		}

		/** The panel width that puts the outer edge at the mouse. */
		public int widthForEdge(double mx) {
			double w = side == Side.RIGHT ? mx - rect.x : rect.x + rect.w - mx;
			return (int) Math.round(Math.max(
					DoomscrollingConfig.MIN_COMMENTS_WIDTH,
					Math.min(DoomscrollingConfig.MAX_COMMENTS_WIDTH, w)));
		}
	}

	/** Size of the comments page: css pixels and how many physical pixels one css pixel gets. */
	public record PageSize(int cssW, int cssH, double scale) {
	}

	private CommentsLayout() {
	}

	/**
	 * Places the panel beside the card, on the right when it fits there, otherwise on the side with more
	 * room, or over the card when the screen is too narrow. The side never depends on the wanted width, so it cannot flip while resizing.
	 */
	public static Panel place(HudBounds card, int wantedWidth, int screenWidth, int screenHeight) {
		int margin = HudBounds.SCREEN_MARGIN;
		int roomRight = screenWidth - margin - (card.x() + card.width() + GAP);
		int roomLeft = card.x() - GAP - margin;

		int maxH = Math.max(40, screenHeight - margin * 2);
		int h = Math.min(maxH, Math.max(MIN_HEIGHT, card.height()));
		int y = Math.max(margin, Math.min(card.y(), screenHeight - margin - h));

		if (Math.max(roomRight, roomLeft) < MIN_SIDE_WIDTH) {
			int w = Math.max(1, Math.min(screenWidth - margin * 2, Math.max(card.width(), Math.min(wantedWidth, 200))));
			int x = Math.max(margin, Math.min(card.x() + (card.width() - w) / 2, screenWidth - margin - w));
			return new Panel(new Rect(x, y, w, h), Side.OVERLAY);
		}

		boolean right = roomRight >= DoomscrollingConfig.DEFAULT_COMMENTS_WIDTH || roomRight >= roomLeft;
		int w = Math.min(wantedWidth, right ? roomRight : roomLeft);
		int x = right ? card.x() + card.width() + GAP : card.x() - GAP - w;
		return new Panel(new Rect(x, y, w, h), right ? Side.RIGHT : Side.LEFT);
	}

	/** A phone-like page width, rendered at exactly the physical size of the panel so it stays crisp. */
	public static PageSize pageSize(int contentW, int contentH, double guiScale) {
		double physW = Math.max(1.0, contentW * guiScale);
		double physH = Math.max(1.0, contentH * guiScale);
		int cssW = (int) Math.round(Math.max(MIN_CSS_WIDTH, Math.min(MAX_CSS_WIDTH, contentW * CSS_PER_GUI)));
		if (physW / cssW < MIN_SCALE) {
			cssW = (int) Math.max(SMALLEST_CSS_WIDTH, Math.round(physW / MIN_SCALE));
		}
		double scale = physW / cssW;
		return new PageSize(cssW, Math.max(1, (int) Math.round(physH / scale)), scale);
	}

	/** Greedy word wrap that also hard-breaks words wider than the line. */
	public static List<String> wrap(String text, int maxWidth, ToIntFunction<String> measure) {
		List<String> out = new ArrayList<>();
		if (text == null || text.isBlank()) {
			return out;
		}
		int width = Math.max(1, maxWidth);
		for (String paragraph : text.split("\\R")) {
			StringBuilder line = new StringBuilder();
			for (String word : paragraph.trim().split("\\s+")) {
				if (word.isEmpty()) continue;
				String candidate = line.isEmpty() ? word : line + " " + word;
				if (measure.applyAsInt(candidate) <= width) {
					line.setLength(0);
					line.append(candidate);
					continue;
				}
				if (!line.isEmpty()) {
					out.add(line.toString());
					line.setLength(0);
				}
				String rest = word;
				while (rest.length() > 1 && measure.applyAsInt(rest) > width) {
					int cut = 1;
					while (cut < rest.length() && measure.applyAsInt(rest.substring(0, cut + 1)) <= width) {
						cut++;
					}
					out.add(rest.substring(0, cut));
					rest = rest.substring(cut);
				}
				line.append(rest);
			}
			if (!line.isEmpty()) {
				out.add(line.toString());
			}
		}
		return out;
	}

	public static String ellipsize(String text, int maxWidth, ToIntFunction<String> measure) {
		if (measure.applyAsInt(text) <= maxWidth) {
			return text;
		}
		String dots = "...";
		int end = text.length();
		while (end > 0 && measure.applyAsInt(text.substring(0, end) + dots) > maxWidth) {
			end--;
		}
		return end <= 0 ? dots : text.substring(0, end).stripTrailing() + dots;
	}

	/** The settings panel of the editor. Rows shrink, then the footer goes, until it fits the screen. */
	public record EditorPanel(int x, int y, int w, int h, int rowHeight, int rowGap, int headerH, int footerH, int rows) {

		private static final int[][] SIZES = {{20, 5}, {20, 3}, {18, 3}, {16, 3}, {15, 2}, {14, 2}, {13, 2}, {12, 1}, {11, 1}, {10, 0}};
		private static final int MARGIN = 4;
		private static final int PREFERRED_MARGIN = 12;
		private static final int PAD = 8;

		public static EditorPanel compute(int screenWidth, int screenHeight, int rows, boolean hudOnRight) {
			int w = Math.min(Math.max(1, screenWidth - MARGIN * 2), Math.min(204, Math.max(184, screenWidth / 2 - 24)));
			int available = screenHeight - MARGIN * 2;
			int rowHeight = SIZES[SIZES.length - 1][0];
			int rowGap = SIZES[SIZES.length - 1][1];
			int headerH = 18;
			int footerH = 0;
			int bottomPad = 4;
			boolean found = false;
			for (int pass = 0; pass < 2 && !found; pass++) {
				int footer = pass == 0 ? 16 : 0;
				int minRow = pass == 0 ? 12 : 0;
				for (int[] size : SIZES) {
					if (size[0] < minRow) break;
					int header = size[0] >= 16 ? 23 : 19;
					if (header + rows * size[0] + (rows - 1) * size[1] + Math.max(footer, bottomPad) <= available) {
						rowHeight = size[0];
						rowGap = size[1];
						headerH = header;
						footerH = footer;
						found = true;
						break;
					}
				}
			}
			int h = headerH + rows * rowHeight + (rows - 1) * rowGap + Math.max(footerH, bottomPad);
			int x = hudOnRight
					? Math.min(PREFERRED_MARGIN, Math.max(MARGIN, screenWidth - MARGIN - w))
					: Math.max(MARGIN, screenWidth - w - PREFERRED_MARGIN);
			int y = Math.max(MARGIN, (screenHeight - h) / 2);
			return new EditorPanel(x, y, w, h, rowHeight, rowGap, headerH, footerH, rows);
		}

		public boolean contains(double mx, double my) {
			return mx >= x && mx < x + w && my >= y && my < y + h;
		}

		public int rowY(int row) {
			return y + headerH + row * (rowHeight + rowGap);
		}

		/** Cell of a row split into equal columns. */
		public Rect cell(int row, int column, int columns) {
			int innerX = x + PAD;
			int innerW = w - PAD * 2;
			int gap = columns > 2 ? 2 : 4;
			int usable = innerW - gap * (columns - 1);
			int left = innerX + usable * column / columns + gap * column;
			int right = innerX + usable * (column + 1) / columns + gap * column;
			return new Rect(left, rowY(row), right - left, rowHeight);
		}

		public Rect closeButton() {
			return new Rect(x + w - 20, y + (headerH - 14) / 2 + 1, 14, 14);
		}

		public int footerTextY(int lineHeight) {
			return y + h - footerH + (footerH - lineHeight) / 2 + 1;
		}
	}
}
