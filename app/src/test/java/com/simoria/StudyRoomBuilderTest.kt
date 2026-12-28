package com.simoria

import com.simoria.rendering.StudyRoomBuilder
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Low-poly study room is static geometry around the World-Table:
 * non-empty shell + dressing meshes, floor/ceiling span, box-only layout.
 */
class StudyRoomBuilderTest {

    @Test
    fun roomMeshesAreNonEmpty() {
        val room = StudyRoomBuilder.build()
        assertTrue("shell has vertices", room.shell.vertexCount > 0)
        assertTrue("shell has indices", room.shell.indexCount > 0)
        assertTrue("dressing has vertices", room.dressing.vertexCount > 0)
        assertTrue("dressing has indices", room.dressing.indexCount > 0)
    }

    @Test
    fun roomStaysLowPoly() {
        val room = StudyRoomBuilder.build()
        // Deliberately boxy: well under a few thousand verts for mobile.
        assertTrue(
            "shell verts ${room.shell.vertexCount} stay low-poly",
            room.shell.vertexCount < 8_000
        )
        assertTrue(
            "dressing verts ${room.dressing.vertexCount} stay low-poly",
            room.dressing.vertexCount < 4_000
        )
    }

    @Test
    fun floorAndCeilingMatchTableFraming() {
        assertTrue(StudyRoomBuilder.FLOOR_Y < 0f)
        assertTrue(StudyRoomBuilder.CEIL_Y > 1.5f)
        assertTrue(StudyRoomBuilder.ROOM_RX > 2.5f)
        assertTrue(StudyRoomBuilder.ROOM_RZ > 2.5f)
    }
}
