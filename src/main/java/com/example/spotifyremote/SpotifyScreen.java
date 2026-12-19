package com.example.spotifyremote;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Glass now-playing panel (Spotify Free friendly). Pops in at the top, no background blur. */
public class SpotifyScreen extends Screen {
	private static final int W = 288, H = 114, TOP = 8;
	private static final long ANIM_NS = 230_000_000L;

	private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "SpotifyRemote-Cover");
		t.setDaemon(true);
		return t;
	});
	private static Identifier coverId;
	private static String loadedPath = "";
	private static volatile String loadingPath = "";
	private static final AtomicInteger COUNTER = new AtomicInteger();

	private TextFieldWidget field;
	private long openAt = 0, closeAt = 0;
	private boolean closing = false, animDone = false;

	public SpotifyScreen() {
		super(Text.literal("Spotify"));
	}

	@Override
	public boolean shouldPause() { return false; }

	/** No blur and no darkening, the game stays fully visible behind the glass. */
	@Override
	public void renderBackground(DrawContext ctx, int mouseX, int mouseY, float delta) {}

	// ------------------------------------------------------------------ lifecycle
	@Override
	protected void init() {
		NowPlaying.start();
		String old = field != null ? field.getText() : "";
		field = new TextFieldWidget(this.textRenderer, px() + 18, TOP + 84, W - 36, 10, Text.empty());
		field.setDrawsBackground(false);
		field.setMaxLength(64);
		field.setPlaceholder(Text.literal("Search in Spotify, press Enter"));
		field.setText(old);
		this.addSelectableChild(field);
		if (openAt == 0) openAt = System.nanoTime();
	}

	@Override
	public void close() {
		if (closing) return;
		closing = true;
		closeAt = System.nanoTime();
	}

	// ------------------------------------------------------------------ cover
	private static void loadCover(String path) {
		if (path == null || path.isEmpty() || path.equals(loadedPath) || path.equals(loadingPath)) return;
		loadingPath = path;
		IO.execute(() -> {
			try {
				Path p = Path.of(path);
				byte[] bytes = Files.readAllBytes(p);
				NativeImage ni = NativeImage.read(new ByteArrayInputStream(bytes));
				Files.deleteIfExists(p);
				MinecraftClient mc = MinecraftClient.getInstance();
				mc.execute(() -> {
					Identifier id = Identifier.of("spotifyremote", "cover/" + COUNTER.incrementAndGet());
					mc.getTextureManager().registerTexture(id, new NativeImageBackedTexture(ni));
					Identifier old = coverId;
					coverId = id;
					loadedPath = path;
					if (old != null) mc.getTextureManager().destroyTexture(old);
				});
			} catch (Throwable e) {
				SpotifyRemoteClient.LOGGER.warn("Cover load failed: {}", e.toString());
			} finally {
				loadingPath = "";
			}
		});
	}

	// ------------------------------------------------------------------ geometry
	private int px() { return (this.width - W) / 2; }
	private int tx() { return px() + 80; }
	private int btnX(int i) { return tx() + 58 + i * 32; }
	private int btnY() { return TOP + 52; }

	private boolean inCircle(double mx, double my, int x, int y, int size) {
		return Math.hypot(mx - (x + size / 2.0), my - (y + size / 2.0)) <= size / 2.0;
	}

	private boolean inRect(double mx, double my, int x, int y, int w, int h) {
		return mx >= x && mx < x + w && my >= y && my < y + h;
	}

	// ------------------------------------------------------------------ rendering
	private static float easeOutBack(float t) {
		float c1 = 1.70158f, c3 = c1 + 1f, u = t - 1f;
		return 1f + c3 * u * u * u + c1 * u * u;
	}

	@Override
	public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
		long now = System.nanoTime();
		float scale, alpha;
		if (!closing) {
			float p = Math.min(1f, (now - openAt) / (float) ANIM_NS);
			scale = 0.6f + 0.4f * easeOutBack(p);
			alpha = Math.min(1f, p * 1.6f);
			animDone = p >= 1f;
		} else {
			float q = Math.min(1f, (now - closeAt) / (float) ANIM_NS);
			if (q >= 1f) { this.client.setScreen(null); return; }
			scale = 1f - 0.18f * q * q;
			alpha = 1f - q;
			animDone = false;
		}

		Glass.alpha = alpha;
		var m = ctx.getMatrices();
		m.push();
		m.translate(this.width / 2f, TOP, 0f);
		m.scale(scale, scale, 1f);
		m.translate(-this.width / 2f, -TOP, 0f);
		try {
			drawPanel(ctx, mouseX, mouseY, delta);
		} finally {
			m.pop();
			Glass.alpha = 1f;
		}
	}

	private static String fmt(long ms) {
		long s = Math.max(0, ms / 1000);
		return (s / 60) + ":" + String.format("%02d", s % 60);
	}

	private void drawPanel(DrawContext ctx, int mx, int my, float delta) {
		int px = px(), py = TOP, tx = tx();
		boolean ready = animDone && !closing;
		NowPlaying.State s = NowPlaying.get();

		Glass.panel(ctx, px, py, W, H, 14);

		// cover
		Glass.rounded(ctx, px + 10, py + 10, 60, 60, 4, 0x66FFFFFF);
		if (s.active()) loadCover(s.coverPath());
		if (coverId != null && s.active() && s.coverPath().equals(loadedPath) && !loadedPath.isEmpty()) {
			RenderSystem.enableBlend();
			RenderSystem.setShaderColor(1f, 1f, 1f, Glass.alpha);
			ctx.drawTexture(coverId, px + 13, py + 13, 54, 54, 0f, 0f, 128, 128, 128, 128);
			RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
		} else {
			Glass.rounded(ctx, px + 28, py + 28, 24, 24, 12, 0xCC1DB954);
		}

		// title / artist
		String title, artist;
		if (!NowPlaying.supported()) {
			title = "Spotify Remote";
			artist = "Song info needs Windows (buttons still work)";
		} else if (s.active()) {
			title = s.title().isEmpty() ? "Unknown" : s.title();
			artist = s.artist();
		} else {
			title = "Nothing playing";
			artist = "Open Spotify and press play";
		}
		Glass.text(ctx, textRenderer, textRenderer.trimToWidth(title, 198), tx, py + 13, 0xFFFFFF);
		Glass.text(ctx, textRenderer, textRenderer.trimToWidth(artist, 198), tx, py + 26, 0xD3DCE6);

		// progress
		long total = s.endMs();
		long elapsed = s.posMs() + (s.playing() ? System.currentTimeMillis() - s.fetchedAt() : 0);
		elapsed = Math.max(0, Math.min(elapsed, total));
		Glass.rounded(ctx, tx, py + 42, 198, 4, 2, 0x44FFFFFF);
		if (s.active() && total > 0) {
			int fw = Math.max(4, (int) (198L * elapsed / total));
			Glass.rounded(ctx, tx, py + 42, fw, 4, 2, 0xFFFFFFFF);
			Glass.text(ctx, textRenderer, fmt(elapsed), tx, py + 57, 0xD3DCE6);
			String tot = fmt(total);
			Glass.text(ctx, textRenderer, tot, tx + 198 - textRenderer.getWidth(tot), py + 57, 0xD3DCE6);
		}

		// buttons
		int by = btnY();
		for (int i = 0; i < 3; i++) {
			Glass.button(ctx, btnX(i), by, 18, ready && inCircle(mx, my, btnX(i), by, 18));
		}
		int cy = by + 9, c0 = btnX(0) + 9, c1 = btnX(1) + 9, c2 = btnX(2) + 9, wh = 0xFFFFFF;
		Glass.fill(ctx, c0 - 5, cy - 3, c0 - 3, cy + 4, 0xFFFFFFFF);
		Glass.triangleLeft(ctx, c0 + 5, cy, 3, 8, wh);
		if (s.active() && s.playing()) {
			Glass.fill(ctx, c1 - 4, cy - 4, c1 - 2, cy + 5, 0xFFFFFFFF);
			Glass.fill(ctx, c1 + 2, cy - 4, c1 + 4, cy + 5, 0xFFFFFFFF);
		} else {
			Glass.triangleRight(ctx, c1 - 3, cy, 4, 8, wh);
		}
		Glass.triangleRight(ctx, c2 - 5, cy, 3, 8, wh);
		Glass.fill(ctx, c2 + 3, cy - 3, c2 + 5, cy + 4, 0xFFFFFFFF);

		// search box (opens Spotify's own search)
		Glass.rounded(ctx, px + 10, py + 80, W - 20, 17, 8, 0x50FFFFFF);
		Glass.rounded(ctx, px + 11, py + 81, W - 22, 15, 7, 0x3A1C2A3A);
		if (Glass.alpha > 0.95f) field.render(ctx, mx, my, delta);
		Glass.text(ctx, textRenderer, "Enter = search in the Spotify app", px + 12, py + 100, 0xB8C4D2);
	}

	// ------------------------------------------------------------------ input
	private void runSearch() {
		String q = field.getText().trim();
		if (q.isEmpty()) return;
		try {
			String enc = URLEncoder.encode(q, StandardCharsets.UTF_8).replace("+", "%20");
			Util.getOperatingSystem().open(URI.create("spotify:search:" + enc));
			SpotifyRemoteClient.toast("Searching in Spotify...");
		} catch (Exception e) {
			SpotifyRemoteClient.toast("Could not open Spotify");
		}
	}

	@Override
	public boolean mouseClicked(double mx, double my, int button) {
		if (closing || !animDone) return true;
		super.mouseClicked(mx, my, button);
		if (button != 0) return true;
		if (!inRect(mx, my, px(), TOP, W, H)) { close(); return true; }

		MediaControl.Action[] acts = { MediaControl.Action.PREVIOUS, MediaControl.Action.PLAY_PAUSE, MediaControl.Action.NEXT };
		String[] msgs = { "Previous track", "Play / Pause", "Next track" };
		for (int i = 0; i < 3; i++) {
			if (inCircle(mx, my, btnX(i), btnY(), 18)) {
				SpotifyRemoteClient.act(acts[i], msgs[i]);
				return true;
			}
		}
		return true;
	}

	@Override
	public boolean keyPressed(int key, int scan, int mods) {
		if (closing) return true;
		if (key == GLFW.GLFW_KEY_ESCAPE) { close(); return true; }
		boolean typing = field.isFocused();
		if (typing && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER)) {
			runSearch();
			return true;
		}
		if (!typing && SpotifyRemoteClient.openPanel.matchesKey(key, scan)) { close(); return true; }
		return super.keyPressed(key, scan, mods);
	}
}
