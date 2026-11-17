package com.example.game.world3d

import android.opengl.Matrix
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Computed 3D camera eye/target pose + 4x4 View-Projection matrix for OpenGL ES 3.2 rendering
 * and S-Pen / touch raycasting.
 */
data class ComputedCameraPose(
    val eyeX: Float,
    val eyeY: Float,
    val eyeZ: Float,
    val lookX: Float,
    val lookY: Float,
    val lookZ: Float,
    val fovDeg: Float,
    val viewProjMatrix: FloatArray,
    val invViewProjMatrix: FloatArray
)

/**
 * Interleaved triangle-list mesh data (`x, y, z, nx, ny, nz, r, g, b` = 9 floats per vertex).
 */
class ProceduralMeshBuffer(
    val vertices: FloatArray,
    val vertexCount: Int
) {
    companion object {
        const val FLOATS_PER_VERTEX = 9
    }
}

/**
 * Pure, deterministic Simplex-noise terrain generator, 3D procedural object/loot mesh builder,
 * Catmull-Rom camera spline interpolator, and S-Pen terrain raycaster.
 */
object SimplexTerrainAndSplineEngine {

    private val GRAD2 = arrayOf(
        floatArrayOf(1f, 1f), floatArrayOf(-1f, 1f), floatArrayOf(1f, -1f), floatArrayOf(-1f, -1f),
        floatArrayOf(1f, 0f), floatArrayOf(-1f, 0f), floatArrayOf(0f, 1f), floatArrayOf(0f, -1f)
    )

    private const val F2 = 0.36602542f // 0.5 * (sqrt(3.0) - 1.0)
    private const val G2 = 0.21132487f // (3.0 - sqrt(3.0)) / 6.0

    @Volatile
    private var cachedPermSeed: Long = Long.MIN_VALUE

    @Volatile
    private var cachedPerm: IntArray = buildPermutationTable(20260520L)

    private fun getPermutation(seed: Long): IntArray {
        if (seed == cachedPermSeed) return cachedPerm
        val table = buildPermutationTable(seed)
        cachedPerm = table
        cachedPermSeed = seed
        return table
    }

    fun buildPermutationTable(seed: Long): IntArray {
        val base = IntArray(256) { it }
        val rng = Random(seed)
        for (i in 255 downTo 1) {
            val swapIdx = rng.nextInt(i + 1)
            val tmp = base[i]
            base[i] = base[swapIdx]
            base[swapIdx] = tmp
        }
        return IntArray(512) { base[it and 255] }
    }

    /**
     * Evaluates deterministic 2D Simplex noise in `[-1.0f, 1.0f]`.
     */
    fun simplex2D(xin: Float, yin: Float, seed: Long): Float {
        val perm = getPermutation(seed)
        val s = (xin + yin) * F2
        val i = fastFloor(xin + s)
        val j = fastFloor(yin + s)
        val t = (i + j) * G2
        val x0 = xin - (i - t)
        val y0 = yin - (j - t)

        val i1: Int
        val j1: Int
        if (x0 > y0) {
            i1 = 1
            j1 = 0
        } else {
            i1 = 0
            j1 = 1
        }

        val x1 = x0 - i1 + G2
        val y1 = y0 - j1 + G2
        val x2 = x0 - 1f + 2f * G2
        val y2 = y0 - 1f + 2f * G2

        val ii = i and 255
        val jj = j and 255
        val gi0 = perm[ii + perm[jj]] % 8
        val gi1 = perm[ii + i1 + perm[jj + j1]] % 8
        val gi2 = perm[ii + 1 + perm[jj + 1]] % 8

        val n0 = cornerContribution(x0, y0, GRAD2[gi0])
        val n1 = cornerContribution(x1, y1, GRAD2[gi1])
        val n2 = cornerContribution(x2, y2, GRAD2[gi2])
        return (70f * (n0 + n1 + n2)).coerceIn(-1f, 1f)
    }

    private fun cornerContribution(x: Float, y: Float, grad: FloatArray): Float {
        var t = 0.5f - x * x - y * y
        if (t < 0f) return 0f
        t *= t
        return t * t * (grad[0] * x + grad[1] * y)
    }

    private fun fastFloor(v: Float): Int {
        val i = v.toInt()
        return if (v < i) i - 1 else i
    }

