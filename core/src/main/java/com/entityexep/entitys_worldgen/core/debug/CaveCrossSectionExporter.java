package com.entityexep.entitys_worldgen.core.debug;

import com.entityexep.entitys_worldgen.core.api.HeightRange;
import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.cave.CaveSample;
import com.entityexep.entitys_worldgen.core.cave.CaveType;
import com.entityexep.entitys_worldgen.core.cave.GeologicalCaveSampler;
import com.entityexep.entitys_worldgen.core.cave.OceanVentField;
import com.entityexep.entitys_worldgen.core.hydrology.HydroTileData;
import com.entityexep.entitys_worldgen.core.macro.RockProvince;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Offline 2D PNG diagnostic exporter for Speleogenesis v5.2 + OceanVentField:
 * - caves_v5_overview.png: 4 stitched 64-chunk vertical cross-sections including hillside H_hill & ocean vents
 * - caves_v5_horizontal.png: top-down 1024x1024 slices at y=+30 (H0) and y=-40 (H1 w/ Hypogene Maze)
 */
@SuppressWarnings("java:S106")
public final class CaveCrossSectionExporter {

    private static final int CHUNKS_WIDE = 64;
    private static final int WIDTH_BLOCKS = CHUNKS_WIDE * 16;
    private static final int PAD_LEFT = 54;
    private static final int PAD_RIGHT = 16;
    private static final int PAD_TOP = 26;
    private static final int PAD_BOTTOM = 18;
    private static final int GAP_Y = 12;

    private static final int RGB_SKY = 0xB8D0E4;
    private static final int RGB_OCEAN = 0x1D5E96;
    private static final int RGB_BEDROCK = 0x16161A;
    private static final int RGB_WATER = 0x2FA8EE;
    private static final int RGB_LAVA = 0xFF6818;

    private record PanelSpec(
            String title,
            int sliceZ,
            int minDrawY,
            int maxDrawY,
            float surfaceY,
            float continentalness,
            float surfaceTemp,
            float surfaceMoist,
            RockProvince province,
            byte waterKind,
            boolean useLite
    ) {
    }

    private CaveCrossSectionExporter() {
    }

    public static void main(String[] args) throws IOException {
        long seed = args.length >= 1 ? Long.parseLong(args[0]) : 42L;
        Path outDir = Path.of("preview");
        Files.createDirectories(outDir);

        WorldPresetConfig extConfig = WorldPresetConfig.balancedContinents();
        WorldPresetConfig liteConfig = WorldPresetConfig.vanillaHeightLite();
        GeologicalCaveSampler extSampler = new GeologicalCaveSampler(seed, extConfig);
        GeologicalCaveSampler liteSampler = new GeologicalCaveSampler(seed, liteConfig);
        OceanVentField ventField = new OceanVentField(seed, extConfig.heightRange().seaLevel());

        int oceanVentZ = findActiveVentZ(ventField);

        List<PanelSpec> panels = List.of(
                new PanelSpec("1. LAND MULTI-HORIZON + HILLSIDE H_hill (organic pinch-and-swell, surf=135)",
                        128, -256, 145, 135.0f, 0.35f, 0.50f, 0.50f,
                        RockProvince.GRANITE_SHIELD, HydroTileData.WATER_DRY, false),
                new PanelSpec("2. GLACIAL SUMMIT + MOUNTAIN CATHEDRALS (surfTemp=0.10, surf=290)",
                        128, -256, 304, 290.0f, 0.55f, 0.10f, 0.55f,
                        RockProvince.GRANITE_SHIELD, HydroTileData.WATER_DRY, false),
                new PanelSpec("3. OCEAN FLOODED_GROTTO + BLACK SMOKERS/LOST CITY (surf=20, z=" + oceanVentZ + ")",
                        oceanVentZ, -256, 74, 20.0f, -0.40f, 0.50f, 0.50f,
                        RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_OCEAN, false),
                new PanelSpec("4. vanilla_height_lite (-64..319, lava=-54, surf=120)",
                        128, -64, 132, 120.0f, 0.40f, 0.50f, 0.50f,
                        RockProvince.GRANITE_SHIELD, HydroTileData.WATER_DRY, true)
        );

        System.out.printf(Locale.ROOT,
                "Generating Speleogenesis v5.2 previews (64 chunks = %d blocks wide) | seed=%d%n",
                WIDTH_BLOCKS, seed);

        renderOverviewSheet(extSampler, extConfig.heightRange(), liteSampler, liteConfig.heightRange(),
                ventField, panels, outDir.resolve("caves_v5_overview.png"));
        renderHorizontalSheet(extSampler, outDir.resolve("caves_v5_horizontal.png"));

        System.out.println("Done! Open caves_v5_overview.png and caves_v5_horizontal.png in: " + outDir.toAbsolutePath());
    }

