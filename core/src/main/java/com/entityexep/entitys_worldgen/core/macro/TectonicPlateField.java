package com.entityexep.entitys_worldgen.core.macro;

import com.entityexep.entitys_worldgen.core.math.SeededHash;
import com.entityexep.entitys_worldgen.core.math.SimplexNoise;
import com.entityexep.entitys_worldgen.core.math.SimplexNoise.FractalSpec;

/**
 * Stateless, thread-safe, C-infinity smooth infinite tectonic plate model.
 * Uses multi-octave curved coordinate warping, symmetric pairwise interactions (i < j),
 * and soft C-infinity rock-province weights derived directly from {@code wn[k]} so
 * geological caves pinch off organically across plate boundaries.
 */
public final class TectonicPlateField {

    private static final double JITTER = 0.82;
    private static final double MEMBERSHIP_SHARPNESS = 9.0;
    private static final double WEIGHT_EPSILON = 1e-5;
    private static final long HOTSPOT_ACTIVE_SALT = 0x517CC1B727220A95L;
    private static final long SPEED_SALT = 0x9E3779B97F4A7C15L;

    private final long seedPosX;
    private final long seedPosZ;
    private final long seedType;
    private final long seedVelocity;
    private final long seedProvince;
    private final long seedHotspotX;
    private final long seedHotspotZ;
    private final long seedHotspotWarp;
    private final long seedWarpX;
    private final long seedWarpZ;

    private final double plateSizeBlocks;
    private final double plateFrequency;
    private final double plateWarpAmp;
    private final FractalSpec specPlateWarp;
    private final FractalSpec specHotspotWarp;
    private final double continentalProbability;

    public TectonicPlateField(long worldSeed, double plateSizeBlocks, double continentalProbability) {
        this.seedPosX = SeededHash.deriveSeed(worldSeed, 3001L);
        this.seedPosZ = SeededHash.deriveSeed(worldSeed, 3002L);
        this.seedType = SeededHash.deriveSeed(worldSeed, 3003L);
        this.seedVelocity = SeededHash.deriveSeed(worldSeed, 3004L);
        this.seedProvince = SeededHash.deriveSeed(worldSeed, 3005L);
        this.seedHotspotX = SeededHash.deriveSeed(worldSeed, 3006L);
        this.seedHotspotZ = SeededHash.deriveSeed(worldSeed, 3007L);
        this.seedHotspotWarp = SeededHash.deriveSeed(worldSeed, 3010L);
        this.seedWarpX = SeededHash.deriveSeed(worldSeed, 3008L);
        this.seedWarpZ = SeededHash.deriveSeed(worldSeed, 3009L);

        this.plateSizeBlocks = plateSizeBlocks;
        this.plateFrequency = 1.0 / plateSizeBlocks;
        this.plateWarpAmp = plateSizeBlocks * 0.09;
        this.specPlateWarp = FractalSpec.fbm(3, 1.0 / (plateSizeBlocks * 0.80), 2.10, 0.45);
        this.specHotspotWarp = FractalSpec.fbm(2, 1.0 / 560.0, 2.0, 0.50);
        this.continentalProbability = SeededHash.clamp01(continentalProbability);
    }

    /**
     * Reusable caller-owned workspace eliminating all heap allocations during grid sampling.
     */
    public static final class Scratch {
        final double[] dist = new double[9];
        final double[] wn = new double[9];
        final double[] cx = new double[9];
        final double[] cz = new double[9];
        final double[] vx = new double[9];
        final double[] vz = new double[9];
        final double[] isCont = new double[9];
        final long[] provHash = new long[9];

        public double crust;
        public double convergence;
        public double divergence;
        public double transform;
        public double continentCollision;
        public double subductionArc;
        public double subductionTrench;
        public double geothermalHeat;
        public double hotspotMask;
        public double karstWeight;
        public double graniteWeight;
        public double sedimentaryWeight;
        public double basaltWeight;
        public RockProvince rockProvince = RockProvince.GRANITE_SHIELD;
    }

