package com.entityexep.entitys_worldgen.core.debug;

import com.entityexep.entitys_worldgen.core.api.HeightRange;
import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.biome.BiomeId;
import com.entityexep.entitys_worldgen.core.macro.MacroSample;
import com.entityexep.entitys_worldgen.core.macro.MacroTerrainSampler;
import com.entityexep.entitys_worldgen.core.math.SeededHash;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Standalone offline PNG exporter for inspecting macro terrain shapes (16 km),
 * player-scale vistas (2 km / 4 km), gully erosion before/after comparisons,
 * bathymetry, and tectonic plate geology.
 */
@SuppressWarnings("java:S106")
public final class PreviewMapExporter {

    private static final double SUN_X = -0.64;
    private static final double SUN_Y = 0.56;
    private static final double SUN_Z = -0.52;

    private PreviewMapExporter() {
    }

    private record PreviewGrid(
            int sizePx,
            double step,
            double originX,
            double originZ,
            float[] heights,
            float[] crust,
            float[] convergence,
            float[] divergence,
            float[] geothermal,
            BiomeId[] biomes,
            int oceanCount,
            int mountainCount,
            int volcanicCount,
            int crystalCount
    ) {
    }

    public static void main(String[] args) throws IOException {
        long seed = args.length >= 1 ? Long.parseLong(args[0]) : 42L;
        int sizePx = args.length >= 2 ? Integer.parseInt(args[1]) : 768;
        double spanBlocks = args.length >= 3 ? Double.parseDouble(args[2]) : 16384.0;

        Path outDir = Path.of("preview");
        Files.createDirectories(outDir);

        List<WorldPresetConfig> presets = List.of(
                WorldPresetConfig.balancedContinents(),
                WorldPresetConfig.archipelago(),
                WorldPresetConfig.alpineExtremes()
        );

        System.out.printf(Locale.ROOT,
                "Generating Entity's Worldgen v5 previews (grad-weighted + phasor gullies) | seed=%d | size=%dx%d | span=%.0fx%.0f%n",
                seed, sizePx, sizePx, spanBlocks, spanBlocks);

        for (WorldPresetConfig preset : presets) {
            long startNs = System.nanoTime();
            exportPreset(seed, preset, sizePx, spanBlocks, outDir);
            double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
            System.out.printf(Locale.ROOT, "  -> %s finished in %.1f ms%n", preset.id(), elapsedMs);
        }

        System.out.println("Done! Open the PNG files in: " + outDir.toAbsolutePath());
    }

    public static void exportPreset(
            long seed,
            WorldPresetConfig preset,
            int sizePx,
            double spanBlocks,
            Path outDir
    ) throws IOException {
        double halfSpan = spanBlocks * 0.5;
        PreviewGrid macro = sampleGrid(seed, preset, sizePx, -halfSpan, -halfSpan, spanBlocks);
        renderMacroImages(preset, macro, outDir);
        exportMountainZooms(seed, preset, macro, outDir);
        printStats(preset.id(), macro);
    }

    private static PreviewGrid sampleGrid(
            long seed,
            WorldPresetConfig preset,
            int sizePx,
            double originX,
            double originZ,
            double spanBlocks
    ) {
        MacroTerrainSampler sampler = new MacroTerrainSampler(seed, preset);
        MacroTerrainSampler.Scratch scratch = new MacroTerrainSampler.Scratch();
        double sea = preset.heightRange().seaLevel();
        double step = spanBlocks / sizePx;

        int total = sizePx * sizePx;
        float[] heights = new float[total];
        float[] crust = new float[total];
        float[] conv = new float[total];
        float[] div = new float[total];
        float[] geo = new float[total];
        BiomeId[] biomes = new BiomeId[total];

        int oceanCount = 0;
        int mountainCount = 0;
        int volcanicCount = 0;
        int crystalCount = 0;

        for (int py = 0; py < sizePx; py++) {
            double wz = originZ + py * step;
            int row = py * sizePx;
            for (int px = 0; px < sizePx; px++) {
                double wx = originX + px * step;
                MacroSample s = sampler.sample(wx, wz, scratch);
                int idx = row + px;
                heights[idx] = s.height();
                crust[idx] = s.plateCrust();
                conv[idx] = s.plateConvergence();
                div[idx] = s.plateDivergence();
                geo[idx] = s.geothermalHeat();
                biomes[idx] = s.biome();
                if (s.height() < sea) {
                    oceanCount++;
                } else if (s.height() > sea + 130.0) {
                    mountainCount++;
                }
                if (s.biome() == BiomeId.VOLCANIC_CALDERA) {
                    volcanicCount++;
                } else if (s.biome() == BiomeId.PRISMATIC_CRYSTAL_HOLLOW) {
                    crystalCount++;
                }
            }
        }
        return new PreviewGrid(sizePx, step, originX, originZ, heights, crust, conv, div, geo, biomes,
                oceanCount, mountainCount, volcanicCount, crystalCount);
    }

