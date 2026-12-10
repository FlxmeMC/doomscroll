package dev.doomscrolling.platform;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import com.mojang.renderpearl.api.textures.GpuSampler;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureHandle;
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

	/** Our own handle, so the texture manager always sees the current view after a size change. */
	private static final class FrameTexture implements TextureHandle {
		private final Deque<Retired> retired = new ArrayDeque<>();
		private GpuTexture texture;
		private GpuTextureView textureView;
		private GpuSampler sampler;

		@Override
		public GpuTextureView textureView() {
			return textureView;
		}

		@Override
		public GpuSampler sampler() {
			return sampler;
		}

		void write(ByteBuffer rgba, int w, int h) {
			if (texture == null || texture.getWidth(0) != w || texture.getHeight(0) != h) {
				recreate(w, h);
			}
			RenderSystem.getDevice().createCommandEncoder()
					.writeToTexture(texture, rgba, 0, 0, 0, 0, w, h);
		}

		private void recreate(int w, int h) {
			GpuTexture next = RenderSystem.getDevice().createTexture("doomscrolling_video",
					GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM, w, h, 1, 1);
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

		void close() {
			closeRetired(true);
			if (texture != null) {
				textureView.close();
				texture.close();
				texture = null;
				textureView = null;
			}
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
			// Written first: registering a handle with no texture yet could be drawn empty.
			frameTexture.write(rgba, width, height);
			Minecraft.getInstance().getTextureManager().registerProvider(identifier,
					new ExternalTextureProvider(frameTexture, (id, directory) -> { }));
			return;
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
			// The texture manager does not close external textures.
			old.close();
		}));
	}
}
