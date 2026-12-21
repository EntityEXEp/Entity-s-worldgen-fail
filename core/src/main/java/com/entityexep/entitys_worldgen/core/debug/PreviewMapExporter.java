package com.entityexep.entitys_worldgen.core.debug;

import com.entityexep.entitys_worldgen.core.api.HeightRange;
import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.hydrology.HydroTileData;
import com.entityexep.entitys_worldgen.core.hydrology.HydroTileProvider;
import com.entityexep.entitys_worldgen.core.hydrology.HydrologySolver;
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
 * Offline PNG exporter for Phase 2 eroded terrain, 2x2 stitched hydrology tiles (8192 x 8192 blocks),
 * rivers scaling by discharge, highland lakes, waterfalls, mega-landmarks, and tile-seam checks.
 */
@SuppressWarnings("java:S106")
public final class PreviewMapExporter {

    private static final double SUN_X = -0.64;
    private static final double SUN_Y = 0.56;
    private static final double SUN_Z = -0.52;

    private PreviewMapExporter() {
    }

    private record StitchedHydro(
            int size,
            int stepBlocks,
            float[] height,
            float[] flowAccum,
            byte[] waterKind,
            float maxSeamDiff
    ) {
    }

    public static void main(String[] args) throws IOException {
        long seed = args.length >= 1 ? Long.parseLong(args[0]) : 42L;
        Path outDir = Path.of("preview");
        Files.createDirectories(outDir);

        List<WorldPresetConfig> presets = List.of(
                WorldPresetConfig.balancedContinents(),
                WorldPresetConfig.archipelago(),
                WorldPresetConfig.alpineExtremes()
        );

        System.out.printf(Locale.ROOT,
                "Generating Entity's Worldgen Phase 2 hydrology previews (2x2 tiles = 8192x8192 blocks) | seed=%d%n",
                seed);

        for (WorldPresetConfig preset : presets) {
            long startNs = System.nanoTime();
            exportHydroPreset(seed, preset, outDir);
            double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
            System.out.printf(Locale.ROOT, "  -> %s finished in %.1f ms%n", preset.id(), elapsedMs);
        }

        System.out.println("Done! Open *_hydro*.png in: " + outDir.toAbsolutePath());
    }

    private static void exportHydroPreset(long seed, WorldPresetConfig preset, Path outDir) throws IOException {
        HydroTileProvider provider = new HydroTileProvider(seed, preset);
        // Stitch tiles (-1,-1), (0,-1), (-1,0), (0,0) -> full 8192 x 8192 world crossing 4 tile seams!
        HydroTileData t00 = provider.getTile(-1, -1);
        HydroTileData t10 = provider.getTile(0, -1);
        HydroTileData t01 = provider.getTile(-1, 0);
        HydroTileData t11 = provider.getTile(0, 0);

        StitchedHydro stitched = stitch2x2(t00, t10, t01, t11);
        float riverThreshold = HydrologySolver.computeRiverThreshold(preset);
        BufferedImage fullImg = renderHydroImage(stitched, preset.heightRange(), riverThreshold, false);
        ImageIO.write(fullImg, "png", outDir.resolve(preset.id() + "_hydro.png").toFile());

        // Center crop right across the 4-tile seam intersection (4096 x 4096 blocks = 256 x 256 cells).
        BufferedImage seamZoom = renderHydroImage(stitched, preset.heightRange(), riverThreshold, true);
        ImageIO.write(seamZoom, "png", outDir.resolve(preset.id() + "_hydro_seam_zoom.png").toFile());

        printStats(preset.id(), stitched, provider);
    }

    private static StitchedHydro stitch2x2(HydroTileData t00, HydroTileData t10, HydroTileData t01, HydroTileData t11) {
        int core = t00.gridSize;
        int full = core * 2;
        int total = full * full;
        float[] height = new float[total];
        float[] flowAccum = new float[total];
        byte[] waterKind = new byte[total];

        copyTile(t00, height, flowAccum, waterKind, 0, 0, full);
        copyTile(t10, height, flowAccum, waterKind, core, 0, full);
        copyTile(t01, height, flowAccum, waterKind, 0, core, full);
        copyTile(t11, height, flowAccum, waterKind, core, core, full);

        float maxSeam = 0.0f;
        for (int z = 0; z < full; z++) {
            float diff = Math.abs(height[z * full + core] - height[z * full + (core - 1)]);
            if (diff > maxSeam) {
                maxSeam = diff;
            }
        }
        for (int x = 0; x < full; x++) {
            float diff = Math.abs(height[core * full + x] - height[(core - 1) * full + x]);
            if (diff > maxSeam) {
                maxSeam = diff;
            }
        }
        return new StitchedHydro(full, t00.stepBlocks, height, flowAccum, waterKind, maxSeam);
    }

    private static void copyTile(
            HydroTileData src,
            float[] dstH,
            float[] dstF,
            byte[] dstW,
            int offX,
            int offZ,
            int fullSize
    ) {
        int core = src.gridSize;
        for (int z = 0; z < core; z++) {
            int sRow = z * core;
            int dRow = (offZ + z) * fullSize + offX;
            System.arraycopy(src.height, sRow, dstH, dRow, core);
            System.arraycopy(src.flowAccum, sRow, dstF, dRow, core);
            System.arraycopy(src.waterKind, sRow, dstW, dRow, core);
        }
    }

