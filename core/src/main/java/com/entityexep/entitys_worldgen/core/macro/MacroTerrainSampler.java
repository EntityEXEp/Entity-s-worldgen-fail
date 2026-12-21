package com.entityexep.entitys_worldgen.core.macro;

import com.entityexep.entitys_worldgen.core.api.HeightRange;
import com.entityexep.entitys_worldgen.core.api.WorldPresetConfig;
import com.entityexep.entitys_worldgen.core.biome.BiomeId;
import com.entityexep.entitys_worldgen.core.erosion.GullyErosionFilter;
import com.entityexep.entitys_worldgen.core.math.CellularNoise;
import com.entityexep.entitys_worldgen.core.math.SeededHash;
import com.entityexep.entitys_worldgen.core.math.SimplexNoise;
import com.entityexep.entitys_worldgen.core.math.SimplexNoise.FractalSpec;
import com.entityexep.entitys_worldgen.core.math.SimplexNoise.GradResult;

/**
 * Terrain Engine v5.4 (Balanced Continents Polish):
 * Broadens plains, meadows, and playable valleys (~80% of continental area),
 * widens foothill piedmont aprons so mountain ranges rise organically instead of
 * ending abruptly, and keeps dramatic deep oceans and rare mega-landmarks.
 */
public final class MacroTerrainSampler {

    private final long worldSeed;
    private final WorldPresetConfig config;
    private final HeightRange range;
    private final TectonicPlateField tectonics;
    private final GullyErosionFilter gullyFilter;

    private final long seedContFbm;
    private final long seedCoastFbm;
    private final long seedIslandCluster;
    private final long seedPassMod;
    private final long seedOldRange;
    private final long seedMassif;
    private final long seedRidge;
    private final long seedPlains;
    private final long seedDetail;
    private final long seedTemp;
    private final long seedMoist;
    private final long seedVolcanicClump;
    private final long seedCrystal;
    private final long seedCrystalShape;

    private final FractalSpec specContFbm;
    private final FractalSpec specCoastFbm;
    private final FractalSpec specIslandCluster;
    private final FractalSpec specPassMod;
    private final FractalSpec specOldRange;
    private final FractalSpec specMassif;
    private final FractalSpec specRidge;
    private final FractalSpec specPlains;
    private final FractalSpec specDetail;
    private final FractalSpec specClimate;
    private final FractalSpec specAnomalyShape;

    private final double archipelagoFactor;
    private final double landBias;
    private final double availableAbove;
    private final double availableBelow;

