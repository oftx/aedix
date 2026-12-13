package io.github.oftx.aedix.client.ui;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.oftx.aedix.client.AedixClientMod;
import io.github.oftx.aedix.core.AedixService;
import io.github.oftx.aedix.core.model.RegionBox;
import io.github.oftx.aedix.core.preview.OffscreenPreviewRenderer;
import io.github.oftx.aedix.core.preview.PreviewCamera;
import io.github.oftx.aedix.core.preview.PreviewCamera.RenderMode;
import io.github.oftx.aedix.core.selection.SelectionState;
import io.github.oftx.aedix.core.terrain.TerrainSnapshot;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * Interactive in-game 3D preview stage for inspecting the Aedix VoxelScene from any orbit angle,
 * with Y-axis slicing, Textured/Clay/Diff modes, terrain toggle, and zero OpenGL state leakage.
 */
public final class PreviewStageScreen extends Screen {

    private static final Identifier STAGE_TEXTURE_ID = Identifier.fromNamespaceAndPath("aedix", "preview_stage");
    private static final int TEX_WIDTH = 640;
    private static final int TEX_HEIGHT = 400;

    private final AedixService service;
    private TerrainSnapshot cachedTerrain;

    private double yawDeg = 45.0;
    private double pitchDeg = 32.0;
    private double zoom = 1.0;
    private double panX = 0.0;
    private double panY = 0.0;
    private String viewLabel = "iso_ne";
    private RenderMode mode = RenderMode.TEXTURED;
    private boolean includeTerrain = true;
    private boolean showPending = true;
    private Integer sliceMaxLocalY = null;

    private DynamicTexture dynamicTexture;
    private boolean dirty = true;
    private long lastSceneMutation = -1L;
    private int lastRenderedVoxels = 0;
    private int lastTerrainVoxels = 0;

    private Button modeButton;
    private Button terrainButton;
    private Button pendingButton;
    private Button sliceButton;

    public PreviewStageScreen() {
        super(Component.literal("Aedix 3D Preview Stage"));
        this.service = AedixClientMod.service();
    }

    @Override
    protected void init() {
        super.init();

        // Sample terrain once around the active scene/origin when opening the screen
        try {
            if (service.isWorldLoaded()) {
                this.cachedTerrain = service.sampleTerrainAroundScene(4);
            }
        } catch (Exception ignored) {
            this.cachedTerrain = null;
        }

        if (this.dynamicTexture == null && this.minecraft != null) {
            NativeImage img = new NativeImage(TEX_WIDTH, TEX_HEIGHT, false);
            this.dynamicTexture = new DynamicTexture(() -> "aedix_preview_stage", img);
            this.minecraft.getTextureManager().register(STAGE_TEXTURE_ID, this.dynamicTexture);
        }

        // Top toolbar: preset camera angles
        int topY = 8;
        int bx = 10;
        addPresetBtn(bx, topY, 38, "Iso", "iso_ne", 45, 32); bx += 42;
        addPresetBtn(bx, topY, 44, "Front", "front", 0, 14); bx += 48;
        addPresetBtn(bx, topY, 40, "Back", "back", 180, 14); bx += 44;
        addPresetBtn(bx, topY, 38, "Left", "left", 90, 14); bx += 42;
        addPresetBtn(bx, topY, 44, "Right", "right", -90, 14); bx += 48;
        addPresetBtn(bx, topY, 36, "Top", "top", 0, 86); bx += 40;

        addRenderableWidget(Button.builder(Component.literal("Reset"), b -> {
            this.yawDeg = 45.0;
            this.pitchDeg = 32.0;
            this.zoom = 1.0;
            this.panX = 0.0;
            this.panY = 0.0;
            this.viewLabel = "iso_ne";
            this.dirty = true;
        }).bounds(bx, topY, 46, 20).build());

        addRenderableWidget(Button.builder(Component.literal("Close"), b -> onClose())
                .bounds(this.width - 58, topY, 48, 20).build());

        // Bottom toolbar: mode, terrain, pending preview, Y-slice
        int botY = this.height - 28;
        int fx = 10;

        this.modeButton = addRenderableWidget(Button.builder(modeLabel(), b -> {
            this.mode = switch (this.mode) {
                case TEXTURED -> RenderMode.CLAY;
                case CLAY -> RenderMode.DIFF;
                case DIFF -> RenderMode.SLOPE;
                case SLOPE -> RenderMode.TEXTURED;
            };
            b.setMessage(modeLabel());
            this.dirty = true;
        }).bounds(fx, botY, 100, 20).build());
        fx += 104;

        this.terrainButton = addRenderableWidget(Button.builder(terrainLabel(), b -> {
            this.includeTerrain = !this.includeTerrain;
            b.setMessage(terrainLabel());
            this.dirty = true;
        }).bounds(fx, botY, 84, 20).build());
        fx += 88;

        this.pendingButton = addRenderableWidget(Button.builder(pendingLabel(), b -> {
            this.showPending = !this.showPending;
            b.setMessage(pendingLabel());
            this.dirty = true;
        }).bounds(fx, botY, 90, 20).build());
        fx += 94;

        addRenderableWidget(Button.builder(Component.literal("Y-"), b -> adjustSlice(-1))
                .bounds(fx, botY, 24, 20).build());
        fx += 26;

        this.sliceButton = addRenderableWidget(Button.builder(sliceLabel(), b -> {
            if (this.sliceMaxLocalY == null) {
                RegionBox r = service.selection().snapshot().region().orElse(null);
                this.sliceMaxLocalY = r != null ? Math.max(0, r.sizeY() / 2) : 8;
            } else {
                this.sliceMaxLocalY = null;
            }
            b.setMessage(sliceLabel());
            this.dirty = true;
        }).bounds(fx, botY, 78, 20).build());
        fx += 80;

        addRenderableWidget(Button.builder(Component.literal("Y+"), b -> adjustSlice(1))
                .bounds(fx, botY, 24, 20).build());

        this.dirty = true;
    }