    private static BufferedImage renderHydroImage(
            StitchedHydro grid,
            HeightRange range,
            float riverThreshold,
            boolean seamCrop
    ) {
        int srcSize = grid.size();
        int start = seamCrop ? srcSize / 4 : 0;
        int drawSize = seamCrop ? srcSize / 2 : srcSize;
        BufferedImage img = new BufferedImage(drawSize, drawSize, BufferedImage.TYPE_INT_RGB);
        double sea = range.seaLevel();

        for (int py = 0; py < drawSize; py++) {
            int gz = start + py;
            int zPrev = Math.max(0, gz - 1) * srcSize;
            int zNext = Math.min(srcSize - 1, gz + 1) * srcSize;
            int row = gz * srcSize;
            for (int px = 0; px < drawSize; px++) {
                int gx = start + px;
                int xPrev = Math.max(0, gx - 1);
                int xNext = Math.min(srcSize - 1, gx + 1);
                int idx = row + gx;

                float h = grid.height()[idx];
                byte kind = grid.waterKind()[idx];
                float shade = computeHillshade(
                        grid.height()[row + xPrev],
                        grid.height()[row + xNext],
                        grid.height()[zPrev + gx],
                        grid.height()[zNext + gx],
                        grid.stepBlocks()
                );

                boolean coast = isCoastline(grid.height(), srcSize, gx, gz, sea);
                int baseRgb = hypsometricColor(h, range);
                int rgb = applyShade(baseRgb, shade, coast ? 0x101820 : -1);

                if (kind == HydroTileData.WATER_LAKE) {
                    rgb = applyShade(0x289DB8, 0.72f + 0.28f * shade, -1);
                } else if (kind == HydroTileData.WATER_RIVER) {
                    float qNorm = SeededHash.clamp01((float) (Math.log1p(grid.flowAccum()[idx] - riverThreshold) / 6.5));
                    rgb = lerpRgb(0x3DB2E0, 0x0E5DA8, qNorm);
                } else if (kind == HydroTileData.WATER_WATERFALL) {
                    rgb = 0xFF7B29; // Bright orange highlights waterfall / knickpoint drops.
                }

                img.setRGB(px, py, rgb);
            }
        }
        return img;
    }

    private static void printStats(String presetId, StitchedHydro grid, HydroTileProvider provider) {
        int total = grid.size() * grid.size();
        int ocean = 0;
        int lakes = 0;
        int rivers = 0;
        int falls = 0;
        float maxFlux = 0.0f;

        for (int i = 0; i < total; i++) {
            byte k = grid.waterKind()[i];
            if (k == HydroTileData.WATER_OCEAN) {
                ocean++;
            } else if (k == HydroTileData.WATER_LAKE) {
                lakes++;
            } else if (k == HydroTileData.WATER_RIVER) {
                rivers++;
            } else if (k == HydroTileData.WATER_WATERFALL) {
                falls++;
            }
            if (grid.flowAccum()[i] > maxFlux) {
                maxFlux = grid.flowAccum()[i];
            }
        }

        float[] sorted = Arrays.copyOf(grid.height(), total);
        Arrays.sort(sorted);
        double cacheMb = provider.cache().currentBytes() / (1024.0 * 1024.0);

        System.out.printf(Locale.ROOT,
                "     [%s] ocean=%.1f%% | lakes=%d | rivers=%d | waterfalls=%d | maxQ=%.0f | min=%.1f max=%.1f | seamMaxDiff=%.1f | cache=%.2f MB%n",
                presetId,
                (ocean * 100.0) / total,
                lakes,
                rivers,
                falls,
                maxFlux,
                sorted[0],
                sorted[total - 1],
                grid.maxSeamDiff(),
                cacheMb
        );
    }

    private static boolean isCoastline(float[] heights, int size, int gx, int gz, double sea) {
        boolean centerOcean = heights[gz * size + gx] < sea;
        if (gx + 1 < size && (heights[gz * size + gx + 1] < sea) != centerOcean) {
            return true;
        }
        return gz + 1 < size && (heights[(gz + 1) * size + gx] < sea) != centerOcean;
    }

    private static float computeHillshade(float hLeft, float hRight, float hUp, float hDown, double stepBlocks) {
        double dzdx = (hRight - hLeft) / (2.0 * stepBlocks);
        double dzdz = (hDown - hUp) / (2.0 * stepBlocks);
        double exag = 2.8;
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
            double t = SeededHash.clamp01((sea - h) / Math.max(1.0, (sea - range.minY()) * 0.72));
            if (t < 0.12) {
                return lerpRgb(0x49B6C9, 0x297FB3, t / 0.12);
            }
            if (t < 0.40) {
                return lerpRgb(0x297FB3, 0x1A4F85, (t - 0.12) / 0.28);
            }
            return lerpRgb(0x1A4F85, 0x071329, (t - 0.40) / 0.60);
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