    private static int findActiveVentZ(OceanVentField vents) {
        OceanVentField.Sample sample = new OceanVentField.Sample();
        for (int wz = -280; wz <= 560; wz += 4) {
            for (int wx = 40; wx < WIDTH_BLOCKS - 40; wx += 8) {
                vents.sampleColumn(wx, wz, 20, 0.45f, 0.35f, 0.50f, sample);
                if (sample.inChimney) {
                    return wz;
                }
            }
        }
        return 128;
    }

    @SuppressWarnings("java:S107")
    private static void renderOverviewSheet(
            GeologicalCaveSampler extSampler,
            HeightRange extRange,
            GeologicalCaveSampler liteSampler,
            HeightRange liteRange,
            OceanVentField ventField,
            List<PanelSpec> panels,
            Path outPath
    ) throws IOException {
        int totalWidth = PAD_LEFT + WIDTH_BLOCKS + PAD_RIGHT;
        int totalHeight = GAP_Y + 26;
        for (PanelSpec p : panels) {
            totalHeight += PAD_TOP + (p.maxDrawY - p.minDrawY + 1) + PAD_BOTTOM + GAP_Y;
        }

        BufferedImage sheet = new BufferedImage(totalWidth, totalHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = sheet.createGraphics();
        try {
            g.setColor(new Color(0x181B20));
            g.fillRect(0, 0, totalWidth, totalHeight);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            int curY = GAP_Y;
            for (PanelSpec spec : panels) {
                GeologicalCaveSampler s = spec.useLite ? liteSampler : extSampler;
                HeightRange r = spec.useLite ? liteRange : extRange;
                int panelH = PAD_TOP + (spec.maxDrawY - spec.minDrawY + 1) + PAD_BOTTOM;
                drawVerticalPanel(g, s, r, ventField, spec, curY, panelH);
                curY += panelH + GAP_Y;
            }
            drawLegend(g, PAD_LEFT, totalHeight - 10);
        } finally {
            g.dispose();
        }
        ImageIO.write(sheet, "png", outPath.toFile());
    }

    @SuppressWarnings("java:S107")
    private static void drawVerticalPanel(
            Graphics2D g,
            GeologicalCaveSampler sampler,
            HeightRange range,
            OceanVentField ventField,
            PanelSpec spec,
            int topY,
            int panelH
    ) {
        int plotX = PAD_LEFT;
        int plotY = topY + PAD_TOP;
        int plotH = spec.maxDrawY - spec.minDrawY + 1;

        g.setColor(new Color(0x22262E));
        g.fillRect(8, topY, PAD_LEFT + WIDTH_BLOCKS + PAD_RIGHT - 16, panelH);

        BufferedImage img = new BufferedImage(WIDTH_BLOCKS, plotH, BufferedImage.TYPE_INT_RGB);
        GeologicalCaveSampler.ChunkCaveGrid grid = new GeologicalCaveSampler.ChunkCaveGrid(range);
        GeologicalCaveSampler.ChunkCaveContext chunkCtx = new GeologicalCaveSampler.ChunkCaveContext();
        CaveSample sample = new CaveSample();
        OceanVentField.Sample vent = new OceanVentField.Sample();

        long solid = 0L;
        long air = 0L;
        long water = 0L;
        long lava = 0L;
        int bViol = 0;
        int cViol = 0;
        long totalNs = 0L;

        int minY = range.minY();
        int sea = range.seaLevel();
        int lavaY = sampler.globalLavaY();
        int localZ = Math.floorMod(spec.sliceZ, 16);
        int chunkMinZ = spec.sliceZ - localZ;
        boolean isOceanPanel = spec.waterKind == HydroTileData.WATER_OCEAN;

        for (int c = 0; c < CHUNKS_WIDE; c++) {
            int chunkMinX = c * 16;
            populateChunkContext(chunkCtx, spec);

            long t0 = System.nanoTime();
            sampler.fillChunkGrid(chunkMinX, chunkMinZ, chunkCtx, grid);

            for (int lx = 0; lx < 16; lx++) {
                int wx = chunkMinX + lx;
                GeologicalCaveSampler.ColumnContext col = chunkCtx.column(lx >> 2, localZ >> 2);
                int reqCover = sampler.requiredCoverBlocks(wx, spec.sliceZ, col);

                if (isOceanPanel) {
                    ventField.sampleColumn(wx, spec.sliceZ, Math.round(col.surfaceHeight), 0.45f, 0.35f, 0.50f, vent);
                } else {
                    vent.reset(Math.round(col.surfaceHeight));
                }

                for (int wy = spec.minDrawY; wy <= spec.maxDrawY; wy++) {
                    int py = spec.maxDrawY - wy;
                    if (wy > vent.effectiveSurfaceY) {
                        if (isOceanPanel && vent.inChimney && wy <= vent.chimneyTopY) {
                            img.setRGB(wx, py, shadeVentPixel(vent, wy));
                            solid++;
                        } else {
                            img.setRGB(wx, py, (isOceanPanel && wy <= sea) ? RGB_OCEAN : RGB_SKY);
                        }
                        continue;
                    }
                    if (wy <= minY + GeologicalCaveSampler.BEDROCK_PROTECT_MARGIN) {
                        img.setRGB(wx, py, RGB_BEDROCK);
                        solid++;
                        continue;
                    }
                    sampler.sampleBlock(lx, wy, localZ, reqCover, col, grid, sample);
                    if (sample.isCarved()) {
                        if (wy <= minY + GeologicalCaveSampler.BEDROCK_PROTECT_MARGIN) {
                            bViol++;
                        }
                        if (wy > col.surfaceHeight - reqCover) {
                            cViol++;
                        }
                        if (sample.fillKind == CaveSample.FILL_WATER) {
                            water++;
                            img.setRGB(wx, py, RGB_WATER);
                        } else if (sample.fillKind == CaveSample.FILL_LAVA) {
                            lava++;
                            img.setRGB(wx, py, RGB_LAVA);
                        } else {
                            air++;
                            img.setRGB(wx, py, dimColor(sample.type.previewRgb(), 0.25));
                        }
                    } else {
                        solid++;
                        if (sample.nearVoid && sample.type != CaveType.NONE) {
                            img.setRGB(wx, py, sample.type.previewRgb());
                        } else {
                            img.setRGB(wx, py, wy <= -6 ? 0x353A46 : 0x626770);
                        }
                    }
                }
            }
            totalNs += (System.nanoTime() - t0);
        }

        g.drawImage(img, plotX, plotY, null);
        drawAxesAndGuides(g, plotX, plotY, WIDTH_BLOCKS, plotH, spec.minDrawY, spec.maxDrawY, sea, lavaY);
        drawHeaderAndStats(g, spec, topY, plotX, WIDTH_BLOCKS, totalNs, solid, air, water, lava, bViol, cViol);
    }

    private static int shadeVentPixel(OceanVentField.Sample vent, int wy) {
        if (vent.kind == OceanVentField.FeatureKind.BLACK_SMOKER) {
            if (vent.inThroat && wy >= vent.throatFloorY) {
                return RGB_OCEAN;
            }
            return (vent.inThroat && wy == vent.throatFloorY - 1) ? 0xFF7B29 : 0x302C34;
        }
        return vent.hasLostCityFlange(wy) ? 0xF5F3EA : 0xD6D2C4;
    }

    private static void renderHorizontalSheet(GeologicalCaveSampler sampler, Path outPath) throws IOException {
        int size = 512;
        int gap = 28;
        int totalW = 24 + size + gap + size + 24;
        int totalH = 38 + size + 36;

        BufferedImage sheet = new BufferedImage(totalW, totalH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = sheet.createGraphics();
        try {
            g.setColor(new Color(0x181B20));
            g.fillRect(0, 0, totalW, totalH);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            BufferedImage topImg = renderHorizontalSlice(sampler, 30, size);
            BufferedImage midImg = renderHorizontalSlice(sampler, -40, size);

            g.drawImage(topImg, 24, 34, null);
            g.drawImage(midImg, 24 + size + gap, 34, null);

            g.setColor(new Color(0xE6EDF3));
            g.setFont(new Font(Font.MONOSPACED, Font.BOLD, 13));
            g.drawString("A. Top-Down 1024x1024 @ y=+30 (Horizon H0: Karst, Canyons, Cenotes)", 24, 22);
            g.drawString("B. Top-Down 1024x1024 @ y=-40 (Horizon H1: Hypogene Maze, Pyroducts)", 24 + size + gap, 22);

            drawLegend(g, 24, totalH - 12);
        } finally {
            g.dispose();
        }
        ImageIO.write(sheet, "png", outPath.toFile());
    }

    private static BufferedImage renderHorizontalSlice(GeologicalCaveSampler sampler, int wy, int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        GeologicalCaveSampler.ColumnContext col = new GeologicalCaveSampler.ColumnContext();
        col.surfaceHeight = 135.0f;
        col.surfaceSlope = 0.25f;
        col.continentalness = 0.35f;
        col.surfaceTemp = 0.50f;
        col.surfaceMoist = 0.50f;
        col.plateConvergence = 0.55f;
        col.plateTransform = 0.45f;
        col.setFromDiscreteProvince(RockProvince.GRANITE_SHIELD);
        CaveSample sample = new CaveSample();

        for (int pz = 0; pz < size; pz++) {
            int wz = (pz - size / 2) * 2;
            for (int px = 0; px < size; px++) {
                int wx = (px - size / 2) * 2;
                sampler.samplePoint(wx, wy, wz, col, sample);
                if (sample.fillKind == CaveSample.FILL_WATER) {
                    img.setRGB(px, pz, RGB_WATER);
                } else if (sample.fillKind == CaveSample.FILL_LAVA) {
                    img.setRGB(px, pz, RGB_LAVA);
                } else if (sample.isCarved()) {
                    img.setRGB(px, pz, sample.type.previewRgb());
                } else if (sample.nearVoid) {
                    img.setRGB(px, pz, dimColor(sample.type.previewRgb(), 0.58));
                } else {
                    CaveType region = sampler.caveBiomeAt(wx, wy, wz, col);
                    img.setRGB(px, pz, dimColor(region.previewRgb(), 0.16));
                }
            }
        }
        return img;
    }

    private static void populateChunkContext(GeologicalCaveSampler.ChunkCaveContext chunkCtx, PanelSpec spec) {
        for (int gz = 0; gz < GeologicalCaveSampler.GRID_XZ; gz++) {
            for (int gx = 0; gx < GeologicalCaveSampler.GRID_XZ; gx++) {
                GeologicalCaveSampler.ColumnContext dst = chunkCtx.column(gx, gz);
                dst.surfaceHeight = spec.surfaceY;
                dst.surfaceSlope = 0.25f;
                dst.continentalness = spec.continentalness;
                dst.surfaceTemp = spec.surfaceTemp;
                dst.surfaceMoist = spec.surfaceMoist;
                dst.plateConvergence = 0.55f;
                dst.plateTransform = 0.45f;
                dst.geothermalHeat = spec.province == RockProvince.BASALT_VOLCANIC ? 0.65f : 0.05f;
                dst.waterKind = spec.waterKind;
                dst.nearSurfaceWater = spec.waterKind != HydroTileData.WATER_DRY;
                dst.setFromDiscreteProvince(spec.province);
            }
        }
    }

    private static int dimColor(int rgb, double factor) {
        int r = Math.clamp((int) Math.round(((rgb >> 16) & 0xFF) * factor), 0, 255);
        int gr = Math.clamp((int) Math.round(((rgb >> 8) & 0xFF) * factor), 0, 255);
        int b = Math.clamp((int) Math.round((rgb & 0xFF) * factor), 0, 255);
        return (r << 16) | (gr << 8) | b;
    }

    @SuppressWarnings("java:S107")
    private static void drawAxesAndGuides(
            Graphics2D g,
            int plotX,
            int plotY,
            int plotW,
            int plotH,
            int minDrawY,
            int maxDrawY,
            int seaLevel,
            int lavaY
    ) {
        double scaleY = plotH / (double) (maxDrawY - minDrawY + 1);
        g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 10));
        g.setStroke(new BasicStroke(1.0f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_BEVEL, 0, new float[]{4, 4}, 0));

        int[] ticks = {-256, -202, -130, -45, -54, 0, 28, seaLevel, 135, 200, 290};
        for (int yVal : ticks) {
            if (yVal < minDrawY || yVal > maxDrawY) {
                continue;
            }
            int sy = plotY + (int) Math.round((maxDrawY - yVal) * scaleY);
            if (yVal == lavaY) {
                g.setColor(new Color(0xFF, 0x68, 0x18, 175));
            } else if (yVal == seaLevel) {
                g.setColor(new Color(0x38, 0xC6, 0xFF, 150));
            } else {
                g.setColor(new Color(0xFF, 0xFF, 0xFF, 48));
            }
            g.drawLine(plotX, sy, plotX + plotW - 1, sy);
            g.setColor(new Color(0xC9D1D9));
            g.drawString(String.valueOf(yVal), plotX - 38, sy + 4);
        }

        g.setStroke(new BasicStroke(1.0f));
        g.setColor(new Color(0x444C56));
        g.drawRect(plotX, plotY, plotW, plotH);
    }