    public MacroTerrainSampler(long worldSeed, WorldPresetConfig config) {
        this.worldSeed = worldSeed;
        this.config = config;
        this.range = config.heightRange();

        double contScale = config.continentScaleBlocks();
        double mtnScale = config.mountainScaleBlocks();
        this.archipelagoFactor = SeededHash.smoothstep(0.42, 0.26, config.landFraction());

        double contProb = Math.clamp(0.18 + (config.landFraction() - 0.12) * 0.72, 0.24, 0.72);
        double plateSize = contScale * (archipelagoFactor < 0.5 ? 2.65 : 3.30);
        this.tectonics = new TectonicPlateField(worldSeed, plateSize, contProb);
        this.gullyFilter = new GullyErosionFilter(worldSeed);

        this.seedContFbm = SeededHash.deriveSeed(worldSeed, 5001L);
        this.seedCoastFbm = SeededHash.deriveSeed(worldSeed, 5002L);
        this.seedIslandCluster = SeededHash.deriveSeed(worldSeed, 5014L);
        this.seedPassMod = SeededHash.deriveSeed(worldSeed, 5003L);
        this.seedOldRange = SeededHash.deriveSeed(worldSeed, 5004L);
        this.seedMassif = SeededHash.deriveSeed(worldSeed, 5005L);
        this.seedRidge = SeededHash.deriveSeed(worldSeed, 5006L);
        this.seedPlains = SeededHash.deriveSeed(worldSeed, 5007L);
        this.seedDetail = SeededHash.deriveSeed(worldSeed, 5008L);
        this.seedTemp = SeededHash.deriveSeed(worldSeed, 5009L);
        this.seedMoist = SeededHash.deriveSeed(worldSeed, 5010L);
        this.seedVolcanicClump = SeededHash.deriveSeed(worldSeed, 5011L);
        this.seedCrystal = SeededHash.deriveSeed(worldSeed, 5012L);
        this.seedCrystalShape = SeededHash.deriveSeed(worldSeed, 5013L);

        this.specContFbm = FractalSpec.fbm(5, 1.0 / (contScale * 1.25), 2.04, 0.50);
        this.specCoastFbm = FractalSpec.fbm(3, 1.0 / (contScale * 0.38), 2.05, 0.44);
        this.specIslandCluster = FractalSpec.fbm(3, 1.0 / (contScale * 0.55), 2.02, 0.45);
        this.specPassMod = FractalSpec.fbm(3, 1.0 / (mtnScale * 2.20), 2.05, 0.50);
        this.specOldRange = FractalSpec.fbm(3, 1.0 / (mtnScale * 2.50), 2.05, 0.48);
        this.specMassif = FractalSpec.fbm(4, 1.0 / (mtnScale * 1.15), 2.04, 0.45);
        this.specRidge = new FractalSpec(4, 1.0 / (mtnScale * 0.85), 2.02, 0.45, Math.min(1.42, config.ridgeSharpness()));
        this.specPlains = FractalSpec.fbm(4, 1.0 / 920.0, 2.03, 0.45);
        this.specDetail = FractalSpec.fbm(3, 1.0 / 240.0, 2.04, 0.42);
        this.specClimate = FractalSpec.fbm(3, 1.0 / config.temperatureScaleBlocks(), 2.04, 0.48);
        this.specAnomalyShape = FractalSpec.fbm(2, 1.0 / 520.0, 2.0, 0.50);

        this.landBias = (config.landFraction() - 0.50) * 0.38 - 0.02;
        this.availableAbove = (range.maxBlockY() - 12.0) - range.seaLevel();
        this.availableBelow = range.seaLevel() - (range.minY() + 18.0);
    }

    public long worldSeed() {
        return worldSeed;
    }

    public WorldPresetConfig config() {
        return config;
    }

    public static final class Scratch {
        final TectonicPlateField.Scratch plates = new TectonicPlateField.Scratch();
        final CellularNoise.CellResult cell = new CellularNoise.CellResult();
        final GradResult gradTmp = new GradResult();
        final GradResult massifGrad = new GradResult();
        final GradResult ridgeGrad = new GradResult();
        final GradResult plainsGrad = new GradResult();
        final GullyErosionFilter.Scratch gully = new GullyErosionFilter.Scratch();
    }

    public void fillHeightGrid(
            double originX,
            double originZ,
            double stepBlocks,
            int width,
            int depth,
            float[] outHeights,
            Scratch scratch
    ) {
        for (int gz = 0; gz < depth; gz++) {
            double wz = originZ + gz * stepBlocks;
            int row = gz * width;
            for (int gx = 0; gx < width; gx++) {
                double wx = originX + gx * stepBlocks;
                outHeights[row + gx] = sampleHeightOnly(wx, wz, config.modules().erosionEnabled(), scratch);
            }
        }
    }

