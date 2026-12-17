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
        if (mesh.vertexCount > 0 && mesh.indices.isNotEmpty()) {
            upload(mesh)
            valid = true
        }
    }

    val isEmpty: Boolean get() = !valid || indexCount == 0

    /**
     * Replace geometry. When [dynamic], reuses existing GL buffers if large enough
     * so per-frame entity animation does not thrash GPU allocations.
     */
    fun update(mesh: VoxelMeshBuilder.MeshData) {
        if (mesh.vertexCount <= 0 || mesh.indices.isEmpty()) {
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
        val vertFloats = mesh.vertices.size
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        if (vertFloats > vertexCapacityFloats) {
            val vertexBuffer: FloatBuffer = ByteBuffer
                .allocateDirect(vertFloats * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(mesh.vertices)
                    position(0)
                }
            GLES30.glBufferData(
                GLES30.GL_ARRAY_BUFFER,
                vertFloats * 4,
                vertexBuffer,
                GLES30.GL_DYNAMIC_DRAW
            )
            vertexCapacityFloats = vertFloats
        } else {
            val vertexBuffer: FloatBuffer = ByteBuffer
                .allocateDirect(vertFloats * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(mesh.vertices)
                    position(0)
                }
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, vertFloats * 4, vertexBuffer)
        }

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
        if (mesh.indices.size > indexCapacity) {
            val indexBuffer: IntBuffer = ByteBuffer
                .allocateDirect(mesh.indices.size * 4)
                .order(ByteOrder.nativeOrder())
                .asIntBuffer()
                .apply {
                    put(mesh.indices)
                    position(0)
                }
            GLES30.glBufferData(
                GLES30.GL_ELEMENT_ARRAY_BUFFER,
                mesh.indices.size * 4,
                indexBuffer,
                GLES30.GL_DYNAMIC_DRAW
            )
            indexCapacity = mesh.indices.size
        } else {
            val indexBuffer: IntBuffer = ByteBuffer
                .allocateDirect(mesh.indices.size * 4)
                .order(ByteOrder.nativeOrder())
                .asIntBuffer()
                .apply {
                    put(mesh.indices)
                    position(0)
                }
            GLES30.glBufferSubData(
                GLES30.GL_ELEMENT_ARRAY_BUFFER,
                0,
                mesh.indices.size * 4,
                indexBuffer
            )
        }
        indexCount = mesh.indices.size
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
        indexCount = mesh.indices.size
        vertexCapacityFloats = mesh.vertices.size
        indexCapacity = mesh.indices.size

        GLES30.glBindVertexArray(vao)

        val vertexBuffer: FloatBuffer = ByteBuffer
            .allocateDirect(mesh.vertices.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(mesh.vertices)
                position(0)
            }

        val usage = if (dynamic) GLES30.GL_DYNAMIC_DRAW else GLES30.GL_STATIC_DRAW
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            mesh.vertices.size * 4,
            vertexBuffer,
            usage
        )

        val indexBuffer: IntBuffer = ByteBuffer
            .allocateDirect(mesh.indices.size * 4)
            .order(ByteOrder.nativeOrder())
            .asIntBuffer()
            .apply {
                put(mesh.indices)
                position(0)
            }

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES30.glBufferData(
            GLES30.GL_ELEMENT_ARRAY_BUFFER,
            mesh.indices.size * 4,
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

    fun draw() {
        if (!valid || indexCount == 0) return
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, indexCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glBindVertexArray(0)
    }

    fun delete() {
        if (!valid) return
        GLES30.glDeleteBuffers(2, intArrayOf(vbo, ibo), 0)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        valid = false
        indexCount = 0
    }

    companion object {
        fun uploadSafe(mesh: VoxelMeshBuilder.MeshData): GLMesh = GLMesh(mesh)
    }
}