    private static void renderMacroImages(WorldPresetConfig preset, PreviewGrid grid, Path outDir) throws IOException {
        int sizePx = grid.sizePx();
        HeightRange range = preset.heightRange();
        double sea = range.seaLevel();

        BufferedImage heightImg = new BufferedImage(sizePx, sizePx, BufferedImage.TYPE_INT_RGB);
        BufferedImage biomeImg = new BufferedImage(sizePx, sizePx, BufferedImage.TYPE_INT_RGB);
        BufferedImage bathyImg = new BufferedImage(sizePx, sizePx, BufferedImage.TYPE_INT_RGB);
        BufferedImage tectImg = new BufferedImage(sizePx, sizePx, BufferedImage.TYPE_INT_RGB);

        for (int py = 0; py < sizePx; py++) {
            int yPrev = Math.max(0, py - 1) * sizePx;
            int yNext = Math.min(sizePx - 1, py + 1) * sizePx;
            int row = py * sizePx;
            for (int px = 0; px < sizePx; px++) {
                int xPrev = Math.max(0, px - 1);
                int xNext = Math.min(sizePx - 1, px + 1);
                int idx = row + px;
                float h = grid.heights()[idx];
                float shade = computeHillshade(
                        grid.heights()[row + xPrev],
                        grid.heights()[row + xNext],
                        grid.heights()[yPrev + px],
                        grid.heights()[yNext + px],
                        grid.step()
                );

                boolean coast = isCoastline(grid.heights(), sizePx, px, py, sea);
                heightImg.setRGB(px, py, applyShade(hypsometricColor(h, range), shade, coast ? 0x101820 : -1));
                biomeImg.setRGB(px, py, applyShade(grid.biomes()[idx].previewRgb(), 0.35f + 0.65f * shade, coast ? 0x1A222B : -1));

                int bathyRgb = h < sea ? bathymetryColor(sea - h, sea - range.minY()) : 0x26292E;
                bathyImg.setRGB(px, py, h < sea ? applyShade(bathyRgb, shade, -1) : bathyRgb);

                int tectRgb = tectonicsColor(grid, idx, coast);
                tectImg.setRGB(px, py, applyShade(tectRgb, 0.55f + 0.45f * shade, coast ? 0xF0F4F8 : -1));
            }
        }

        String prefix = preset.id();
        ImageIO.write(heightImg, "png", outDir.resolve(prefix + "_height.png").toFile());
        ImageIO.write(biomeImg, "png", outDir.resolve(prefix + "_biomes.png").toFile());
        ImageIO.write(bathyImg, "png", outDir.resolve(prefix + "_bathymetry.png").toFile());
        ImageIO.write(tectImg, "png", outDir.resolve(prefix + "_tectonics.png").toFile());
    }

    private static void exportMountainZooms(
            long seed,
            WorldPresetConfig preset,
            PreviewGrid macro,
            Path outDir
    ) throws IOException {
        int sizePx = macro.sizePx();
        int bestX = sizePx / 2;
        int bestY = sizePx / 2;
        float bestHeight = -Float.MAX_VALUE;
        for (int py = sizePx / 6; py < (sizePx * 5) / 6; py += 4) {
            int row = py * sizePx;
            for (int px = sizePx / 6; px < (sizePx * 5) / 6; px += 4) {
                float h = macro.heights()[row + px];
                if (h > bestHeight) {
                    bestHeight = h;
                    bestX = px;
                    bestY = py;
                }
            }
        }

        double centerX = macro.originX() + bestX * macro.step();
        double centerZ = macro.originZ() + bestY * macro.step();
        MacroTerrainSampler sampler = new MacroTerrainSampler(seed, preset);
        MacroTerrainSampler.Scratch scratch = new MacroTerrainSampler.Scratch();

        renderHeightZoom(sampler, scratch, preset.heightRange(), centerX, centerZ, 4096.0, 512,
                outDir.resolve(preset.id() + "_zoom4k.png"));
        renderHeightZoom(sampler, scratch, preset.heightRange(), centerX, centerZ, 2048.0, 512,
                outDir.resolve(preset.id() + "_zoom2k.png"));
        renderBeforeAfterZoom(sampler, scratch, preset.heightRange(), centerX, centerZ, 2048.0, 512,
                outDir.resolve(preset.id() + "_before_after.png"));
    }