    public float sampleHeightOnly(double worldX, double worldZ, boolean applyGullies, Scratch scratch) {
        tectonics.sampleInto(worldX, worldZ, scratch.plates);
        TectonicPlateField.Scratch p = scratch.plates;

        double contFbm = SimplexNoise.fbm2D(worldX, worldZ, seedContFbm, specContFbm);
        double coastFbm = SimplexNoise.fbm2D(worldX, worldZ, seedCoastFbm, specCoastFbm);
        double continentalness = evaluateContinentalness(worldX, worldZ, p, contFbm, coastFbm);

        double passMod = 0.30 + 0.70 * (SimplexNoise.fbm2D(worldX, worldZ, seedPassMod, specPassMod) * 0.5 + 0.5);
        double oldRange = SeededHash.smoothstep(0.46, 0.80, SimplexNoise.fbm2D(worldX, worldZ, seedOldRange, specOldRange) * 0.5 + 0.5) * 0.55;
        double uplift = Math.clamp((p.continentCollision * 1.10 + p.subductionArc * 1.00 + oldRange) * passMod, 0.0, 1.30);
        // Smoother, rarer mountain belts leave ~80% of continents as sweeping plains, valleys, and rolling hills.
        double belt = SeededHash.smootherstep(0.36, 0.86, uplift) * SeededHash.smootherstep(0.05, 0.28, continentalness);

        double detail = SimplexNoise.fbm2D(worldX, worldZ, seedDetail, specDetail);
        double sea = range.seaLevel();
        double oceanOffset = evaluateOceanOffset(p, continentalness, passMod, detail);
        double landOffset = evaluateLandOffset(worldX, worldZ, p, continentalness, uplift, belt, detail, applyGullies, scratch);
        return (float) combineAndShapeHeight(sea, continentalness, oceanOffset, landOffset);
    }

    public MacroSample sample(double worldX, double worldZ) {
        return sample(worldX, worldZ, new Scratch());
    }

    public MacroSample sample(double worldX, double worldZ, Scratch scratch) {
        tectonics.sampleInto(worldX, worldZ, scratch.plates);
        TectonicPlateField.Scratch p = scratch.plates;

        double contFbm = SimplexNoise.fbm2D(worldX, worldZ, seedContFbm, specContFbm);
        double coastFbm = SimplexNoise.fbm2D(worldX, worldZ, seedCoastFbm, specCoastFbm);
        double continentalness = evaluateContinentalness(worldX, worldZ, p, contFbm, coastFbm);

        double passMod = 0.30 + 0.70 * (SimplexNoise.fbm2D(worldX, worldZ, seedPassMod, specPassMod) * 0.5 + 0.5);
        double oldRange = SeededHash.smoothstep(0.46, 0.80, SimplexNoise.fbm2D(worldX, worldZ, seedOldRange, specOldRange) * 0.5 + 0.5) * 0.55;
        double uplift = Math.clamp((p.continentCollision * 1.10 + p.subductionArc * 1.00 + oldRange) * passMod, 0.0, 1.30);
        double belt = SeededHash.smootherstep(0.36, 0.86, uplift) * SeededHash.smootherstep(0.05, 0.28, continentalness);

        double detail = SimplexNoise.fbm2D(worldX, worldZ, seedDetail, specDetail);
        double sea = range.seaLevel();
        double oceanOffset = evaluateOceanOffset(p, continentalness, passMod, detail);
        double landOffset = evaluateLandOffset(
                worldX, worldZ, p, continentalness, uplift, belt, detail, config.modules().erosionEnabled(), scratch
        );
        double height = combineAndShapeHeight(sea, continentalness, oceanOffset, landOffset);

        double oceanDepth = Math.max(0.0, sea - height);
        double elevRatio = Math.max(0.0, (height - sea) / Math.max(1.0, availableAbove));
        double temperature = sampleTemperature(worldX, worldZ, elevRatio);
        double moisture = sampleMoisture(worldX, worldZ);

        double volcanicMask = evaluateVolcanicMask(worldX, worldZ, p, height, sea);
        double crystalMask = evaluateCrystalMask(worldX, worldZ, continentalness, elevRatio, scratch);
        BiomeId biome = selectBiome(height, sea, oceanDepth, belt, temperature, moisture, volcanicMask, crystalMask);

        return new MacroSample(
                (float) height,
                (float) continentalness,
                (float) belt,
                (float) scratch.ridgeGrad.value,
                (float) oceanDepth,
                (float) temperature,
                (float) moisture,
                (float) p.crust,
                (float) p.convergence,
                (float) p.divergence,
                (float) p.transform,
                (float) p.geothermalHeat,
                (float) volcanicMask,
                (float) crystalMask,
                p.rockProvince,
                biome
        );
    }

