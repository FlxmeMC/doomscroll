package dev.doomscrolling.platform;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.TimeUnit;

final class McVideoTexture extends BaseVideoTexture {

	private static final long RETIRE_NANOS = TimeUnit.MILLISECONDS.toNanos(500L);

	private record Retired(GpuTexture texture, GpuTextureView view, long sinceNanos) {
		void close() {
			view.close();
			texture.close();
		}
	}

	private static final class FrameTexture extends AbstractTexture {
		private final Deque<Retired> retired = new ArrayDeque<>();

		void write(ByteBuffer rgba, int w, int h) {
			if (texture == null || texture.getWidth(0) != w || texture.getHeight(0) != h) {
				recreate(w, h);
			}
			RenderSystem.getDevice().createCommandEncoder()
					.writeToTexture(texture, rgba, NativeImage.Format.RGBA, 0, 0, 0, 0, w, h);
		}

		private void recreate(int w, int h) {
			GpuTexture next = RenderSystem.getDevice().createTexture("doomscrolling_video",
					GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, TextureFormat.RGBA8, w, h, 1, 1);
			GpuTextureView nextView;
			try {
				nextView = RenderSystem.getDevice().createTextureView(next);
			} catch (RuntimeException | LinkageError e) {
				next.close();
				throw e;
			}
			if (texture != null) {
				// Draws recorded earlier in this frame may still reference the old one.
				retired.add(new Retired(texture, textureView, System.nanoTime()));
			}
			texture = next;
			textureView = nextView;
			sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
		}

		void closeRetired(boolean all) {
			while (!retired.isEmpty() && (all || System.nanoTime() - retired.peek().sinceNanos > RETIRE_NANOS)) {
				retired.poll().close();
			}
		}

		@Override
		public void close() {
			closeRetired(true);
			super.close();
		}
	}

	private final Identifier identifier;
	private FrameTexture frameTexture;

	McVideoTexture(Identifier identifier) {
		super(identifier);
		this.identifier = identifier;
	}

	@Override
	protected boolean onRenderThread() {
		return RenderSystem.isOnRenderThread();
	}

	@Override
	protected void beginUpdate() {
		if (frameTexture != null) {
			frameTexture.closeRetired(false);
		}
	}

	@Override
	protected void upload(ByteBuffer rgba, int width, int height) {
		if (frameTexture == null) {
			frameTexture = new FrameTexture();
			Minecraft.getInstance().getTextureManager().register(identifier, frameTexture);
		}
		frameTexture.write(rgba, width, height);
	}

	@Override
	protected void release() {
		FrameTexture old = frameTexture;
		if (old == null) return;
		frameTexture = null;
		// Queued so the texture is not closed while the current frame still draws it.
		Minecraft mc = Minecraft.getInstance();
		mc.schedule(mc.wrapRunnable(() -> {
			if (mc.getTextureManager().getTexture(identifier) == old) {
				mc.getTextureManager().release(identifier);
			}
		}));
	}
}