    private static void renderHeightZoom(
            MacroTerrainSampler sampler,
            MacroTerrainSampler.Scratch scratch,
            HeightRange range,
            double centerX,
            double centerZ,
            double span,
            int pxSize,
            Path target
    ) throws IOException {
        float[] heights = new float[pxSize * pxSize];
        double step = span / pxSize;
        double ox = centerX - span * 0.5;
        double oz = centerZ - span * 0.5;
        sampler.fillHeightGrid(ox, oz, step, pxSize, pxSize, heights, scratch);
        ImageIO.write(shadeHeightGrid(heights, pxSize, step, range), "png", target.toFile());
    }

    private static void renderBeforeAfterZoom(
            MacroTerrainSampler sampler,
            MacroTerrainSampler.Scratch scratch,
            HeightRange range,
            double centerX,
            double centerZ,
            double span,
            int pxSize,
            Path target
    ) throws IOException {
        int total = pxSize * pxSize;
        float[] before = new float[total];
        float[] after = new float[total];
        double step = span / pxSize;
        double ox = centerX - span * 0.5;
        double oz = centerZ - span * 0.5;

        for (int py = 0; py < pxSize; py++) {
            double wz = oz + py * step;
            int row = py * pxSize;
            for (int px = 0; px < pxSize; px++) {
                double wx = ox + px * step;
                before[row + px] = sampler.sampleHeightOnly(wx, wz, false, scratch);
                after[row + px] = sampler.sampleHeightOnly(wx, wz, true, scratch);
            }
        }

        BufferedImage imgBefore = shadeHeightGrid(before, pxSize, step, range);
        BufferedImage imgAfter = shadeHeightGrid(after, pxSize, step, range);
        BufferedImage split = new BufferedImage(pxSize, pxSize, BufferedImage.TYPE_INT_RGB);
        int mid = pxSize / 2;
        for (int py = 0; py < pxSize; py++) {
            for (int px = 0; px < pxSize; px++) {
                if (Math.abs(px - mid) <= 1) {
                    split.setRGB(px, py, 0xE63946);
                } else {
                    split.setRGB(px, py, px < mid ? imgBefore.getRGB(px, py) : imgAfter.getRGB(px, py));
                }
            }
        }
        ImageIO.write(split, "png", target.toFile());
    }

    private static BufferedImage shadeHeightGrid(float[] heights, int sizePx, double step, HeightRange range) {
        double sea = range.seaLevel();
        BufferedImage img = new BufferedImage(sizePx, sizePx, BufferedImage.TYPE_INT_RGB);
        for (int py = 0; py < sizePx; py++) {
            int yPrev = Math.max(0, py - 1) * sizePx;
            int yNext = Math.min(sizePx - 1, py + 1) * sizePx;
            int row = py * sizePx;
            for (int px = 0; px < sizePx; px++) {
                int xPrev = Math.max(0, px - 1);
                int xNext = Math.min(sizePx - 1, px + 1);
                int idx = row + px;
                float shade = computeHillshade(
                        heights[row + xPrev],
                        heights[row + xNext],
                        heights[yPrev + px],
                        heights[yNext + px],
                        step
                );
                boolean coast = isCoastline(heights, sizePx, px, py, sea);
                img.setRGB(px, py, applyShade(hypsometricColor(heights[idx], range), shade, coast ? 0x101820 : -1));
            }
        }
        return img;
    }

    private static int tectonicsColor(PreviewGrid grid, int idx, boolean coast) {
        if (coast) {
            return 0xF0F4F8;
        }
        int base = lerpRgb(0x16324F, 0x4E6B47, grid.crust()[idx]);
        float c = SeededHash.clamp01(grid.convergence()[idx] * 1.4f);
        float d = SeededHash.clamp01(grid.divergence()[idx] * 1.4f);
        float g = SeededHash.clamp01(grid.geothermal()[idx]);
        int col = lerpRgb(base, 0xC93A2B, c * 0.85);
        col = lerpRgb(col, 0x29A9C7, d * 0.70);
        return lerpRgb(col, 0xFFBC2E, Math.pow(g, 1.35) * 0.90);
    }