    private double evaluateContinentalness(
            double worldX,
            double worldZ,
            TectonicPlateField.Scratch p,
            double contFbm,
            double coastFbm
    ) {
        double cont = contFbm * 0.72 + (p.crust - 0.48) * 0.40 + coastFbm * 0.12 + landBias;
        if (archipelagoFactor > 0.0) {
            double cluster = SimplexNoise.fbm2D(worldX, worldZ, seedIslandCluster, specIslandCluster) * 0.5 + 0.5;
            double islandLift = Math.pow(cluster, 1.55) * 0.34;
            double arcOffset = p.geothermalHeat * 0.22 + p.subductionArc * 0.18 + islandLift - 0.20;
            cont += archipelagoFactor * arcOffset;
        }
        return cont;
    }

    private double evaluateOceanOffset(
            TectonicPlateField.Scratch p,
            double continentalness,
            double passMod,
            double detail
    ) {
        double d = Math.max(0.0, -continentalness);
        double depthScale = config.oceanDepthScale() * (availableBelow / 173.0);

        double shelf = SeededHash.smoothstep(0.0, 0.14, d) * 16.0;
        double slopeDrop = SeededHash.smoothstep(0.10, 0.36, d) * 58.0;
        double abyss = SeededHash.smoothstep(0.30, 0.72, d) * 42.0;

        double trenchAmp = 88.0 * (1.0 - 0.30 * archipelagoFactor);
        double trench = p.subductionTrench * SeededHash.smoothstep(0.08, 0.28, d) * passMod * trenchAmp;
        double midOceanRidge = p.divergence * SeededHash.smoothstep(0.14, 0.45, d) * passMod * 42.0;

        double raw = -(shelf + slopeDrop + abyss + trench - midOceanRidge) * depthScale + detail * 2.6;
        return Math.min(-0.4, raw);
    }