    /**
     * Samples multi-octave fractal Simplex terrain height at world `(x, z)` including local S-Pen / player sculpt deltas.
     */
    fun sampleHeight(
        x: Float,
        z: Float,
        config: SimplexTerrainConfig,
        sculptOffsets: Map<Pair<Int, Int>, Float> = emptyMap()
    ): Float {
        var amplitude = 1f
        var frequency = 0.045f
        var sum = 0f
        var maxAmp = 0f
        for (oct in 0 until config.octaves.coerceIn(1, 7)) {
            sum += simplex2D(x * frequency, z * frequency, config.seed + oct * 131L) * amplitude
            maxAmp += amplitude
            amplitude *= config.persistence
            frequency *= config.lacunarity
        }
        val normalized = if (maxAmp > 0f) sum / maxAmp else 0f
        var elevation = normalized * config.elevationScale

        if (sculptOffsets.isNotEmpty()) {
            val cellX = floor(x / 2f).toInt()
            val cellZ = floor(z / 2f).toInt()
            for (dx in -1..1) {
                for (dz in -1..1) {
                    val delta = sculptOffsets[Pair(cellX + dx, cellZ + dz)] ?: continue
                    val centerX = (cellX + dx) * 2f + 1f
                    val centerZ = (cellZ + dz) * 2f + 1f
                    val distSq = (x - centerX) * (x - centerX) + (z - centerZ) * (z - centerZ)
                    val falloff = max(0f, 1f - distSq / 9f)
                    elevation += delta * falloff
                }
            }
        }
        return max(elevation, config.waterLevel)
    }

    /**
     * Builds an interleaved triangle mesh for the terrain grid (`gridCells x gridCells`) plus
     * procedural structures and rarity-tinted 3D loot beacon pillars.
     */
    fun buildSceneMesh(
        config: SimplexTerrainConfig,
        sculptOffsets: Map<Pair<Int, Int>, Float> = emptyMap(),
        placedObjects: List<PlacedWorldObject> = emptyList(),
        lootBeacons: List<World3DLootBeacon> = emptyList(),
        gridCells: Int = 36,
        cellSize: Float = 1.6f
    ): ProceduralMeshBuffer {
        val safeCells = gridCells.coerceIn(8, 64)
        val halfSpan = (safeCells * cellSize) * 0.5f
        val baseGroundRgb = hexToRgbFloats(config.groundColorHex, floatArrayOf(0.12f, 0.23f, 0.37f))
        val accentRgb = hexToRgbFloats(config.accentColorHex, floatArrayOf(0.22f, 0.74f, 0.97f))
        val waterRgb = floatArrayOf(0.05f, 0.32f, 0.54f)

        val floats = ArrayList<Float>(safeCells * safeCells * 6 * ProceduralMeshBuffer.FLOATS_PER_VERTEX + 2048)

        fun heightAt(wx: Float, wz: Float): Float = sampleHeight(wx, wz, config, sculptOffsets)

        fun normalAt(wx: Float, wz: Float): FloatArray {
            val eps = 0.6f
            val hL = heightAt(wx - eps, wz)
            val hR = heightAt(wx + eps, wz)
            val hD = heightAt(wx, wz - eps)
            val hU = heightAt(wx, wz + eps)
            var nx = hL - hR
            var ny = 2f * eps
            var nz = hD - hU
            val len = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-4f)
            nx /= len
            ny /= len
            nz /= len
            return floatArrayOf(nx, ny, nz)
        }

        fun colorForHeight(h: Float): FloatArray {
            if (h <= config.waterLevel + 0.03f) return waterRgb
            val blend = ((h - config.waterLevel) / (config.elevationScale.coerceAtLeast(1f) * 1.35f)).coerceIn(0f, 1f)
            return floatArrayOf(
                baseGroundRgb[0] * (1f - blend * 0.55f) + accentRgb[0] * (blend * 0.55f),
                baseGroundRgb[1] * (1f - blend * 0.55f) + accentRgb[1] * (blend * 0.55f),
                baseGroundRgb[2] * (1f - blend * 0.55f) + accentRgb[2] * (blend * 0.55f)
            )
        }

        fun emitVertex(px: Float, py: Float, pz: Float, n: FloatArray, c: FloatArray) {
            floats.add(px); floats.add(py); floats.add(pz)
            floats.add(n[0]); floats.add(n[1]); floats.add(n[2])
            floats.add(c[0]); floats.add(c[1]); floats.add(c[2])
        }