    @SuppressWarnings("java:S107")
    private static void drawHeaderAndStats(
            Graphics2D g,
            PanelSpec spec,
            int topY,
            int plotX,
            int plotW,
            long totalNs,
            long solid,
            long air,
            long water,
            long lava,
            int bViol,
            int cViol
    ) {
        long total = Math.max(1L, solid + air + water + lava);
        String stats = String.format(Locale.ROOT,
                "air=%.1f%% | water=%.1f%% | lava=%.1f%% | bViol=%d cViol=%d | %.2f ms/ch",
                (air * 100.0) / total, (water * 100.0) / total, (lava * 100.0) / total,
                bViol, cViol, (totalNs / 1_000_000.0) / CHUNKS_WIDE);

        g.setFont(new Font(Font.MONOSPACED, Font.BOLD, 12));
        g.setColor(new Color(0xE6EDF3));
        g.drawString(spec.title, plotX, topY + 17);

        g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        g.setColor(new Color(0x9BA7B4));
        int statsW = g.getFontMetrics().stringWidth(stats);
        g.drawString(stats, plotX + plotW - statsW, topY + 17);

        System.out.printf(Locale.ROOT, "  [%s] %s%n", spec.title.substring(0, 18).trim(), stats);
    }

    private static void drawLegend(Graphics2D g, int x, int y) {
        g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 10));
        CaveType[] types = {
                CaveType.KARST_RIVER, CaveType.HYPOGENE_MAZE, CaveType.SANDSTONE_CANYON,
                CaveType.LUSH_CENOTE, CaveType.GRAND_CATHEDRAL, CaveType.GLACIAL_CONDUIT,
                CaveType.TECTONIC_FISSURE, CaveType.VOLCANIC_PYRODUCT, CaveType.FLOODED_GROTTO
        };
        String[] shortNames = {"Karst", "Maze", "Sandstone", "Lush", "Cathedral", "Glacial", "Tectonic", "Volcanic", "Ocean"};
        int cx = x;
        for (int i = 0; i < types.length; i++) {
            g.setColor(new Color(types[i].previewRgb()));
            g.fillRect(cx, y - 8, 9, 9);
            g.setColor(new Color(0xC9D1D9));
            g.drawString(shortNames[i], cx + 12, y);
            cx += 16 + shortNames[i].length() * 6 + 12;
        }
    }
}