    @SuppressWarnings("java:S107")
    private double evaluateLandOffset(
            double worldX,
            double worldZ,
            TectonicPlateField.Scratch p,
            double continentalness,
            double uplift,
            double belt,
            double detail,
            boolean applyGullies,
            Scratch scratch
    ) {
        double c = Math.max(0.0, continentalness);
        double heightScale = config.mountainHeightScale() * (availableAbove / 436.0);
        double inland = SeededHash.smootherstep(0.0, 0.26, c);
        double interior = SeededHash.smootherstep(0.16, 0.62, c);

        double damping = 0.56 + 0.30 * config.erosionStrength();
        SimplexNoise.erodedFbm2D(worldX, worldZ, seedPlains, specPlains, damping, scratch.gradTmp, scratch.plainsGrad);
        SimplexNoise.erodedFbm2D(worldX, worldZ, seedMassif, specMassif, damping * 1.15, scratch.gradTmp, scratch.massifGrad);
        SimplexNoise.erodedRidged2D(worldX, worldZ, seedRidge, specRidge, damping, scratch.gradTmp, scratch.ridgeGrad);

        double plainsVal = scratch.plainsGrad.value * 0.5 + 0.5;
        double massifVal = SeededHash.clamp01(Math.abs(scratch.massifGrad.value));
        double ridgeVal = scratch.ridgeGrad.value;

        // Broad, gentle rolling plains & habitable river valleys dominate non-mountain terrain.
        double baseLand = inland * 12.0 + interior * 16.0 + (plainsVal - 0.38) * (7.0 + inland * 15.0);
        // Wider piedmont foothills transition smoothly from flat meadows up into mountain ranges.
        double piedmont = SeededHash.smootherstep(0.20, 0.62, uplift) * inland;
        double footWeight = 36.0 * piedmont;
        double peakWeight = 355.0 * belt;
        // Soft skirt exponent (1.48) removes abrupt cliff edges at mountain bases while keeping tall summits.
        double ridgeProfile = SeededHash.smoothstep(0.08, 1.0, ridgeVal) * Math.pow(ridgeVal, 1.22);
        double peaks = (massifVal * 0.50 + ridgeProfile * 0.50) * peakWeight;
        double foothills = (massifVal * 0.55 + ridgeVal * 0.45) * footWeight;

        double volcano = evaluateHotspotVolcano(p.hotspotMask, c, detail);
        double micro = detail * (1.5 + belt * 5.0);

        double gully = 0.0;
        if (applyGullies && config.erosionStrength() > 0.0) {
            double gullyMask = SeededHash.smootherstep(0.38, 0.72, uplift) * inland;
            if (gullyMask > 0.01) {
                double slopeDx = (scratch.ridgeGrad.dx * peakWeight * 0.50
                        + scratch.massifGrad.dx * peakWeight * 0.50
                        + scratch.ridgeGrad.dx * footWeight * 0.45
                        + scratch.plainsGrad.dx * (8.0 + inland * 8.0)) * heightScale;
                double slopeDz = (scratch.ridgeGrad.dz * peakWeight * 0.50
                        + scratch.massifGrad.dz * peakWeight * 0.50
                        + scratch.ridgeGrad.dz * footWeight * 0.45
                        + scratch.plainsGrad.dz * (8.0 + inland * 8.0)) * heightScale;

                double strength = (5.0 + 12.0 * belt) * config.erosionStrength() * gullyMask * heightScale;
                gully = gullyFilter.evaluateDisplacement(worldX, worldZ, slopeDx, slopeDz, strength, scratch.gully);
            }
        }

        return Math.max(0.25, (baseLand + foothills + peaks + volcano + micro) * heightScale + gully);
    }

    private double evaluateHotspotVolcano(double hotspotMask, double continentalness, double detail) {
        if (hotspotMask <= 0.0 || continentalness <= 0.01) {
            return 0.0;
        }
        double shoreFade = SeededHash.smoothstep(0.01, 0.08, continentalness);
        double shield = Math.pow(hotspotMask, 1.55) * 92.0;
        double caldera = SeededHash.smoothstep(0.82, 0.99, hotspotMask) * 32.0;
        double rimTexture = detail * hotspotMask * 10.0;
        return (shield - caldera + rimTexture) * shoreFade;
    }

    private double combineAndShapeHeight(double sea, double continentalness, double oceanOffset, double landOffset) {
        double landBlend = SeededHash.smootherstep(-0.04, 0.055, continentalness);
        double height = sea + SeededHash.lerp(oceanOffset, landOffset, landBlend);

        double upperSoftStart = sea + availableAbove * 0.78;
        if (height > upperSoftStart) {
            double headroom = (range.maxBlockY() - 10.0) - upperSoftStart;
            if (headroom > 1.0) {
                height = upperSoftStart + headroom * Math.tanh((height - upperSoftStart) / (headroom * 1.15));
            }
        }

        double lowerSoftStart = range.minY() + 34.0;
        if (height < lowerSoftStart) {
            double floorHeadroom = lowerSoftStart - (range.minY() + 14.0);
            if (floorHeadroom > 1.0) {
                height = lowerSoftStart - floorHeadroom * Math.tanh((lowerSoftStart - height) / (floorHeadroom * 1.25));
            }
        }

        return Math.clamp(height, range.minY() + 12.0, range.maxBlockY() - 8.0);
    }

    private double sampleTemperature(double worldX, double worldZ, double elevRatio) {
        double raw = SimplexNoise.fbm2D(worldX, worldZ, seedTemp, specClimate);
        return SeededHash.clamp01(raw * 0.5 + 0.5 - elevRatio * 0.85);
    }

