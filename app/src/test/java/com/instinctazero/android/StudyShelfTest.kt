package com.instinctazero.android

import android.content.Context
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class StudyShelfTest {
    @Test fun hintsRejectImmediateTakebacksButKeepAnIndependentRoute() {
        val ctx=RuntimeEnvironment.getApplication()
        val books=RepertoireStore(ctx)
        val shelf=StudyShelf(StudyDatabase(ctx.filesDir,ctx.getSharedPreferences("hints",Context.MODE_PRIVATE)),books)
        val file=shelf.importFile("Routes.pgn","1.d4 d5 2.c4 e6 3.Nf3 Nf6 *".reader()).getString("file")
        val id=shelf.run(JSONObject().put("action","link").put("file",file).put("side","black")).getString("rep")
        val at=listOf("d2d4","d7d5","g1f3","g8f6").fold(RepertoireStore.START_POSITION) { fen,u->
            RepertoireLegalMoves.from(fen).first { it.uci==u }.fen
        }
        val q=JSONObject().put("fen",at).put("selected",org.json.JSONArray().put(id))
        fun suggestions()=books.routes(q,null).getJSONArray("routes").toString()
        assertTrue(suggestions().contains("f3g1"))
        q.put("last","g8f6")
        assertFalse(suggestions().contains("f3g1"))
        q.put("previous","g1f3")
        assertTrue(suggestions().contains("c2c4"))
    }

    @Test fun clipboardAndExistingCourses() {
        val ctx=RuntimeEnvironment.getApplication()
        val studies=StudyDatabase(ctx.filesDir,ctx.getSharedPreferences("clip",Context.MODE_PRIVATE))
        val shelf=StudyShelf(studies,RepertoireStore(ctx),ctx.cacheDir)
        assertNull(StudyShelf.clipboard("1. Hello"))
        assertEquals("fen",StudyShelf.clipboard(RepertoireStore.START_POSITION)?.first)
        val pgn="1.e4 c5 (1...e5) *"
        assertEquals("pgn",StudyShelf.clipboard(pgn)?.first)
        val file=shelf.importFile("Test.pgn",pgn.reader()).getString("file")
        studies.open().use { it.execSQL("DELETE FROM course_sources WHERE file=?",arrayOf(file)) }
        assertEquals(file,shelf.importFile("Test.pgn",pgn.reader()).getString("file"))
        assertEquals(file,shelf.importFile("Renamed.pgn",pgn.reader()).getString("file"))
        val other=shelf.importFile("Test.pgn","1.e4 e5 *".reader()).getString("file")
        assertNotEquals(file,other)
        val change=JSONObject().put("action","file_visibility").put("file",file).put("closed",true)
        fun closed():List<String> {
            val files=StudyShelf(studies,RepertoireStore(ctx)).run(JSONObject().put("action","library").put("section","library")).getJSONArray("files")
            return (0 until files.length()).map(files::getJSONObject).filter { it.getBoolean("closed") }.map { it.getString("file") }
        }
        shelf.run(change)
        assertEquals(listOf(file),closed())
        shelf.run(change.put("closed",false))
        assertTrue(closed().isEmpty())
        shelf.run(change.put("closed",true))
        assertEquals(file,shelf.importFile("Test.pgn",pgn.reader()).getString("file"))
        assertTrue(closed().isEmpty())
        assertEquals(3,shelf.run(JSONObject().put("action","open").put("file",file).put("n",1)).getJSONArray("nodes").length())
    }

    @Test fun chapterRoundTripSearchAndLink() {
        val ctx=RuntimeEnvironment.getApplication()
        val studies=StudyDatabase(ctx.filesDir,ctx.getSharedPreferences("shelf",Context.MODE_PRIVATE))
        val books=RepertoireStore(ctx)
        val shelf=StudyShelf(studies,books)
        val file=shelf.importFile("Examples.pgn","""
          [Event "One"]
          [White "Opponent"]
          [Black "Player"]
          [Result "*"]

          1.e4 c5 { [Gc8-b7] } (1...e5 2.Nf3 (2.d4)) 2.Nf3 $1 *

          [Event "Two"]

          1.Nf3 c5 2.e4 *
        """.trimIndent().reader()).getString("file")
        fun run(action:String)=JSONObject().put("action",action).put("file",file)
        assertEquals(2,shelf.run(run("list")).getJSONArray("rows").length())
        val board=shelf.run(run("open").put("n",1))
        assertEquals("One",board.getString("title"))
        assertEquals(6,board.getJSONArray("nodes").length())
        val end=board.getJSONArray("nodes").let { nodes ->
            (0 until nodes.length()).map(nodes::getJSONObject).first { it.getString("p")=="2" }.getString("fen")
        }
        assertEquals(2,shelf.run(run("search").put("fen",end)).getJSONArray("hits").length())
        val rep=shelf.run(run("link").put("side","black")).getString("rep")
        val edited=shelf.run(run("open").put("rep",rep).put("n",1))
        assertTrue(edited.getBoolean("black"))
        val marker=books.markers(JSONObject().put("fen",end).put("before",board.getJSONArray("nodes").getJSONObject(1).getString("fen"))
            .put("move","g1f3").put("selected",org.json.JSONArray().put(rep)))
        assertEquals("transposition",marker.getJSONArray("results").getJSONObject(0).getString("arrival"))
        val out=StringBuilder()
        shelf.export(run("export"),out)
        val parsed=mutableListOf<Chapter>()
        Chapter.read(out.toString().reader(),parsed::add)
        assertEquals(2,parsed.size)
        assertEquals(7,parsed[0].nodes.size)
        assertTrue(out.contains("[Gc8-b7]"))
        assertTrue(out.contains("$"+"1"))
    }
}