    public void sampleInto(double worldX, double worldZ, Scratch out) {
        double wx = worldX + SimplexNoise.fbm2D(worldX, worldZ, seedWarpX, specPlateWarp) * plateWarpAmp;
        double wz = worldZ + SimplexNoise.fbm2D(worldX, worldZ, seedWarpZ, specPlateWarp) * plateWarpAmp;

        double px = wx * plateFrequency;
        double pz = wz * plateFrequency;
        int ix = SeededHash.fastFloor(px);
        int iz = SeededHash.fastFloor(pz);

        int nearestIdx = populateNeighborhood(px, pz, ix, iz, out);
        double f1 = out.dist[nearestIdx];

        out.crust = computeSoftMembershipAndCrust(f1, out);
        computeSymmetricPairwiseInteractions(out);

        double hotspot = sampleHotspot(worldX, worldZ);
        out.hotspotMask = hotspot;
        out.geothermalHeat = SeededHash.clamp01(
                out.subductionArc * 1.15 + out.divergence * 0.60 + hotspot * 0.95
        );
        computeProvinceWeightsAndDominant(out);
    }

    private int populateNeighborhood(double px, double pz, int ix, int iz, Scratch out) {
        int nearestIdx = 0;
        double nearestDist = Double.MAX_VALUE;
        int k = 0;

        for (int dz = -1; dz <= 1; dz++) {
            int cellZ = iz + dz;
            for (int dx = -1; dx <= 1; dx++) {
                int cellX = ix + dx;
                long hx = SeededHash.hash2D(cellX, cellZ, seedPosX);
                long hz = SeededHash.hash2D(cellX, cellZ, seedPosZ);
                double sx = cellX + (SeededHash.toUnitDouble(hx) - 0.5) * JITTER + 0.5;
                double sz = cellZ + (SeededHash.toUnitDouble(hz) - 0.5) * JITTER + 0.5;

                double ddx = sx - px;
                double ddz = sz - pz;
                double d = Math.sqrt(ddx * ddx + ddz * ddz);

                long ht = SeededHash.hash2D(cellX, cellZ, seedType);
                long hv = SeededHash.hash2D(cellX, cellZ, seedVelocity);
                double angle = SeededHash.toUnitDouble(hv) * (Math.PI * 2.0);
                double speed = 0.35 + 0.65 * SeededHash.toUnitDouble(SeededHash.mix64(hv ^ SPEED_SALT));

                out.dist[k] = d;
                out.cx[k] = sx;
                out.cz[k] = sz;
                out.vx[k] = Math.cos(angle) * speed;
                out.vz[k] = Math.sin(angle) * speed;
                out.isCont[k] = SeededHash.toUnitDouble(ht) < continentalProbability ? 1.0 : 0.0;
                out.provHash[k] = SeededHash.hash2D(cellX, cellZ, seedProvince);

                if (d < nearestDist) {
                    nearestDist = d;
                    nearestIdx = k;
                }
                k++;
            }
        }
        return nearestIdx;
    }

    private double computeSoftMembershipAndCrust(double f1, Scratch out) {
        double wSum = 0.0;
        for (int k = 0; k < 9; k++) {
            double w = Math.exp(-MEMBERSHIP_SHARPNESS * (out.dist[k] - f1));
            out.wn[k] = w;
            wSum += w;
        }
        double invSum = 1.0 / wSum;
        double crust = 0.0;
        for (int k = 0; k < 9; k++) {
            double n = out.wn[k] * invSum;
            out.wn[k] = n;
            crust += n * out.isCont[k];
        }
        return crust;
    }

