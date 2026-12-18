package com.simoria.rendering

import android.opengl.GLES30
import com.simoria.world.VoxelMeshBuilder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer

/**
 * Uploads [VoxelMeshBuilder.MeshData] into VBO/IBO and draws it.
 * Layout: pos(3) normal(3) color(4) — 10 floats per vertex.
 *
 * All uploads stage through a shared direct scratch buffer (resized only when
 * a larger mesh appears), so per-frame/chunk rebuilds never allocate Java
 * byte buffers. GL calls always run on the single GLSurfaceView thread.
 */
class GLMesh(
    mesh: VoxelMeshBuilder.MeshData,
    private val dynamic: Boolean = false
) {

    private var vao = 0
    private var vbo = 0
    private var ibo = 0
    private var indexCount = 0
    private var vertexCapacityFloats = 0
    private var indexCapacity = 0
    private var valid = false

    init {
        if (mesh.vertexCount > 0 && mesh.indexCount > 0) {
            upload(mesh)
            valid = true
        }
    }

    val isEmpty: Boolean get() = !valid || indexCount == 0

    /**
     * Replace geometry. When [dynamic], reuses existing GL buffers if large enough
     * so per-frame entity animation and chunk edits do not thrash GPU allocations.
     */
    fun update(mesh: VoxelMeshBuilder.MeshData) {
        if (mesh.vertexCount <= 0 || mesh.indexCount <= 0) {
            indexCount = 0
            return
        }
        if (!valid || !dynamic) {
            delete()
            upload(mesh)
            valid = true
            return
        }
        GLES30.glBindVertexArray(vao)
        val vertFloats = mesh.vertexCount * VoxelMeshBuilder.FLOATS_PER_VERTEX
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        val vertexBuffer = UploadScratch.floatBuffer(vertFloats, mesh.vertices)
        if (vertFloats > vertexCapacityFloats) {
            GLES30.glBufferData(
                GLES30.GL_ARRAY_BUFFER,
                vertFloats * 4,
                vertexBuffer,
                GLES30.GL_DYNAMIC_DRAW
            )
            vertexCapacityFloats = vertFloats
        } else {
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, vertFloats * 4, vertexBuffer)
        }

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
        val idxCount = mesh.indexCount
        val indexBuffer = UploadScratch.intBuffer(idxCount, mesh.indices)
        if (idxCount > indexCapacity) {
            GLES30.glBufferData(
                GLES30.GL_ELEMENT_ARRAY_BUFFER,
                idxCount * 4,
                indexBuffer,
                GLES30.GL_DYNAMIC_DRAW
            )
            indexCapacity = idxCount
        } else {
            GLES30.glBufferSubData(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0, idxCount * 4, indexBuffer)
        }
        indexCount = idxCount
        GLES30.glBindVertexArray(0)
    }

    private fun upload(mesh: VoxelMeshBuilder.MeshData) {
        val vaoArr = IntArray(1)
        val bufArr = IntArray(2)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        GLES30.glGenBuffers(2, bufArr, 0)
        vao = vaoArr[0]
        vbo = bufArr[0]
        ibo = bufArr[1]
        val vertFloats = mesh.vertexCount * VoxelMeshBuilder.FLOATS_PER_VERTEX
        val idxTotal = mesh.indexCount
        indexCount = idxTotal
        vertexCapacityFloats = vertFloats
        indexCapacity = idxTotal

        GLES30.glBindVertexArray(vao)

        val vertexBuffer = UploadScratch.floatBuffer(vertFloats, mesh.vertices)
        val usage = if (dynamic) GLES30.GL_DYNAMIC_DRAW else GLES30.GL_STATIC_DRAW
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            vertFloats * 4,
            vertexBuffer,
            usage
        )

        val indexBuffer = UploadScratch.intBuffer(idxTotal, mesh.indices)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES30.glBufferData(
            GLES30.GL_ELEMENT_ARRAY_BUFFER,
            idxTotal * 4,
            indexBuffer,
            usage
        )

        val stride = VoxelMeshBuilder.FLOATS_PER_VERTEX * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, stride, 24)

        GLES30.glBindVertexArray(0)
    }

    /** Returns true when a draw call was actually issued. */
    fun draw(): Boolean {
        if (!valid || indexCount == 0) return false
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, indexCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glBindVertexArray(0)
        return true
    }

    fun delete() {
        if (!valid) return
        GLES30.glDeleteBuffers(2, intArrayOf(vbo, ibo), 0)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        valid = false
        indexCount = 0
    }

    /**
     * Shared direct staging buffers (GL thread only). Reused across meshes so
     * uploads allocate nothing in steady state.
     */
    private object UploadScratch {
        private var bytes: ByteBuffer? = null
        private var floats: FloatBuffer? = null
        private var ints: IntBuffer? = null

        fun floatBuffer(count: Int, src: FloatArray): FloatBuffer {
            val need = count * 4
            var b = bytes
            if (b == null || b.capacity() < need) {
                b = ByteBuffer.allocateDirect(maxOf(need, 64 * 1024)).order(ByteOrder.nativeOrder())
                bytes = b
                floats = b.asFloatBuffer()
                ints = b.asIntBuffer()
            }
            val fb = floats!!
            fb.clear()
            fb.put(src, 0, count)
            fb.position(0)
            return fb
        }

        fun intBuffer(count: Int, src: IntArray): IntBuffer {
            val need = count * 4
            var b = bytes
            if (b == null || b.capacity() < need) {
                b = ByteBuffer.allocateDirect(maxOf(need, 64 * 1024)).order(ByteOrder.nativeOrder())
                bytes = b
                floats = b.asFloatBuffer()
                ints = b.asIntBuffer()
            }
            val ib = ints!!
            ib.clear()
            ib.put(src, 0, count)
            ib.position(0)
            return ib
        }
    }

    companion object {
        fun uploadSafe(mesh: VoxelMeshBuilder.MeshData): GLMesh = GLMesh(mesh)
    }
}