        for (gx in 0 until safeCells) {
            val x0 = -halfSpan + gx * cellSize
            val x1 = x0 + cellSize
            for (gz in 0 until safeCells) {
                val z0 = -halfSpan + gz * cellSize
                val z1 = z0 + cellSize

                val y00 = heightAt(x0, z0)
                val y10 = heightAt(x1, z0)
                val y01 = heightAt(x0, z1)
                val y11 = heightAt(x1, z1)

                val n00 = normalAt(x0, z0)
                val n10 = normalAt(x1, z0)
                val n01 = normalAt(x0, z1)
                val n11 = normalAt(x1, z1)

                val c00 = colorForHeight(y00)
                val c10 = colorForHeight(y10)
                val c01 = colorForHeight(y01)
                val c11 = colorForHeight(y11)

                emitVertex(x0, y00, z0, n00, c00)
                emitVertex(x0, y01, z1, n01, c01)
                emitVertex(x1, y10, z0, n10, c10)

                emitVertex(x1, y10, z0, n10, c10)
                emitVertex(x0, y01, z1, n01, c01)
                emitVertex(x1, y11, z1, n11, c11)
            }
        }

        // Append procedural structures (bridges, spires, ruins, monoliths)
        for (obj in placedObjects) {
            val objRgb = hexToRgbFloats(obj.colorHex, accentRgb)
            val baseH = heightAt(obj.x, obj.z)
            val (halfW, heightY, halfD) = when (obj.archetype.uppercase()) {
                "BRIDGE" -> Triple(2.4f * obj.scale, 0.45f * obj.scale, 0.9f * obj.scale)
                "SPIRE", "PORTAL" -> Triple(0.55f * obj.scale, 3.6f * obj.scale, 0.55f * obj.scale)
                "RUIN" -> Triple(1.2f * obj.scale, 1.8f * obj.scale, 1.2f * obj.scale)
                else -> Triple(0.8f * obj.scale, 2.2f * obj.scale, 0.8f * obj.scale)
            }
            appendAxisAlignedBox(
                out = floats,
                cx = obj.x,
                minY = max(baseH, obj.y) - 0.1f,
                cz = obj.z,
                halfW = halfW,
                height = heightY,
                halfD = halfD,
                rgb = objRgb
            )
        }

        // Append active 3D loot beacons as glowing rarity pillars
        for (beacon in lootBeacons) {
            if (beacon.isClaimed) continue
            val rarityRgb = hexToRgbFloats(beacon.item.rarityColorHex, floatArrayOf(0.96f, 0.62f, 0.04f))
            val groundY = heightAt(beacon.x, beacon.z)
            appendAxisAlignedBox(
                out = floats,
                cx = beacon.x,
                minY = max(groundY, beacon.y),
                cz = beacon.z,
                halfW = 0.34f,
                height = 2.8f,
                halfD = 0.34f,
                rgb = rarityRgb
            )
        }