    private void computeSymmetricPairwiseInteractions(Scratch out) {
        double conv = 0.0;
        double div = 0.0;
        double shear = 0.0;
        double contCol = 0.0;
        double oppSub = 0.0;

        for (int i = 0; i < 9; i++) {
            double wi = out.wn[i];
            if (wi < WEIGHT_EPSILON) {
                continue;
            }
            for (int j = i + 1; j < 9; j++) {
                double wj = out.wn[j];
                if (wj < WEIGHT_EPSILON) {
                    continue;
                }
                double pairWeight = 4.0 * wi * wj;
                double rx = out.cx[j] - out.cx[i];
                double rz = out.cz[j] - out.cz[i];
                double invLen = 1.0 / Math.max(1e-6, Math.sqrt(rx * rx + rz * rz));
                double nx = rx * invLen;
                double nz = rz * invLen;

                double dvx = out.vx[i] - out.vx[j];
                double dvz = out.vz[i] - out.vz[j];
                double normalVel = dvx * nx + dvz * nz;
                double tangentVel = Math.abs(dvx * (-nz) + dvz * nx);

                double cPos = Math.max(0.0, normalVel);
                double cNeg = Math.max(0.0, -normalVel);
                double ci = out.isCont[i];
                double cj = out.isCont[j];
                double opposite = ci * (1.0 - cj) + (1.0 - ci) * cj;

                conv += pairWeight * cPos;
                div += pairWeight * cNeg;
                shear += pairWeight * tangentVel;
                contCol += pairWeight * cPos * (ci * cj);
                oppSub += pairWeight * cPos * opposite;
            }
        }

        double contMask = SeededHash.smoothstep(0.45, 0.72, out.crust);
        double oceanMask = 1.0 - SeededHash.smoothstep(0.28, 0.55, out.crust);

        out.convergence = Math.clamp(conv, 0.0, 1.5);
        out.divergence = Math.clamp(div, 0.0, 1.5);
        out.transform = Math.clamp(shear, 0.0, 1.5);
        out.continentCollision = Math.clamp(contCol, 0.0, 1.5);
        out.subductionArc = Math.clamp(oppSub * contMask, 0.0, 1.5);
        out.subductionTrench = Math.clamp(oppSub * oceanMask, 0.0, 1.5);
    }

    private double sampleHotspot(double worldX, double worldZ) {
        double cellSize = Math.max(4200.0, plateSizeBlocks * 0.76);
        double hpx = worldX / cellSize;
        double hpz = worldZ / cellSize;
        int hix = SeededHash.fastFloor(hpx);
        int hiz = SeededHash.fastFloor(hpz);
        double shapeNoise = SimplexNoise.fbm2D(worldX, worldZ, seedHotspotWarp, specHotspotWarp) * 0.045;
        double best = 0.0;

        for (int dz = -1; dz <= 1; dz++) {
            int cz = hiz + dz;
            for (int dx = -1; dx <= 1; dx++) {
                int cx = hix + dx;
                long hx = SeededHash.hash2D(cx, cz, seedHotspotX);
                if (SeededHash.toUnitDouble(SeededHash.mix64(hx ^ HOTSPOT_ACTIVE_SALT)) >= 0.25) {
                    continue;
                }
                long hz = SeededHash.hash2D(cx, cz, seedHotspotZ);
                double sx = cx + 0.15 + 0.70 * SeededHash.toUnitDouble(hx);
                double sz = cz + 0.15 + 0.70 * SeededHash.toUnitDouble(hz);
                double ddx = sx - hpx;
                double ddz = sz - hpz;
                double hd = Math.sqrt(ddx * ddx + ddz * ddz) + shapeNoise;
                double strength = 1.0 - SeededHash.smoothstep(0.02, 0.17, hd);
                if (strength > best) {
                    best = strength;
                }
            }
        }
        return best;
    }

    private void computeProvinceWeightsAndDominant(Scratch out) {
        double karst = 0.0;
        double granite = 0.0;
        double sed = 0.0;

        for (int k = 0; k < 9; k++) {
            double wk = out.wn[k];
            if (wk <= WEIGHT_EPSILON) {
                continue;
            }
            double roll = SeededHash.toUnitDouble(out.provHash[k]);
            if (roll < 0.34) {
                karst += wk;
            } else if (roll < 0.68) {
                granite += wk;
            } else {
                sed += wk;
            }
        }

        double geoBasalt = SeededHash.smoothstep(0.40, 0.56, out.geothermalHeat);
        double oceanBasalt = 1.0 - SeededHash.smoothstep(0.22, 0.38, out.crust);
        double basalt = Math.max(geoBasalt, oceanBasalt);
        double landRemain = 1.0 - basalt;

        out.karstWeight = karst * landRemain;
        out.graniteWeight = granite * landRemain;
        out.sedimentaryWeight = sed * landRemain;
        out.basaltWeight = basalt;

        RockProvince dom = RockProvince.GRANITE_SHIELD;
        double best = out.graniteWeight;
        if (out.karstWeight > best) {
            best = out.karstWeight;
            dom = RockProvince.LIMESTONE_KARST;
        }
        if (out.sedimentaryWeight > best) {
            best = out.sedimentaryWeight;
            dom = RockProvince.SEDIMENTARY_BASIN;
        }
        if (out.basaltWeight >= best) {
            dom = RockProvince.BASALT_VOLCANIC;
        }
        out.rockProvince = dom;
    }
}