package dev.doomscrolling.platform;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

final class Mc1211VideoTexture extends BaseVideoTexture {

	private static final class FrameTexture extends AbstractTexture {
		private int width;
		private int height;

		@Override
		public void load(ResourceManager resourceManager) {
		}

		void write(ByteBuffer rgba, int w, int h) {
			if (w != width || h != height) {
				TextureUtil.prepareImage(getId(), w, h);
				setFilter(true, false);
				GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
				GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
				width = w;
				height = h;
			}
			bind();
			GlStateManager._glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, 0);
			GlStateManager._pixelStore(GL11C.GL_UNPACK_ROW_LENGTH, 0);
			GlStateManager._pixelStore(GL11C.GL_UNPACK_SKIP_PIXELS, 0);
			GlStateManager._pixelStore(GL11C.GL_UNPACK_SKIP_ROWS, 0);
			GlStateManager._pixelStore(GL11C.GL_UNPACK_ALIGNMENT, 4);
			GlStateManager._texSubImage2D(GL11C.GL_TEXTURE_2D, 0, 0, 0, w, h,
					GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, MemoryUtil.memAddress(rgba));
		}

		@Override
		public void close() {
			releaseId();
			width = 0;
			height = 0;
		}
	}

	private final ResourceLocation location;
	private FrameTexture texture;

	Mc1211VideoTexture(ResourceLocation location) {
		super(location);
		this.location = location;
	}

	@Override
	protected boolean onRenderThread() {
		return RenderSystem.isOnRenderThread();
	}

	@Override
	protected void beginUpdate() {
	}

	@Override
	protected void upload(ByteBuffer rgba, int width, int height) {
		if (texture == null) {
			texture = new FrameTexture();
			Minecraft.getInstance().getTextureManager().register(location, texture);
		}
		texture.write(rgba, width, height);
	}

	@Override
	protected void release() {
		FrameTexture old = texture;
		if (old == null) return;
		texture = null;
		Minecraft mc = Minecraft.getInstance();
		mc.tell(() -> {
			if (mc.getTextureManager().getTexture(location, null) == old) {
				mc.getTextureManager().release(location);
			}
		});
	}
}