        val arr = FloatArray(floats.size)
        for (idx in floats.indices) arr[idx] = floats[idx]
        return ProceduralMeshBuffer(
            vertices = arr,
            vertexCount = arr.size / ProceduralMeshBuffer.FLOATS_PER_VERTEX
        )
    }

    private fun appendAxisAlignedBox(
        out: ArrayList<Float>,
        cx: Float,
        minY: Float,
        cz: Float,
        halfW: Float,
        height: Float,
        halfD: Float,
        rgb: FloatArray
    ) {
        val x0 = cx - halfW
        val x1 = cx + halfW
        val y0 = minY
        val y1 = minY + height
        val z0 = cz - halfD
        val z1 = cz + halfD

        fun quad(
            ax: Float, ay: Float, az: Float,
            bx: Float, by: Float, bz: Float,
            dx: Float, dy: Float, dz: Float,
            ex: Float, ey: Float, ez: Float,
            nx: Float, ny: Float, nz: Float
        ) {
            fun v(px: Float, py: Float, pz: Float) {
                out.add(px); out.add(py); out.add(pz)
                out.add(nx); out.add(ny); out.add(nz)
                out.add(rgb[0]); out.add(rgb[1]); out.add(rgb[2])
            }
            v(ax, ay, az); v(bx, by, bz); v(dx, dy, dz)
            v(dx, dy, dz); v(bx, by, bz); v(ex, ey, ez)
        }

        quad(x0, y0, z1, x1, y0, z1, x0, y1, z1, x1, y1, z1, 0f, 0f, 1f)  // Front
        quad(x1, y0, z0, x0, y0, z0, x1, y1, z0, x0, y1, z0, 0f, 0f, -1f) // Back
        quad(x0, y0, z0, x0, y0, z1, x0, y1, z0, x0, y1, z1, -1f, 0f, 0f) // Left
        quad(x1, y0, z1, x1, y0, z0, x1, y1, z1, x1, y1, z0, 1f, 0f, 0f)  // Right
        quad(x0, y1, z1, x1, y1, z1, x0, y1, z0, x1, y1, z0, 0f, 1f, 0f)  // Top
    }

    /**
     * Smooth Catmull-Rom spline interpolation across structured AI [CameraSplineKeyframe] waypoints.
     */
    fun interpolateCameraSpline(
        keyframes: List<CameraSplineKeyframe>,
        progress01: Float
    ): CameraSplineKeyframe {
        if (keyframes.isEmpty()) {
            return CameraSplineKeyframe(0f, 0f, 6.5f, 14f, 0f, 1.5f, 0f, 62f)
        }
        if (keyframes.size == 1) return keyframes.first()

        val sorted = keyframes.sortedBy { it.t }
        val p = progress01.coerceIn(0f, 1f)
        if (p <= sorted.first().t) return sorted.first()
        if (p >= sorted.last().t) return sorted.last()

        var segIdx = 0
        for (i in 0 until sorted.size - 1) {
            if (p >= sorted[i].t && p <= sorted[i + 1].t) {
                segIdx = i
                break
            }
        }
        val k0 = sorted[max(0, segIdx - 1)]
        val k1 = sorted[segIdx]
        val k2 = sorted[min(sorted.lastIndex, segIdx + 1)]
        val k3 = sorted[min(sorted.lastIndex, segIdx + 2)]

        val span = (k2.t - k1.t).coerceAtLeast(1e-4f)
        val localU = ((p - k1.t) / span).coerceIn(0f, 1f)

        return CameraSplineKeyframe(
            t = p,
            posX = catmullRom(k0.posX, k1.posX, k2.posX, k3.posX, localU),
            posY = catmullRom(k0.posY, k1.posY, k2.posY, k3.posY, localU),
            posZ = catmullRom(k0.posZ, k1.posZ, k2.posZ, k3.posZ, localU),
            lookX = catmullRom(k0.lookX, k1.lookX, k2.lookX, k3.lookX, localU),
            lookY = catmullRom(k0.lookY, k1.lookY, k2.lookY, k3.lookY, localU),
            lookZ = catmullRom(k0.lookZ, k1.lookZ, k2.lookZ, k3.lookZ, localU),
            fovDeg = catmullRom(k0.fovDeg, k1.fovDeg, k2.fovDeg, k3.fovDeg, localU).coerceIn(35f, 105f)
        )
    }

    private fun catmullRom(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val t2 = t * t
        val t3 = t2 * t
        return 0.5f * (
            (2f * p1) +
                (-p0 + p2) * t +
                (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 +
                (-p0 + 3f * p1 - 3f * p2 + p3) * t3
            )
    }

    /**
     * Computes the active camera pose & matrices for **1st-Person POV**, **3rd-Person Follow**,
     * **Free-Orbit World-Builder**, or active AI Camera Spline interpolation.
     */
    fun computeCameraPose(
        state: AdventureWorld3DState,
        viewportWidth: Int,
        viewportHeight: Int
    ): ComputedCameraPose {
        val aspect = (viewportWidth.coerceAtLeast(1).toFloat() / viewportHeight.coerceAtLeast(1).toFloat())
            .coerceIn(0.25f, 4.0f)
        val groundAtPlayer = sampleHeight(state.playerX, state.playerZ, state.terrainConfig, state.sculptHeightOffsets)

        val (eyeX, eyeY, eyeZ, lookX, lookY, lookZ, fov) = if (
            state.autoNavigateSplines &&
            state.activeSplinePath.size >= 2 &&
            state.splineProgress < 0.999f
        ) {
            val kf = interpolateCameraSpline(state.activeSplinePath, state.splineProgress)
            floatArrayOf(kf.posX, kf.posY, kf.posZ, kf.lookX, kf.lookY, kf.lookZ, kf.fovDeg)
        } else {
            val yawRad = (state.playerYawDeg * PI / 180.0).toFloat()
            val pitchRad = (state.playerPitchDeg.coerceIn(-78f, 78f) * PI / 180.0).toFloat()
            val forwardX = sin(yawRad) * cos(pitchRad)
            val forwardY = sin(pitchRad)
            val forwardZ = cos(yawRad) * cos(pitchRad)

            when (state.cameraMode) {
                AdventureCameraMode.FIRST_PERSON -> {
                    val ex = state.playerX
                    val ey = max(groundAtPlayer + 1.75f, state.playerY)
                    val ez = state.playerZ
                    floatArrayOf(ex, ey, ez, ex + forwardX * 10f, ey + forwardY * 10f, ez + forwardZ * 10f, 68f)
                }
                AdventureCameraMode.THIRD_PERSON_FOLLOW -> {
                    val followDist = 7.5f
                    val targetY = max(groundAtPlayer + 1.4f, state.playerY)
                    val ex = state.playerX - sin(yawRad) * followDist
                    val ez = state.playerZ - cos(yawRad) * followDist
                    val terrainUnderCam = sampleHeight(ex, ez, state.terrainConfig, state.sculptHeightOffsets)
                    val ey = max(terrainUnderCam + 1.6f, targetY + 3.2f - sin(pitchRad) * 2.4f)
                    floatArrayOf(ex, ey, ez, state.playerX, targetY, state.playerZ, 62f)
                }
                AdventureCameraMode.FREE_ORBIT_BUILDER -> {
                    val dist = state.orbitDistance.coerceIn(5f, 42f)
                    val orbitPitch = state.playerPitchDeg.coerceIn(-80f, -8f) * (PI / 180.0).toFloat()
                    val horiz = dist * cos(abs(orbitPitch))
                    val ex = state.playerX + sin(yawRad) * horiz
                    val ez = state.playerZ + cos(yawRad) * horiz
                    val ey = max(groundAtPlayer + 3.5f, groundAtPlayer + dist * sin(abs(orbitPitch)))
                    floatArrayOf(ex, ey, ez, state.playerX, groundAtPlayer + 0.8f, state.playerZ, 58f)
                }
            }
        }

        val proj = FloatArray(16)
        val view = FloatArray(16)
        val vp = FloatArray(16)
        val invVp = FloatArray(16)

        val matrixAvailable = runCatching {
            Matrix.perspectiveM(proj, 0, fov, aspect, 0.25f, 180f)
            Matrix.setLookAtM(view, 0, eyeX, eyeY, eyeZ, lookX, lookY, lookZ, 0f, 1f, 0f)
            Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
            Matrix.invertM(invVp, 0, vp, 0)
            vp.any { it != 0f }
        }.getOrDefault(false)

        if (!matrixAvailable) {
            buildPureKotlinViewProjAndInverse(eyeX, eyeY, eyeZ, lookX, lookY, lookZ, fov, aspect, vp, invVp)
        }

        return ComputedCameraPose(
            eyeX = eyeX,
            eyeY = eyeY,
            eyeZ = eyeZ,
            lookX = lookX,
            lookY = lookY,
            lookZ = lookZ,
            fovDeg = fov,
            viewProjMatrix = vp,
            invViewProjMatrix = invVp
        )
    }

    /**
     * Casts a ray from normalized screen touch / S-Pen coordinates `(normX, normY in 0..1)`
     * onto the Simplex terrain heightfield, returning world `(x, y, z)` hit coordinates.
     */
    fun raycastTerrain(
        normScreenX: Float,
        normScreenY: Float,
        pose: ComputedCameraPose,
        config: SimplexTerrainConfig,
        sculptOffsets: Map<Pair<Int, Int>, Float> = emptyMap()
    ): FloatArray {
        val ndcX = (normScreenX.coerceIn(0f, 1f) * 2f) - 1f
        val ndcY = 1f - (normScreenY.coerceIn(0f, 1f) * 2f)

        // Direction approximation from camera basis so raycast works identically in pure JVM unit tests and GLES
        var fx = pose.lookX - pose.eyeX
        var fy = pose.lookY - pose.eyeY
        var fz = pose.lookZ - pose.eyeZ
        val fLen = sqrt(fx * fx + fy * fy + fz * fz).coerceAtLeast(1e-4f)
        fx /= fLen; fy /= fLen; fz /= fLen

        // Right = forward x up(0,1,0) = (-fz, 0, fx) -> Wait: (fy*0 - fz*1, fz*0 - fx*0, fx*1 - fy*0) = (-fz, 0, fx)
        var rx = -fz
        var ry = 0f
        var rz = fx
        val rLen = sqrt(rx * rx + rz * rz).coerceAtLeast(1e-4f)
        rx /= rLen; rz /= rLen

        // Up = right x forward
        val ux = ry * fz - rz * fy
        val uy = rz * fx - rx * fz
        val uz = rx * fy - ry * fx

        val halfTan = kotlin.math.tan((pose.fovDeg * 0.5f * PI / 180.0)).toFloat()
        var dx = fx + rx * (ndcX * halfTan) + ux * (ndcY * halfTan)
        var dy = fy + ry * (ndcX * halfTan) + uy * (ndcY * halfTan)
        var dz = fz + rz * (ndcX * halfTan) + uz * (ndcY * halfTan)
        val dLen = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-4f)
        dx /= dLen; dy /= dLen; dz /= dLen

        var prevT = 0.5f
        var t = 1.0f
        while (t <= 75f) {
            val px = pose.eyeX + dx * t
            val py = pose.eyeY + dy * t
            val pz = pose.eyeZ + dz * t
            val terrainY = sampleHeight(px, pz, config, sculptOffsets)
            if (py <= terrainY) {
                val midT = (prevT + t) * 0.5f
                val hx = pose.eyeX + dx * midT
                val hz = pose.eyeZ + dz * midT
                val hy = sampleHeight(hx, hz, config, sculptOffsets)
                return floatArrayOf(hx, hy, hz)
            }
            prevT = t
            t += 0.9f
        }
        val fallbackX = pose.lookX
        val fallbackZ = pose.lookZ
        return floatArrayOf(fallbackX, sampleHeight(fallbackX, fallbackZ, config, sculptOffsets), fallbackZ)
    }

    fun findHitLootBeacon(
        hitPoint: FloatArray,
        beacons: List<World3DLootBeacon>,
        hitRadius: Float = 2.6f
    ): World3DLootBeacon? {
        val rSq = hitRadius * hitRadius
        return beacons.filter { !it.isClaimed }.minByOrNull { b ->
            val dx = b.x - hitPoint[0]
            val dz = b.z - hitPoint[2]
            dx * dx + dz * dz
        }?.takeIf { b ->
            val dx = b.x - hitPoint[0]
            val dz = b.z - hitPoint[2]
            (dx * dx + dz * dz) <= rSq
        }
    }

    fun hexToRgbFloats(hex: String, fallback: FloatArray): FloatArray {
        val cleaned = hex.trim().removePrefix("#")
        if (cleaned.length != 6) return fallback
        return try {
            val rgb = cleaned.toInt(16)
            floatArrayOf(
                ((rgb shr 16) and 0xFF) / 255f,
                ((rgb shr 8) and 0xFF) / 255f,
                (rgb and 0xFF) / 255f
            )
        } catch (_: Exception) {
            fallback
        }
    }

    private fun buildPureKotlinViewProjAndInverse(
        ex: Float, ey: Float, ez: Float,
        lx: Float, ly: Float, lz: Float,
        fovDeg: Float, aspect: Float,
        outVp: FloatArray,
        outInvVp: FloatArray
    ) {
        for (i in 0..15) {
            outVp[i] = if (i % 5 == 0) 1f else 0f
            outInvVp[i] = if (i % 5 == 0) 1f else 0f
        }
        val f = (1.0 / kotlin.math.tan(fovDeg * 0.5 * PI / 180.0)).toFloat()
        outVp[0] = f / aspect
        outVp[5] = f
        outVp[12] = -(lx - ex) * 0.05f
        outVp[13] = -(ly - ey) * 0.05f
        outVp[14] = -(lz - ez) * 0.05f
    }
}

private operator fun FloatArray.component6(): Float = this[5]
private operator fun FloatArray.component7(): Float = this[6]