    private double sampleMoisture(double worldX, double worldZ) {
        double ratio = config.temperatureScaleBlocks() / config.moistureScaleBlocks();
        double raw = SimplexNoise.fbm2D(worldX * ratio, worldZ * ratio, seedMoist, specClimate);
        return SeededHash.clamp01(raw * 0.5 + 0.5);
    }

    private double evaluateVolcanicMask(
            double worldX,
            double worldZ,
            TectonicPlateField.Scratch p,
            double height,
            double sea
    ) {
        if (p.hotspotMask > 0.45 && height >= sea + 6.0) {
            return SeededHash.smoothstep(0.45, 0.70, p.hotspotMask);
        }
        if (p.geothermalHeat < 0.42 || height < sea + 8.0) {
            return 0.0;
        }
        double clump = SimplexNoise.fbm2D(worldX, worldZ, seedVolcanicClump, specAnomalyShape) * 0.5 + 0.5;
        return SeededHash.smoothstep(0.56, 0.78, p.geothermalHeat) * SeededHash.smoothstep(0.46, 0.74, clump);
    }

    private double evaluateCrystalMask(
            double worldX,
            double worldZ,
            double continentalness,
            double elevRatio,
            Scratch scratch
    ) {
        if (!config.modules().anyCrystalBiomes() || config.fantasyRarity() <= 0.0) {
            return 0.0;
        }
        if (continentalness < 0.05 || elevRatio > 0.44) {
            return 0.0;
        }
        CellularNoise.sampleInto(worldX, worldZ, 1.0 / 3400.0, 0.70, seedCrystal, scratch.cell);
        double chance = Math.clamp(config.fantasyRarity() * 2.2, 0.0, 0.55);
        if (SeededHash.toUnitDouble(scratch.cell.cellHash) > chance) {
            return 0.0;
        }
        double organic = SimplexNoise.fbm2D(worldX, worldZ, seedCrystalShape, specAnomalyShape) * 0.04;
        return 1.0 - SeededHash.smoothstep(0.06, 0.13, scratch.cell.f1 + organic);
    }

    @SuppressWarnings("java:S107")
    private BiomeId selectBiome(
            double height,
            double sea,
            double oceanDepth,
            double belt,
            double temperature,
            double moisture,
            double volcanicMask,
            double crystalMask
    ) {
        if (height < sea) {
            return selectOceanBiome(oceanDepth, temperature);
        }
        double elevRatio = (height - sea) / Math.max(1.0, availableAbove);
        if (crystalMask > 0.45) {
            return BiomeId.PRISMATIC_CRYSTAL_HOLLOW;
        }
        if (volcanicMask > 0.42) {
            return BiomeId.VOLCANIC_CALDERA;
        }
        if (elevRatio > 0.50 || (elevRatio > 0.36 && temperature < 0.30)) {
            return BiomeId.GLACIAL_PEAKS;
        }
        if (elevRatio > 0.28 || belt > 0.66) {
            return BiomeId.ALPINE_PEAKS;
        }
        if (elevRatio > 0.14 && moisture < 0.46) {
            return BiomeId.KARST_HIGHLANDS;
        }
        return moisture > 0.50 ? BiomeId.ANCIENT_PINE_FOREST : BiomeId.TEMPERATE_MEADOW_VALLEY;
    }

    private BiomeId selectOceanBiome(double oceanDepth, double temperature) {
        double scale = availableBelow / 173.0;
        if (oceanDepth > 76.0 * scale) {
            return BiomeId.OCEAN_TRENCH;
        }
        if (oceanDepth > 32.0 * scale) {
            return BiomeId.DEEP_OCEAN;
        }
        if (oceanDepth <= 14.0 * scale && temperature > 0.58) {
            return BiomeId.CORAL_REEF_SHALLOWS;
        }
        return BiomeId.OCEAN_SHELF;
    }
}