package com.simoria.simulation

import com.simoria.math.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Builds every mesh used by Simoria 100% in code — no .glb / .obj assets.
 *
 * Output is a flat vertex buffer layout:
 *   position(3) + normal(3) + color(4)   →  10 floats per vertex
 * plus a triangle index list.
 */
object ProceduralGeometryFactory {

    const val FLOATS_PER_VERTEX = 10

    data class MeshData(
        val vertices: FloatArray,
        val indices: IntArray,
        val vertexCount: Int
    ) {
        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = vertexCount * 31 + indices.size
    }

    data class Rgba(val r: Float, val g: Float, val b: Float, val a: Float = 1f) {
        companion object {
            val CYAN = Rgba(0.298f, 0.910f, 0.878f, 1f)      // #4CE8E0
            val AMBER = Rgba(0.961f, 0.725f, 0.443f, 1f)     // #F5B971
            val WHITE = Rgba(0.941f, 0.957f, 0.973f, 1f)     // #F0F4F8
            val OBSIDIAN = Rgba(0.075f, 0.086f, 0.102f, 1f)  // #131619
            val GLASS = Rgba(0.20f, 0.28f, 0.32f, 0.55f)

            fun mix(a: Rgba, b: Rgba, t: Float): Rgba {
                val u = t.coerceIn(0f, 1f)
                return Rgba(
                    a.r + (b.r - a.r) * u,
                    a.g + (b.g - a.g) * u,
                    a.b + (b.b - a.b) * u,
                    a.a + (b.a - a.a) * u
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // Primitive builders
    // ------------------------------------------------------------------

    /** UV-sphere (fast, smooth). Ideal for nodes and small accents. */
    fun createSphere(
        radius: Float,
        rings: Int = 16,
        sectors: Int = 24,
        color: Rgba = Rgba.CYAN
    ): MeshData {
        val verts = ArrayList<Float>((rings + 1) * (sectors + 1) * FLOATS_PER_VERTEX)
        val idx = ArrayList<Int>(rings * sectors * 6)

        for (r in 0..rings) {
            val phi = PI.toFloat() * r / rings
            val y = cos(phi)
            val rad = sin(phi)
            for (s in 0..sectors) {
                val theta = 2f * PI.toFloat() * s / sectors
                val x = rad * cos(theta)
                val z = rad * sin(theta)
                val nx = x; val ny = y; val nz = z
                pushVertex(verts, x * radius, y * radius, z * radius, nx, ny, nz, color)
            }
        }
        for (r in 0 until rings) {
            for (s in 0 until sectors) {
                val a = r * (sectors + 1) + s
                val b = a + sectors + 1
                idx += a; idx += b; idx += a + 1
                idx += a + 1; idx += b; idx += b + 1
            }
        }
        return pack(verts, idx)
    }

    /**
     * Icosahedron (optionally subdivided) — crisper facets than a UV sphere,
     * closer to the geometric Theoria look.
     */
    fun createIcosphere(
        radius: Float,
        subdivisions: Int = 1,
        color: Rgba = Rgba.CYAN
    ): MeshData {
        val t = (1f + sqrt(5f)) / 2f
        var base = listOf(
            Vec3(-1f, t, 0f), Vec3(1f, t, 0f), Vec3(-1f, -t, 0f), Vec3(1f, -t, 0f),
            Vec3(0f, -1f, t), Vec3(0f, 1f, t), Vec3(0f, -1f, -t), Vec3(0f, 1f, -t),
            Vec3(t, 0f, -1f), Vec3(t, 0f, 1f), Vec3(-t, 0f, -1f), Vec3(-t, 0f, 1f)
        ).map { it.normalized() }

        var faces = listOf(
            intArrayOf(0, 11, 5), intArrayOf(0, 5, 1), intArrayOf(0, 1, 7),
            intArrayOf(0, 7, 10), intArrayOf(0, 10, 11),
            intArrayOf(1, 5, 9), intArrayOf(5, 11, 4), intArrayOf(11, 10, 2),
            intArrayOf(10, 7, 6), intArrayOf(7, 1, 8),
            intArrayOf(3, 9, 4), intArrayOf(3, 4, 2), intArrayOf(3, 2, 6),
            intArrayOf(3, 6, 8), intArrayOf(3, 8, 9),
            intArrayOf(4, 9, 5), intArrayOf(2, 4, 11), intArrayOf(6, 2, 10),
            intArrayOf(8, 6, 7), intArrayOf(9, 8, 1)
        )

        repeat(subdivisions.coerceIn(0, 4)) {
            val verts = ArrayList(base)
            val newFaces = ArrayList<IntArray>()
            val midCache = HashMap<Long, Int>()

            fun midpoint(i: Int, j: Int): Int {
                val key = if (i < j) (i.toLong() shl 32) or j.toLong() else (j.toLong() shl 32) or i.toLong()
                midCache[key]?.let { return it }
                val p = (verts[i] + verts[j]).normalized()
                val idx = verts.size
                verts.add(p)
                midCache[key] = idx
                return idx
            }

            for (f in faces) {
                val a = midpoint(f[0], f[1])
                val b = midpoint(f[1], f[2])
                val c = midpoint(f[2], f[0])
                newFaces += intArrayOf(f[0], a, c)
                newFaces += intArrayOf(f[1], b, a)
                newFaces += intArrayOf(f[2], c, b)
                newFaces += intArrayOf(a, b, c)
            }
            base = verts
            faces = newFaces
        }

        // Flat-shaded triangles with a soft vertical color gradient
        val verts = ArrayList<Float>(faces.size * 3 * FLOATS_PER_VERTEX)
        val idx = ArrayList<Int>(faces.size * 3)
        var vi = 0
        for (f in faces) {
            val p0 = base[f[0]] * radius
            val p1 = base[f[1]] * radius
            val p2 = base[f[2]] * radius
            val n = (p1 - p0).cross(p2 - p0).normalized()
            val avgY = ((p0.y + p1.y + p2.y) / 3f) / radius.coerceAtLeast(1e-4f)
            val shade = Rgba.mix(color, Rgba.WHITE, (avgY * 0.35f + 0.15f).coerceIn(0f, 1f))
            for (p in listOf(p0, p1, p2)) {
                pushVertex(verts, p.x, p.y, p.z, n.x, n.y, n.z, shade)
                idx += vi++
            }
        }
        return pack(verts, idx)
    }

    /** Thin tube from point [a] to [b] — used for energy edges. */
    fun createCylinder(
        a: Vec3,
        b: Vec3,
        radius: Float = 0.004f,
        radialSegments: Int = 8,
        color: Rgba = Rgba.CYAN,
        alpha: Float = 1f
    ): MeshData {
        val axis = (b - a)
        val height = axis.length()
        if (height < 1e-5f) return pack(floatArrayOf(), intArrayOf())
        val dir = axis / height

        // Build orthonormal basis around dir
        val up = if (abs(dot(dir, Vec3.UP)) > 0.95f) Vec3(1f, 0f, 0f) else Vec3.UP
        val tangent = dir.cross(up).normalized()
        val bitangent = dir.cross(tangent).normalized()

        val verts = ArrayList<Float>((radialSegments + 1) * 2 * FLOATS_PER_VERTEX)
        val idx = ArrayList<Int>(radialSegments * 6)
        val rgba = Rgba(color.r, color.g, color.b, alpha)

        for (cap in 0..1) {
            val center = if (cap == 0) a else b
            for (s in 0..radialSegments) {
                val ang = 2f * PI.toFloat() * s / radialSegments
                val offset = tangent * (cos(ang) * radius) + bitangent * (sin(ang) * radius)
                val n = offset.normalized()
                val p = center + offset
                pushVertex(verts, p.x, p.y, p.z, n.x, n.y, n.z, rgba)
            }
        }
        val row = radialSegments + 1
        for (s in 0 until radialSegments) {
            val a0 = s
            val a1 = s + 1
            val b0 = row + s
            val b1 = row + s + 1
            idx += a0; idx += b0; idx += a1
            idx += a1; idx += b0; idx += b1
        }
        return pack(verts, idx)
    }

    /**
     * Torus in the XZ plane (optionally tilted) — orbital accent rings.
     */
    fun createTorus(
        majorRadius: Float,
        minorRadius: Float = 0.0045f,
        majorSegments: Int = 64,
        minorSegments: Int = 8,
        color: Rgba = Rgba.CYAN,
        alpha: Float = 0.85f
    ): MeshData {
        val verts = ArrayList<Float>((majorSegments + 1) * (minorSegments + 1) * FLOATS_PER_VERTEX)
        val idx = ArrayList<Int>(majorSegments * minorSegments * 6)
        val rgba = Rgba(color.r, color.g, color.b, alpha)

        for (i in 0..majorSegments) {
            val u = 2f * PI.toFloat() * i / majorSegments
            val cx = cos(u)
            val sz = sin(u)
            for (j in 0..minorSegments) {
                val v = 2f * PI.toFloat() * j / minorSegments
                val r = majorRadius + minorRadius * cos(v)
                val x = r * cx
                val y = minorRadius * sin(v)
                val z = r * sz
                val nx = cx * cos(v)
                val ny = sin(v)
                val nz = sz * cos(v)
                pushVertex(verts, x, y, z, nx, ny, nz, rgba)
            }
        }
        val row = minorSegments + 1
        for (i in 0 until majorSegments) {
            for (j in 0 until minorSegments) {
                val a = i * row + j
                val b = (i + 1) * row + j
                idx += a; idx += b; idx += a + 1
                idx += a + 1; idx += b; idx += b + 1
            }
        }
        return pack(verts, idx)
    }

    /**
     * Flat circular reticle ring lying on the XZ plane (Y-up),
     * used while hunting for a horizontal plane.
     */
    fun createReticle(radius: Float = 0.11f, thickness: Float = 0.006f): MeshData {
        return createTorus(
            majorRadius = radius,
            minorRadius = thickness,
            majorSegments = 72,
            minorSegments = 6,
            color = Rgba(0.30f, 0.91f, 0.88f, 1f),
            alpha = 0.55f
        )
    }

    /** Soft radial floor glow disc (pre-harmony ambience). */
    fun createDisc(radius: Float, color: Rgba, alpha: Float = 0.25f, segments: Int = 48): MeshData {
        val verts = ArrayList<Float>((segments + 2) * FLOATS_PER_VERTEX)
        val idx = ArrayList<Int>(segments * 3)
        val rgba = Rgba(color.r, color.g, color.b, alpha)
        // center
        pushVertex(verts, 0f, 0f, 0f, 0f, 1f, 0f, rgba)
        for (i in 0..segments) {
            val a = 2f * PI.toFloat() * i / segments
            val x = cos(a) * radius
            val z = sin(a) * radius
            pushVertex(verts, x, 0f, z, 0f, 1f, 0f, rgba)
        }
        for (i in 1..segments) {
            idx += 0; idx += i; idx += i + 1
        }
        return pack(verts, idx)
    }

    /**
     * Compose a node mesh with a subtle inner core + outer shell feel
     * by emitting two concentric spheres as one buffer.
     */
    fun createNodeMesh(radius: Float = 0.018f, color: Rgba = Rgba.CYAN): MeshData {
        val outer = createIcosphere(radius, subdivisions = 1, color = color)
        val inner = createIcosphere(radius * 0.45f, subdivisions = 0, color = Rgba.WHITE)
        return merge(outer, inner)
    }

    /** Merge two meshes into one buffer (indices rebased). */
    fun merge(a: MeshData, b: MeshData): MeshData {
        if (a.vertices.isEmpty()) return b
        if (b.vertices.isEmpty()) return a
        val v = FloatArray(a.vertices.size + b.vertices.size)
        System.arraycopy(a.vertices, 0, v, 0, a.vertices.size)
        System.arraycopy(b.vertices, 0, v, a.vertices.size, b.vertices.size)
        val offset = a.vertexCount
        val idx = IntArray(a.indices.size + b.indices.size)
        System.arraycopy(a.indices, 0, idx, 0, a.indices.size)
        for (i in b.indices.indices) {
            idx[a.indices.size + i] = b.indices[i] + offset
        }
        return MeshData(v, idx, a.vertexCount + b.vertexCount)
    }

    /**
     * Energy ribbon along an edge: a slightly inflated tube used while a
     * pulse is travelling (drawn additively).
     */
    fun createEdgeRibbon(a: Vec3, b: Vec3, thickness: Float = 0.008f): MeshData {
        return createCylinder(
            a, b,
            radius = thickness,
            radialSegments = 6,
            color = Rgba.CYAN,
            alpha = 0.9f
        )
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private fun pushVertex(
        out: MutableList<Float>,
        x: Float, y: Float, z: Float,
        nx: Float, ny: Float, nz: Float,
        color: Rgba
    ) {
        out += x; out += y; out += z
        out += nx; out += ny; out += nz
        out += color.r; out += color.g; out += color.b; out += color.a
    }

    private fun pack(verts: List<Float>, idx: List<Int>): MeshData {
        return MeshData(
            vertices = verts.toFloatArray(),
            indices = idx.toIntArray(),
            vertexCount = if (FLOATS_PER_VERTEX == 0) 0 else verts.size / FLOATS_PER_VERTEX
        )
    }

    private fun pack(verts: FloatArray, idx: IntArray): MeshData {
        return MeshData(
            vertices = verts,
            indices = idx,
            vertexCount = if (FLOATS_PER_VERTEX == 0) 0 else verts.size / FLOATS_PER_VERTEX
        )
    }

    private fun abs(v: Float) = if (v < 0f) -v else v
    private fun dot(a: Vec3, b: Vec3) = a.dot(b)
}