    private void addPresetBtn(int x, int y, int w, String label, String key, double yaw, double pitch) {
        addRenderableWidget(Button.builder(Component.literal(label), b -> {
            this.viewLabel = key;
            this.yawDeg = yaw;
            this.pitchDeg = pitch;
            this.panX = 0.0;
            this.panY = 0.0;
            this.dirty = true;
        }).bounds(x, y, w, 20).build());
    }

    private void adjustSlice(int delta) {
        RegionBox r = service.selection().snapshot().region().orElse(null);
        int maxY = r != null ? Math.max(0, r.sizeY() - 1) : 64;
        if (this.sliceMaxLocalY == null) {
            this.sliceMaxLocalY = delta < 0 ? maxY : 0;
        } else {
            this.sliceMaxLocalY = Math.max(0, Math.min(maxY, this.sliceMaxLocalY + delta));
        }
        if (this.sliceButton != null) {
            this.sliceButton.setMessage(sliceLabel());
        }
        this.dirty = true;
    }

    private Component modeLabel() {
        return Component.literal("Mode: " + mode.name());
    }

    private Component terrainLabel() {
        return Component.literal("Terrain: " + (includeTerrain ? "ON" : "OFF"));
    }

    private Component pendingLabel() {
        return Component.literal("Preview: " + (showPending ? "ON" : "OFF"));
    }

    private Component sliceLabel() {
        return Component.literal(sliceMaxLocalY == null ? "Slice: ALL" : "Y <= " + sliceMaxLocalY);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        // Dark studio backdrop
        g.fill(0, 0, this.width, this.height, 0xE812161E);

        long currentMutation = service.scene().mutationVersion();
        if (currentMutation != lastSceneMutation) {
            dirty = true;
            lastSceneMutation = currentMutation;
        }

        if (dirty && dynamicTexture != null) {
            refreshTexture();
            dirty = false;
        }

        // Compute centered viewport area between top toolbar and bottom status+toolbar
        int padX = 10;
        int topBar = 34;
        int botBar = 44;
        int availW = Math.max(120, this.width - padX * 2);
        int availH = Math.max(100, this.height - topBar - botBar);

        double aspect = (double) TEX_WIDTH / TEX_HEIGHT;
        int drawW = availW;
        int drawH = (int) Math.round(drawW / aspect);
        if (drawH > availH) {
            drawH = availH;
            drawW = (int) Math.round(drawH * aspect);
        }
        int vx = (this.width - drawW) / 2;
        int vy = topBar + (availH - drawH) / 2;

        g.outline(vx - 1, vy - 1, drawW + 2, drawH + 2, 0xFF475569);
        if (dynamicTexture != null) {
            g.blit(RenderPipelines.GUI_TEXTURED, STAGE_TEXTURE_ID, vx, vy, 0.0f, 0.0f, drawW, drawH, drawW, drawH);
        }

        // Dedicated centered status strip above bottom toolbar so it never overlaps buttons
        String info = String.format("Voxels: %d | Terrain: %d | Drag L:Orbit R:Pan Scroll:Zoom",
                lastRenderedVoxels, lastTerrainVoxels);
        int infoW = this.font.width(info);
        g.text(this.font, info, Math.max(10, (this.width - infoW) / 2), this.height - 40, 0xFFB8C4D8, false);

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    private void refreshTexture() {
        SelectionState sel = service.selection().snapshot();
        RegionBox region = sel.region().orElse(null);

        PreviewCamera cam = new PreviewCamera(
                viewLabel,
                yawDeg,
                pitchDeg,
                zoom,
                panX,
                panY,
                null,
                mode,
                includeTerrain,
                showPending,
                sliceMaxLocalY,
                TEX_WIDTH,
                TEX_HEIGHT
        );

        OffscreenPreviewRenderer.RenderOutput out = OffscreenPreviewRenderer.render(
                service.scene(),
                region,
                service.effectiveOrigin(),
                cachedTerrain,
                service.worldReader(),
                cam,
                false
        );

        this.lastRenderedVoxels = out.renderedVoxels();
        this.lastTerrainVoxels = out.terrainVoxels();

        NativeImage img = dynamicTexture.getPixels();
        if (img != null) {
            int[] pixels = out.argbPixels();
            for (int y = 0; y < TEX_HEIGHT; y++) {
                int row = y * TEX_WIDTH;
                for (int x = 0; x < TEX_WIDTH; x++) {
                    img.setPixel(x, y, pixels[row + x]);
                }
            }
            dynamicTexture.upload();
        }
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (super.mouseDragged(event, dx, dy)) {
            return true;
        }
        if (event.button() == 0) {
            this.yawDeg = (this.yawDeg - dx * 0.65) % 360.0;
            this.pitchDeg = Math.max(-85.0, Math.min(89.0, this.pitchDeg + dy * 0.55));
            this.viewLabel = "orbit";
            this.dirty = true;
            return true;
        }
        if (event.button() == 1) {
            this.panX += dx * 0.6;
            this.panY += dy * 0.6;
            this.dirty = true;
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
            return true;
        }
        double factor = scrollY > 0 ? 1.12 : 0.89;
        this.zoom = Math.max(0.25, Math.min(6.0, this.zoom * factor));
        this.dirty = true;
        return true;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        if (this.dynamicTexture != null) {
            if (this.minecraft != null) {
                this.minecraft.getTextureManager().release(STAGE_TEXTURE_ID);
            }
            this.dynamicTexture.close();
            this.dynamicTexture = null;
        }
        super.onClose();
    }
}
