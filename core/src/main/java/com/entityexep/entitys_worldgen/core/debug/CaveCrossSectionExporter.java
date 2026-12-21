package com.entityexep.entitys_worldgen.core.debug;

import com.entityexep.entitys_worldgen.core.api.HeightRange;
import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.cave.CaveSample;
import com.entityexep.entitys_worldgen.core.cave.CaveType;
import com.entityexep.entitys_worldgen.core.cave.GeologicalCaveSampler;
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
 * Offline 2D PNG vertical cross-section exporter for Speleogenesis v2.1.
 * Benchmarks the hoisted column requiredCover overload and right-aligns telemetry headers.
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
    private static final int RGB_AIR_CORE = 0x101318;

    private enum SkinMode {
        GEOLOGICAL,
        SPLIT_ICE_SANDSTONE
    }

    private record PanelSpec(
            String title,
            int sliceZ,
            int minDrawY,
            int maxDrawY,
            float surfaceY,
            float continentalness,
            float convergence,
            float transform,
            float geothermal,
            RockProvince province,
            byte waterKind,
            SkinMode skinMode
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

        int karstZ = findRichKarstZ(extSampler);
        int magmaZ = findActiveMagmaPocketZ(extSampler);

        List<PanelSpec> panels = List.of(
                new PanelSpec("1. KARST_RIVER (keyhole + aquifer, surf=110, z=" + karstZ + ")",
                        karstZ, -128, 128, 110.0f, 0.45f, 0.20f, 0.20f, 0.05f,
                        RockProvince.LIMESTONE_KARST, HydroTileData.WATER_DRY, SkinMode.GEOLOGICAL),
                new PanelSpec("2. MOUNTAIN_CATHEDRAL (30-65m halls + pillars, surf=290)",
                        128, -128, 304, 290.0f, 0.55f, 0.60f, 0.40f, 0.05f,
                        RockProvince.GRANITE_SHIELD, HydroTileData.WATER_DRY, SkinMode.GEOLOGICAL),
                new PanelSpec("3. TECTONIC_GALLERY (multi-level + fissures, surf=120)",
                        128, -128, 136, 120.0f, 0.42f, 0.75f, 0.65f, 0.05f,
                        RockProvince.GRANITE_SHIELD, HydroTileData.WATER_DRY, SkinMode.GEOLOGICAL),
                new PanelSpec("4. FLOODED_GROTTO (flank-margin + cap -46..-40, surf=35)",
                        128, -128, 74, 35.0f, -0.40f, 0.20f, 0.20f, 0.05f,
                        RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_OCEAN, SkinMode.GEOLOGICAL),
                new PanelSpec("5. VOLCANIC_MAGMA (pyroducts + bowl, surf=120, z=" + magmaZ + ")",
                        magmaZ, -128, 136, 120.0f, 0.45f, 0.25f, 0.20f, 0.88f,
                        RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_DRY, SkinMode.GEOLOGICAL),
                new PanelSpec("6. SKINS: GLACIAL_ICE (L,220) | SANDSTONE_SLOT (R,120)",
                        128, -128, 236, 120.0f, 0.45f, 0.78f, 0.70f, 0.05f,
                        RockProvince.SEDIMENTARY_BASIN, HydroTileData.WATER_DRY, SkinMode.SPLIT_ICE_SANDSTONE)
        );

        System.out.printf(Locale.ROOT,
                "Generating Speleogenesis v2.1 cross-section previews (64 chunks = %d blocks wide) | seed=%d%n",
                WIDTH_BLOCKS, seed);

        renderOverviewSheet(extSampler, extConfig.heightRange(), panels, outDir.resolve("caves_cross_sections.png"));
        renderDetailZoomSheet(extSampler, liteSampler, liteConfig.heightRange(), magmaZ, outDir.resolve("caves_detail_zoom.png"));

        System.out.println("Done! Open caves_cross_sections.png and caves_detail_zoom.png in: " + outDir.toAbsolutePath());
    }

    private static void renderOverviewSheet(
            GeologicalCaveSampler sampler,
            HeightRange range,
            List<PanelSpec> panels,
            Path outPath
    ) throws IOException {
        int totalWidth = PAD_LEFT + WIDTH_BLOCKS + PAD_RIGHT;
        int totalHeight = GAP_Y;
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
                int panelH = PAD_TOP + (spec.maxDrawY - spec.minDrawY + 1) + PAD_BOTTOM;
                drawGridPanel(g, sampler, range, spec, curY, panelH);
                curY += panelH + GAP_Y;
            }
        } finally {
            g.dispose();
        }
        ImageIO.write(sheet, "png", outPath.toFile());
    }

    private static void drawGridPanel(
            Graphics2D g,
            GeologicalCaveSampler sampler,
            HeightRange range,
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

        int solidBlocks = 0;
        int airBlocks = 0;
        int waterBlocks = 0;
        int lavaBlocks = 0;
        int bedrockViolations = 0;
        int coverViolations = 0;
        long totalNs = 0L;

        int minY = range.minY();
        int sea = range.seaLevel();
        int localZ = Math.floorMod(spec.sliceZ, 16);
        int chunkMinZ = spec.sliceZ - localZ;

        for (int c = 0; c < CHUNKS_WIDE; c++) {
            int chunkMinX = c * 16;
            boolean useIce = spec.skinMode == SkinMode.SPLIT_ICE_SANDSTONE && chunkMinX < WIDTH_BLOCKS / 2;
            populateChunkContext(chunkCtx, spec, useIce);

            long t0 = System.nanoTime();
            sampler.fillChunkGrid(chunkMinX, chunkMinZ, chunkCtx, grid);

            for (int lx = 0; lx < 16; lx++) {
                int wx = chunkMinX + lx;
                GeologicalCaveSampler.ColumnContext col = chunkCtx.column(lx >> 2, localZ >> 2);
                int reqCover = sampler.requiredCoverBlocks(wx, spec.sliceZ, col);

                for (int wy = spec.minDrawY; wy <= spec.maxDrawY; wy++) {
                    int py = spec.maxDrawY - wy;
                    if (wy > col.surfaceHeight) {
                        img.setRGB(wx, py, (spec.waterKind == HydroTileData.WATER_OCEAN && wy <= sea) ? RGB_OCEAN : RGB_SKY);
                        continue;
                    }
                    // Hoisted reqCover matches EwgChunkGenerator#fillFromNoise hot-path contract.
                    sampler.sampleBlock(lx, wy, localZ, reqCover, col, grid, sample);
                    if (sample.isCarved()) {
                        if (wy <= minY + GeologicalCaveSampler.BEDROCK_PROTECT_MARGIN) {
                            bedrockViolations++;
                        }
                        if (wy > col.surfaceHeight - reqCover) {
                            coverViolations++;
                        }
                        if (sample.fillKind == CaveSample.FILL_WATER) {
                            waterBlocks++;
                        } else if (sample.fillKind == CaveSample.FILL_LAVA) {
                            lavaBlocks++;
                        } else {
                            airBlocks++;
                        }
                        img.setRGB(wx, py, shadeCarved(sample, wy, useIce, spec.skinMode));
                    } else {
                        solidBlocks++;
                        img.setRGB(wx, py, shadeSolid(wy, minY, col, useIce, spec.skinMode));
                    }
                }
            }
            totalNs += (System.nanoTime() - t0);
        }

        applyRimHighlight(img, spec.skinMode);
        g.drawImage(img, plotX, plotY, null);

        drawAxesAndGuides(g, plotX, plotY, WIDTH_BLOCKS, plotH, spec.minDrawY, spec.maxDrawY, sea);
        drawHeaderAndStats(g, spec, topY, plotX, WIDTH_BLOCKS, totalNs, solidBlocks, airBlocks, waterBlocks, lavaBlocks,
                bedrockViolations, coverViolations);
    }

    private static void renderDetailZoomSheet(
            GeologicalCaveSampler extSampler,
            GeologicalCaveSampler liteSampler,
            HeightRange liteRange,
            int magmaZ,
            Path outPath
    ) throws IOException {
        int scale = 3;
        int leftW = 240;
        int leftH = 200;
        int rightW = 240;
        int rightH = 196;
        int panelH = Math.max(leftH, rightH) * scale;
        int totalW = PAD_LEFT + leftW * scale + 28 + PAD_LEFT + rightW * scale + PAD_RIGHT;
        int totalH = PAD_TOP + panelH + PAD_BOTTOM + 24;

        BufferedImage sheet = new BufferedImage(totalW, totalH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = sheet.createGraphics();
        try {
            g.setColor(new Color(0x181B20));
            g.fillRect(0, 0, totalW, totalH);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            BufferedImage entImg = renderAlignedEntranceSlice(extSampler, leftW, leftH, -64);
            int lx = PAD_LEFT;
            int ly = PAD_TOP + 12;
            g.drawImage(entImg, lx, ly, leftW * scale, leftH * scale, null);
            drawAxesAndGuides(g, lx, ly, leftW * scale, leftH * scale, -64, -64 + leftH - 1, 63);
            g.setColor(new Color(0xE6EDF3));
            g.setFont(new Font(Font.MONOSPACED, Font.BOLD, 13));
            g.drawString("A. Entrance Shaft Aligned Slice (1x1 exact, 3x zoom -> karst aquifer)", lx, 22);

            BufferedImage liteImg = renderVanillaLiteSlice(liteSampler, liteRange, rightW, rightH, -64, magmaZ);
            int rx = PAD_LEFT + leftW * scale + 28 + PAD_LEFT;
            int ry = PAD_TOP + 12;
            g.drawImage(liteImg, rx, ry, rightW * scale, rightH * scale, null);
            drawAxesAndGuides(g, rx, ry, rightW * scale, rightH * scale, -64, -64 + rightH - 1, 63);
            g.setColor(new Color(0xE6EDF3));
            g.setFont(new Font(Font.MONOSPACED, Font.BOLD, 13));
            g.drawString("B. vanilla_height_lite (-64..319) Volcanic + Bedrock -58 (3x zoom)", rx, 22);

            drawLegend(g, PAD_LEFT, totalH - 10);
        } finally {
            g.dispose();
        }
        ImageIO.write(sheet, "png", outPath.toFile());
    }

    private static BufferedImage renderAlignedEntranceSlice(
            GeologicalCaveSampler sampler,
            int width,
            int height,
            int minDrawY
    ) {
        GeologicalCaveSampler.ColumnContext karst = makeColumn(120.0f, 0.45f, 0.20f, 0.20f, 0.05f,
                RockProvince.LIMESTONE_KARST, HydroTileData.WATER_DRY);

        int mouthX = 0;
        int mouthZ = 0;
        float bestOpen = -1.0f;
        for (int wz = -1000; wz <= 1000; wz += 4) {
            for (int wx = -1000; wx <= 1000; wx += 4) {
                float op = sampler.surfaceEntranceOpenness(wx, wz, karst);
                if (op > bestOpen) {
                    bestOpen = op;
                    mouthX = wx;
                    mouthZ = wz;
                }
            }
        }

        // Measure drift direction near y=56 where the shaft has exited its straight upper mouth collar.
        CaveSample sample = new CaveSample();
        double sumDx = 0.0;
        double sumDz = 0.0;
        int hits = 0;
        for (int dz = -44; dz <= 44; dz += 2) {
            for (int dx = -44; dx <= 44; dx += 2) {
                sampler.samplePoint(mouthX + dx, 56, mouthZ + dz, karst, sample);
                if (sample.isCarved()) {
                    sumDx += dx;
                    sumDz += dz;
                    hits++;
                }
            }
        }
        double dirX = 1.0;
        double dirZ = 0.0;
        if (hits > 0) {
            double len = Math.sqrt(sumDx * sumDx + sumDz * sumDz);
            if (len > 1e-3) {
                dirX = sumDx / len;
                dirZ = sumDz / len;
            }
        }

        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int maxDrawY = minDrawY + height - 1;
        for (int px = 0; px < width; px++) {
            int s = px - width / 3;
            int wx = (int) Math.round(mouthX + s * dirX);
            int wz = (int) Math.round(mouthZ + s * dirZ);
            for (int wy = minDrawY; wy <= maxDrawY; wy++) {
                int py = maxDrawY - wy;
                if (wy > karst.surfaceHeight) {
                    img.setRGB(px, py, RGB_SKY);
                    continue;
                }
                sampler.samplePoint(wx, wy, wz, karst, sample);
                if (sample.isCarved()) {
                    img.setRGB(px, py, shadeCarved(sample, wy, false, SkinMode.GEOLOGICAL));
                } else {
                    img.setRGB(px, py, shadeSolid(wy, -128, karst, false, SkinMode.GEOLOGICAL));
                }
            }
        }
        return img;
    }

    private static BufferedImage renderVanillaLiteSlice(
            GeologicalCaveSampler liteSampler,
            HeightRange liteRange,
            int width,
            int height,
            int minDrawY,
            int sliceZ
    ) {
        GeologicalCaveSampler.ColumnContext volc = makeColumn(120.0f, 0.45f, 0.25f, 0.20f, 0.90f,
                RockProvince.BASALT_VOLCANIC, HydroTileData.WATER_DRY);
        CaveSample sample = new CaveSample();
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int maxDrawY = minDrawY + height - 1;
        int minY = liteRange.minY();

        for (int px = 0; px < width; px++) {
            int wx = px * 2;
            for (int wy = minDrawY; wy <= maxDrawY; wy++) {
                int py = maxDrawY - wy;
                if (wy > volc.surfaceHeight) {
                    img.setRGB(px, py, RGB_SKY);
                    continue;
                }
                liteSampler.samplePoint(wx, wy, sliceZ, volc, sample);
                if (sample.isCarved()) {
                    img.setRGB(px, py, shadeCarved(sample, wy, false, SkinMode.GEOLOGICAL));
                } else {
                    img.setRGB(px, py, shadeSolid(wy, minY, volc, false, SkinMode.GEOLOGICAL));
                }
            }
        }
        return img;
    }

    private static int findRichKarstZ(GeologicalCaveSampler sampler) {
        GeologicalCaveSampler.ColumnContext karst = makeColumn(110.0f, 0.45f, 0.20f, 0.20f, 0.05f,
                RockProvince.LIMESTONE_KARST, HydroTileData.WATER_DRY);
        CaveSample sample = new CaveSample();
        int bestZ = 128;
        int bestWater = -1;
        for (int wz = 0; wz <= 512; wz += 16) {
            int water = 0;
            for (int wx = 0; wx < WIDTH_BLOCKS; wx += 16) {
                for (int wy = 16; wy <= 34; wy += 4) {
                    sampler.samplePoint(wx, wy, wz, karst, sample);
                    if (sample.type == CaveType.KARST_RIVER && sample.fillKind == CaveSample.FILL_WATER) {
                        water++;
                    }
                }
            }
            if (water > bestWater) {
                bestWater = water;
                bestZ = wz;
            }
        }
        return bestZ;
    }

    private static int findActiveMagmaPocketZ(GeologicalCaveSampler sampler) {
        for (int wz = -220; wz <= 440; wz += 12) {
            for (int wx = 64; wx < WIDTH_BLOCKS - 64; wx += 24) {
                if (sampler.magmaPocketLavaYAt(wx, wz, 120.0f) != Integer.MIN_VALUE) {
                    return wz;
                }
            }
        }
        return 128;
    }

    private static void populateChunkContext(
            GeologicalCaveSampler.ChunkCaveContext chunkCtx,
            PanelSpec spec,
            boolean useIce
    ) {
        for (int gz = 0; gz < GeologicalCaveSampler.GRID_XZ; gz++) {
            for (int gx = 0; gx < GeologicalCaveSampler.GRID_XZ; gx++) {
                GeologicalCaveSampler.ColumnContext dst = chunkCtx.column(gx, gz);
                dst.surfaceHeight = useIce ? 220.0f : spec.surfaceY;
                dst.continentalness = spec.continentalness;
                dst.plateConvergence = spec.convergence;
                dst.plateTransform = spec.transform;
                dst.geothermalHeat = spec.geothermal;
                dst.waterKind = spec.waterKind;
                dst.nearSurfaceWater = spec.waterKind != HydroTileData.WATER_DRY;
                dst.setFromDiscreteProvince(useIce ? RockProvince.GRANITE_SHIELD : spec.province);
            }
        }
    }

    private static GeologicalCaveSampler.ColumnContext makeColumn(
            float surfaceY,
            float cont,
            float conv,
            float transform,
            float geo,
            RockProvince province,
            byte waterKind
    ) {
        GeologicalCaveSampler.ColumnContext ctx = new GeologicalCaveSampler.ColumnContext();
        ctx.surfaceHeight = surfaceY;
        ctx.continentalness = cont;
        ctx.plateConvergence = conv;
        ctx.plateTransform = transform;
        ctx.geothermalHeat = geo;
        ctx.waterKind = waterKind;
        ctx.nearSurfaceWater = waterKind != HydroTileData.WATER_DRY;
        ctx.setFromDiscreteProvince(province);
        return ctx;
    }

    private static int shadeCarved(CaveSample sample, int wy, boolean useIce, SkinMode skinMode) {
        if (sample.fillKind == CaveSample.FILL_LAVA) {
            return RGB_LAVA;
        }
        if (sample.fillKind == CaveSample.FILL_WATER) {
            return useIce ? 0x3AC2F0 : RGB_WATER;
        }
        if (skinMode == SkinMode.SPLIT_ICE_SANDSTONE) {
            return useIce ? 0x13283A : 0x26160C;
        }
        int tint = sample.type.previewRgb();
        int r = (((RGB_AIR_CORE >> 16) & 0xFF) * 3 + ((tint >> 16) & 0xFF)) / 4;
        int gr = (((RGB_AIR_CORE >> 8) & 0xFF) * 3 + ((tint >> 8) & 0xFF)) / 4;
        int b = ((RGB_AIR_CORE & 0xFF) * 3 + (tint & 0xFF)) / 4;
        if (wy <= GeologicalCaveSampler.GLOBAL_LAVA_Y + 4 && wy > GeologicalCaveSampler.GLOBAL_LAVA_Y) {
            r = Math.min(255, r + 35);
        }
        return (r << 16) | (gr << 8) | b;
    }

    private static int shadeSolid(
            int wy,
            int minY,
            GeologicalCaveSampler.ColumnContext col,
            boolean useIce,
            SkinMode skinMode
    ) {
        if (wy <= minY + GeologicalCaveSampler.BEDROCK_PROTECT_MARGIN) {
            return RGB_BEDROCK;
        }
        if (wy > col.surfaceHeight - 3.0f) {
            if (useIce) {
                return 0xEDF4FA;
            }
            if (skinMode == SkinMode.SPLIT_ICE_SANDSTONE) {
                return 0xDEC089;
            }
            return col.waterKind == HydroTileData.WATER_OCEAN ? 0x9C9372 : 0x5C9447;
        }
        if (useIce) {
            if (wy > col.surfaceHeight - 48.0f) {
                return ((wy & 15) < 5) ? 0x9AD8F5 : 0x76B7DC;
            }
            return wy <= 0 ? 0x3D4552 : 0x566475;
        }
        if (skinMode == SkinMode.SPLIT_ICE_SANDSTONE) {
            if (wy > 8) {
                int band = Math.floorMod(wy, 24);
                if (band < 6) {
                    return 0xB5603E;
                }
                return band < 15 ? 0xC98D57 : 0xDEC089;
            }
            return 0x454348;
        }
        if (wy <= -6) {
            return ((wy & 15) < 2) ? 0x333742 : 0x3B404C;
        }
        int base = rockProvinceColor(col);
        int strata = Math.floorMod(wy, 16) < 3 ? -8 : 0;
        int r = Math.clamp(((base >> 16) & 0xFF) + strata, 0, 255);
        int gr = Math.clamp(((base >> 8) & 0xFF) + strata, 0, 255);
        int b = Math.clamp((base & 0xFF) + strata, 0, 255);
        return (r << 16) | (gr << 8) | b;
    }

    private static int rockProvinceColor(GeologicalCaveSampler.ColumnContext col) {
        if (col.karstWeight > 0.5f) {
            return 0x959992;
        }
        if (col.basaltWeight > 0.5f) {
            return 0x4E4A52;
        }
        if (col.sedimentaryWeight > 0.5f) {
            return 0xA88E68;
        }
        return 0x767A82;
    }

    private static void applyRimHighlight(BufferedImage img, SkinMode skinMode) {
        int w = img.getWidth();
        int h = img.getHeight();
        int[] src = img.getRGB(0, 0, w, h, null, 0, w);
        for (int y = 1; y < h - 1; y++) {
            int row = y * w;
            for (int x = 1; x < w - 1; x++) {
                int c = src[row + x];
                if (!isDarkCarved(c)) {
                    continue;
                }
                boolean edge = !isDarkCarved(src[row + x - 1])
                        || !isDarkCarved(src[row + x + 1])
                        || !isDarkCarved(src[row - w + x])
                        || !isDarkCarved(src[row + w + x]);
                if (edge) {
                    if (skinMode == SkinMode.SPLIT_ICE_SANDSTONE) {
                        img.setRGB(x, y, x < w / 2 ? 0x9EE5FF : 0xF2B26B);
                    } else {
                        img.setRGB(x, y, brighten(c, 55));
                    }
                }
            }
        }
    }

    private static boolean isDarkCarved(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int gr = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        return r < 85 && gr < 85 && b < 85 && !(r == 0x16 && gr == 0x16 && b == 0x1A);
    }

    private static int brighten(int rgb, int delta) {
        int r = Math.min(255, ((rgb >> 16) & 0xFF) + delta);
        int gr = Math.min(255, ((rgb >> 8) & 0xFF) + delta);
        int b = Math.min(255, (rgb & 0xFF) + delta);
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
            int seaLevel
    ) {
        double scaleY = plotH / (double) (maxDrawY - minDrawY + 1);
        g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 10));
        g.setStroke(new BasicStroke(1.0f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_BEVEL, 0, new float[]{4, 4}, 0));

        int[] ticks = {-128, -54, 0, seaLevel, 120, 200, 290};
        for (int yVal : ticks) {
            if (yVal < minDrawY || yVal > maxDrawY) {
                continue;
            }
            int sy = plotY + (int) Math.round((maxDrawY - yVal) * scaleY);
            if (yVal == GeologicalCaveSampler.GLOBAL_LAVA_Y) {
                g.setColor(new Color(0xFF, 0x68, 0x18, 150));
            } else if (yVal == seaLevel) {
                g.setColor(new Color(0x38, 0xC6, 0xFF, 150));
            } else {
                g.setColor(new Color(0xFF, 0xFF, 0xFF, 55));
            }
            g.drawLine(plotX, sy, plotX + plotW - 1, sy);
            g.setColor(new Color(0xC9D1D9));
            g.drawString(String.valueOf(yVal), plotX - 34, sy + 4);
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
            int solid,
            int air,
            int water,
            int lava,
            int bedrockViol,
            int coverViol
    ) {
        int total = Math.max(1, solid + air + water + lava);
        double airPct = (air * 100.0) / total;
        double waterPct = (water * 100.0) / total;
        double lavaPct = (lava * 100.0) / total;
        double msPerChunk = (totalNs / 1_000_000.0) / CHUNKS_WIDE;

        String stats = String.format(Locale.ROOT,
                "air=%.1f%% | water=%.1f%% | lava=%.1f%% | bViol=%d cViol=%d | %.2f ms/ch",
                airPct, waterPct, lavaPct, bedrockViol, coverViol, msPerChunk);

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
        g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        int[] colors = {RGB_WATER, RGB_LAVA, RGB_BEDROCK, 0x3DB2E0, 0xC9A25D, 0x8C96A6};
        String[] labels = {"Water", "Lava (-54 / pocket)", "Bedrock guard", "Karst", "Cathedral", "Tectonic"};
        int cx = x;
        for (int i = 0; i < colors.length; i++) {
            g.setColor(new Color(colors[i]));
            g.fillRect(cx, y - 9, 10, 10);
            g.setColor(new Color(0xC9D1D9));
            g.drawString(labels[i], cx + 14, y);
            cx += 18 + labels[i].length() * 8 + 16;
        }
    }
}