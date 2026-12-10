package dev.analogforest

/**
 * Procedural 9 mm pistol (Glock-like silhouette), built from boxes.
 * Local frame matches SoldierRig.socket: origin at the right grip, +X along the barrel,
 * +Y up, +Z to the right side of the gun. Units: metres.
 * Winding is not guaranteed, so draw it with back-face culling off.
 */
object Pistol {

    private fun face(m: MeshData, p0: V3, p1: V3, p2: V3, p3: V3, n: V3) {
        val base = m.vertexCount
        m.vert(p0, n, 0f, 0f)
        m.vert(p1, n, 1f, 0f)
        m.vert(p2, n, 1f, 1f)
        m.vert(p3, n, 0f, 1f)
        m.tri(base, base + 1, base + 2)
        m.tri(base, base + 2, base + 3)
    }

    /** Axis-aligned box centred at [c] with half extents [h]; flat normals per face. */
    private fun box(m: MeshData, c: V3, h: V3) {
        val x0 = c.x - h.x; val x1 = c.x + h.x
        val y0 = c.y - h.y; val y1 = c.y + h.y
        val z0 = c.z - h.z; val z1 = c.z + h.z
        face(m, V3(x1, y0, z0), V3(x1, y1, z0), V3(x1, y1, z1), V3(x1, y0, z1), V3(1f, 0f, 0f))
        face(m, V3(x0, y0, z1), V3(x0, y1, z1), V3(x0, y1, z0), V3(x0, y0, z0), V3(-1f, 0f, 0f))
        face(m, V3(x0, y1, z0), V3(x0, y1, z1), V3(x1, y1, z1), V3(x1, y1, z0), V3(0f, 1f, 0f))
        face(m, V3(x0, y0, z1), V3(x0, y0, z0), V3(x1, y0, z0), V3(x1, y0, z1), V3(0f, -1f, 0f))
        face(m, V3(x0, y0, z1), V3(x1, y0, z1), V3(x1, y1, z1), V3(x0, y1, z1), V3(0f, 0f, 1f))
        face(m, V3(x1, y0, z0), V3(x0, y0, z0), V3(x0, y1, z0), V3(x1, y1, z0), V3(0f, 0f, -1f))
    }

    /** Frame, slide, grip, magazine, barrel tip and front sight. */
    fun mesh(): MeshData {
        val m = MeshData()
        // grip: the part the right hand wraps, hanging below the origin
        box(m, V3(-0.01f, -0.05f, 0f), V3(0.02f, 0.05f, 0.017f))
        // frame and slide: long low block over the grip
        box(m, V3(0.07f, 0.035f, 0f), V3(0.11f, 0.022f, 0.02f))
        // rear of the slide, a little taller
        box(m, V3(-0.02f, 0.045f, 0f), V3(0.02f, 0.02f, 0.02f))
        // magazine, in the grip bottom
        box(m, V3(-0.01f, -0.14f, 0f), V3(0.017f, 0.035f, 0.016f))
        // barrel tip, slightly below the slide centre
        box(m, V3(0.19f, 0.025f, 0f), V3(0.02f, 0.012f, 0.012f))
        // front sight
        box(m, V3(0.17f, 0.06f, 0f), V3(0.005f, 0.006f, 0.002f))
        return m
    }
}