    private static void printStats(String presetId, PreviewGrid grid) {
        int sizePx = grid.sizePx();
        int total = sizePx * sizePx;
        float[] sorted = Arrays.copyOf(grid.heights(), total);
        Arrays.sort(sorted);

        float maxOceanJump = 0.0f;
        for (int py = 0; py < sizePx; py++) {
            int row = py * sizePx;
            for (int px = 0; px < sizePx - 1; px++) {
                float a = grid.heights()[row + px];
                float b = grid.heights()[row + px + 1];
                if (a < 55.0f && b < 55.0f) {
                    maxOceanJump = Math.max(maxOceanJump, Math.abs(b - a));
                }
            }
        }

        System.out.printf(Locale.ROOT,
                "     [%s] ocean=%.1f%% | >193y=%.1f%% | volc=%.2f%% | crys=%.2f%% | min=%.1f p50=%.1f p90=%.1f p99=%.1f max=%.1f | maxOceanDiff=%.1f%n",
                presetId,
                (grid.oceanCount() * 100.0) / total,
                (grid.mountainCount() * 100.0) / total,
                (grid.volcanicCount() * 100.0) / total,
                (grid.crystalCount() * 100.0) / total,
                sorted[0],
                sorted[total / 2],
                sorted[(int) (total * 0.90)],
                sorted[(int) (total * 0.99)],
                sorted[total - 1],
                maxOceanJump
        );
    }

    private static boolean isCoastline(float[] heights, int sizePx, int px, int py, double sea) {
        boolean centerOcean = heights[py * sizePx + px] < sea;
        if (px + 1 < sizePx && (heights[py * sizePx + px + 1] < sea) != centerOcean) {
            return true;
        }
        return py + 1 < sizePx && (heights[(py + 1) * sizePx + px] < sea) != centerOcean;
    }

    private static float computeHillshade(float hLeft, float hRight, float hUp, float hDown, double stepBlocks) {
        double dzdx = (hRight - hLeft) / (2.0 * stepBlocks);
        double dzdz = (hDown - hUp) / (2.0 * stepBlocks);
        double exag = 3.2;
        double nx = -dzdx * exag;
        double ny = 1.0;
        double nz = -dzdz * exag;
        double invLen = 1.0 / Math.sqrt(nx * nx + ny * ny + nz * nz);
        double dot = (nx * SUN_X + ny * SUN_Y + nz * SUN_Z) * invLen;
        return (float) Math.clamp(0.42 + Math.max(0.0, dot) * 0.72, 0.35, 1.15);
    }

    private static int hypsometricColor(float h, HeightRange range) {
        double sea = range.seaLevel();
        if (h < sea) {
            return bathymetryColor(sea - h, sea - range.minY());
        }
        double t = SeededHash.clamp01((h - sea) / Math.max(1.0, range.maxBlockY() - sea));
        if (t < 0.02) {
            return lerpRgb(0xD8C99B, 0x7BB05B, t / 0.02);
        }
        if (t < 0.16) {
            return lerpRgb(0x7BB05B, 0x457A3D, (t - 0.02) / 0.14);
        }
        if (t < 0.36) {
            return lerpRgb(0x457A3D, 0x8F8A5A, (t - 0.16) / 0.20);
        }
        if (t < 0.56) {
            return lerpRgb(0x8F8A5A, 0x7C7A78, (t - 0.36) / 0.20);
        }
        if (t < 0.72) {
            return lerpRgb(0x7C7A78, 0xC6CFD6, (t - 0.56) / 0.16);
        }
        return lerpRgb(0xC6CFD6, 0xF5F8FB, (t - 0.72) / 0.28);
    }

    private static int bathymetryColor(double depth, double maxDepthSpan) {
        double t = SeededHash.clamp01(depth / Math.max(1.0, maxDepthSpan * 0.72));
        if (t < 0.10) {
            return lerpRgb(0x49B6C9, 0x297FB3, t / 0.10);
        }
        if (t < 0.35) {
            return lerpRgb(0x297FB3, 0x1A4F85, (t - 0.10) / 0.25);
        }
        if (t < 0.70) {
            return lerpRgb(0x1A4F85, 0x0F2D57, (t - 0.35) / 0.35);
        }
        return lerpRgb(0x0F2D57, 0x071329, (t - 0.70) / 0.30);
    }

    private static int lerpRgb(int c0, int c1, double t) {
        double k = SeededHash.clamp01(t);
        int r = (int) Math.round(SeededHash.lerp((c0 >> 16) & 0xFF, (c1 >> 16) & 0xFF, k));
        int g = (int) Math.round(SeededHash.lerp((c0 >> 8) & 0xFF, (c1 >> 8) & 0xFF, k));
        int b = (int) Math.round(SeededHash.lerp(c0 & 0xFF, c1 & 0xFF, k));
        return (r << 16) | (g << 8) | b;
    }

    private static int applyShade(int rgb, float shade, int overrideRgb) {
        if (overrideRgb >= 0) {
            return overrideRgb;
        }
        int r = Math.clamp(Math.round(((rgb >> 16) & 0xFF) * shade), 0, 255);
        int g = Math.clamp(Math.round(((rgb >> 8) & 0xFF) * shade), 0, 255);
        int b = Math.clamp(Math.round((rgb & 0xFF) * shade), 0, 255);
        return (r << 16) | (g << 8) | b;
    }
}