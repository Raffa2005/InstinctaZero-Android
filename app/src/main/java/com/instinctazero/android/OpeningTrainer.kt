package com.instinctazero.android

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Confined to the repertoire executor. Cards reference positions, never rebuilt node ids. */
internal class OpeningTrainer(private val store:RepertoireStore, folder:File,
                              private val clock:()->Long=System::currentTimeMillis) {
    private val file=File(folder,"opening-reviews.sqlite")
    private fun database()=SQLiteDatabase.openOrCreateDatabase(file,null).apply {
        execSQL("CREATE TABLE IF NOT EXISTS schedule(card TEXT PRIMARY KEY, last INTEGER, stability REAL, difficulty REAL, due INTEGER)")
        execSQL("CREATE TABLE IF NOT EXISTS attempts(token TEXT PRIMARY KEY, card TEXT, at INTEGER, correct INTEGER, path TEXT, source TEXT)")
        execSQL("CREATE TABLE IF NOT EXISTS options(id INTEGER PRIMARY KEY, value TEXT)")
    }
    private data class Step(val parent:Step?,val fen:String,val uci:String,val san:String,val optional:Boolean) {
        fun path()=generateSequence(this){it.parent}.takeWhile { it.uci.isNotEmpty() }.toList().asReversed()
    }
    private class Card(val rep:String,val name:String,val before:Step,val move:String,val san:String,val role:String) {
        val key=rep+"|"+before.fen+"|"+move
    }
    private data class Edge(val fen:String,val move:String,val san:String,val active:Boolean,val optional:Boolean,val kind:String,val inaccurate:Boolean)
    private var queue=listOf<Card>()
    private var index=0
    private var session=""
    private var drill=false

    fun handle(q:JSONObject):JSONObject {
        return when(q.getString("action")) {
            "training_catalog" -> store.catalog().put("options",database().use { db ->
                db.rawQuery("SELECT value FROM options WHERE id=1",null).use { if(it.moveToFirst())JSONObject(it.getString(0)) else JSONObject() }
            })
            "training_options" -> {
                val value=q.getJSONObject("options").toString()
                require(value.length<=32768)
                database().use { it.execSQL("INSERT OR REPLACE INTO options VALUES(1,?)",arrayOf(value)) }
                JSONObject()
            }
            "training_start" -> start(q)
            "training_stop" -> {queue=emptyList();session="";JSONObject()}
            "training_grade" -> grade(q)
            "training_next" -> {
                require(q.getString("token")==token() && index<queue.size)
                index++
                current()
            }
            else -> throw IllegalArgumentException("Invalid training action")
        }
    }
    private fun token()=session+":"+index
    private fun current():JSONObject {
        val result=JSONObject().put("total",queue.size).put("index",index)
        val card=queue.getOrNull(index) ?: return result
        val route=card.before.path()
        // Give the board the actual route, not a flat SAN caption. Comments are
        // fetched by the ordinary repertoire tab only when it is opened.
        val root=route.firstOrNull()?.parent ?: card.before
        store.librarySource().use { db ->
            val book=RepertoireIndexedBook(db,card.rep)
            val alternatives=book.edges(card.before.fen).filter { it.active && !book.deleted(it) && it.uci!=card.move }
            result.put("others",JSONArray(alternatives.map { it.uci }))
        }
        return result.put("token",token()).put("name",card.name).put("fen",card.before.fen)
            .put("answer",card.move).put("san",card.san).put("role",card.role).put("rep",card.rep)
            .put("root",root.fen).put("moves",JSONArray(route.map { it.uci })).put("last",card.before.uci)
    }

    private fun start(q:JSONObject):JSONObject {
        queue=emptyList();index=0;session=UUID.randomUUID().toString()
        val settings=q.getJSONObject("options")
        val ids=settings.getJSONArray("ids")
        require(ids.length() in 1..128 && settings.toString().length<=32768)
        val selected=(0 until ids.length()).map { ids.getString(it) }.toSet()
        drill=q.optBoolean("drill")
        val branch=q.optString("branch").takeIf { it.isNotBlank() }?.let(RepertoireStore::position)
        val cards=LinkedHashMap<String,Card>()
        val now=clock()
        val due=hashMapOf<String,Long>()
        database().use { db ->
            db.execSQL("INSERT OR REPLACE INTO options VALUES(1,?)",arrayOf(settings.toString()))
            db.rawQuery("SELECT card,due FROM schedule",null).use { while(it.moveToNext())due[it.getString(0)]=it.getLong(1) }
        }
        store.librarySource().use { db ->
            for(rep in selected) collect(db,rep,branch,settings.optBoolean("alternatives"),cards)
        }
        var fresh=0;var ready=0;var next=Long.MAX_VALUE
        // Never order by due date within a branch. Walk the repertoire in playing
        // order, skipping already-known context but not skipping prerequisites.
        queue=cards.values.filter { card ->
            val date=due[card.key]
            when {
                date==null -> { fresh++;true }
                date<=now -> { ready++;true }
                else -> {next=minOf(next,date);drill}
            }
        }
        return current().put("available",cards.size).put("due",ready).put("new",fresh)
            .also { if(next!=Long.MAX_VALUE)it.put("next",next) }
    }

    private fun collect(db:SQLiteDatabase,rep:String,branch:String?,alternatives:Boolean,cards:MutableMap<String,Card>) {
        val (name,colour)=db.rawQuery("SELECT name,side FROM uz_library WHERE rep=?",arrayOf(rep)).use {
            if(!it.moveToFirst())return
            it.getString(0) to if(it.getString(1)=="black")'b' else 'w'
        }
        // Keep the source tree separate from the position union. Only personal
        // position edges can be attached across distinct occurrence paths.
        val local=hashMapOf<String,MutableList<Edge>>()
        val preferred=hashMapOf<String,String>()
        val roots=mutableListOf<Pair<Int,Step>>()
        val children=hashMapOf<Int,MutableList<Pair<Int,Edge>>>()
        // A course may flag a candidate with ?, ?? or ?! inside an illustration.
        // Such a move must not be required as the response.
        val glyphs=if("nags" in RepertoirePositionBook.readColumns(db))"n.nags" else "NULL"
        val inaccurate=Regex("""\b[246]\b""")
        db.rawQuery("""SELECT o.origin,o.ordinal,n.parent_id,CASE WHEN o.origin=2 THEN o.before_fen END,
                   o.fen,o.uci,o.san,o.active,o.optional,o.kind,$glyphs
            FROM uz_occurrences o LEFT JOIN nodes n ON o.origin=0 AND n.id=o.ordinal
            WHERE o.rep=? AND o.allowed=1
            AND (o.origin!=2 OR NOT EXISTS (SELECT 1 FROM uz_entries e WHERE e.rep=o.rep AND e.entry_key=o.path AND (e.deleted=1 OR e.kind='analysis')))
            ORDER BY o.origin,o.ordinal""",arrayOf(rep)).use { r ->
            while(r.moveToNext()) {
                val id=r.getInt(1)
                if(r.getString(5).isEmpty()) {
                    if(r.getInt(7)==1)roots.add(id to Step(null,r.getString(4),"","",false))
                    continue
                }
                val edge=Edge(r.getString(4),r.getString(5),r.getString(6),r.getInt(7)==1,r.getInt(8)==1,r.getString(9),r.getString(10)?.let(inaccurate::containsMatchIn)==true)
                if(!StudyDatabase.uciPattern.matches(edge.move))continue
                if(r.getInt(0)==2) local.getOrPut(r.getString(3)){mutableListOf()}.add(edge)
                else children.getOrPut(r.getInt(2)){mutableListOf()}.add(id to edge)
            }
        }
        val illustrative=hashSetOf<String>()
        db.rawQuery("""SELECT "before",uci,kind FROM uz_entries WHERE rep=? AND valid_edge=1
            AND kind IN ('main','refutation','information') AND deleted IS NOT 1""",arrayOf(rep)).use {
            while(it.moveToNext()) {
                if(it.getString(2)=="main")preferred[it.getString(0)]=it.getString(1)
                else illustrative.add(it.getString(0)+"|"+it.getString(1))
            }
        }
        val informational=setOf("refutation","information","analysis")
        val visitedLocal=hashSetOf<String>()
        fun walk(id:Int?,at:Step,inScope:Boolean,allowed:Boolean,depth:Int) {
            if(depth>512)return
            val scope=inScope || at.fen==branch
            val own=at.fen.substringAfter(' ').firstOrNull()==colour
            val source=if(id==null)emptyList() else children[id].orEmpty()
            val additions=local[at.fen].orEmpty()
            val chosen=preferred[at.fen]
            val main=source.any {it.second.active && !it.second.optional} || additions.any {it.active && !it.optional}
            fun visit(child:Int?,edge:Edge) {
                val next=Step(at,edge.fen,edge.move,edge.san,edge.optional)
                if(!edge.active) {
                    // Only the first crossing counts. Never schedule our own bad
                    // move or blindly turn the entire explanatory tail into answers.
                    if(!own && edge.kind in informational && (scope && allowed || edge.fen==branch)) {
                        val replies=(if(child==null)emptyList() else children[child].orEmpty()).map { it.second }+local[edge.fen].orEmpty()
                        val choices=replies.filter { !it.inaccurate && it.kind!="model_game" && it.kind!="refutation" &&
                            edge.fen+"|"+it.move !in illustrative }.distinctBy { it.move }
                        val reply=choices.firstOrNull { it.move==preferred[edge.fen] } ?: choices.singleOrNull() ?: return
                        val card=Card(rep,name,next,reply.move,reply.san,"response")
                        cards.putIfAbsent(card.key,card)
                    }
                    return
                }
                val optional=own && (if(chosen!=null)edge.move!=chosen else edge.optional && (!at.optional || main))
                val include=allowed && (alternatives || !optional)
                if(scope && own && include) {
                    val card=Card(rep,name,at,edge.move,edge.san,if(optional)"alternative" else "main")
                    cards.putIfAbsent(card.key,card)
                }
                if(include || !scope)walk(child,next,scope,include || (!scope && next.fen==branch),depth+1)
            }
            for((child,edge) in source)visit(child,edge)
            if(additions.isNotEmpty() && (allowed || !scope) && visitedLocal.add(if(scope)at.fen else "outside:"+at.fen))
                for(edge in additions)visit(null,edge)
        }
        for((id,root) in roots)walk(id,root,branch==null,true,0)
        // Explicit new lines may start beyond an informational source cutoff.
        // Train the saved continuation, never the preceding illustrative moves.
        if(local.isNotEmpty())db.rawQuery("""SELECT "before" FROM uz_entries WHERE rep=? AND anchored=1
            AND added=1 AND deleted IS NOT 1 AND valid_edge=1""",arrayOf(rep)).use { rows ->
            while(rows.moveToNext()) {
                val fen=rows.getString(0)
                if(fen !in visitedLocal)walk(null,Step(null,fen,"","",false),branch==null,true,0)
            }
        }
    }

    private fun grade(q:JSONObject):JSONObject {
        require(!drill && q.getString("token")==token() && index<queue.size)
        val card=queue[index]
        val correct=q.getBoolean("correct")
        val now=clock()
        database().use { db ->
            db.beginTransaction()
            try {
                val last=db.rawQuery("SELECT last,stability,difficulty,due FROM schedule WHERE card=?",arrayOf(card.key)).use {
                    if(it.moveToFirst())ReviewSchedule(it.getLong(0),it.getDouble(1),it.getDouble(2),it.getLong(3)) else null
                }
                val next=ReviewSchedule.next(last,now,correct)
                val path=card.before.path().joinToString(" "){it.uci}
                db.execSQL("INSERT OR IGNORE INTO attempts VALUES(?,?,?,?,?,?)",
                    arrayOf(token(),card.key,now,if(correct)1 else 0,path,"review"))
                val inserted=db.compileStatement("SELECT changes()").use { it.simpleQueryForLong()>0 }
                if(inserted)db.execSQL("INSERT OR REPLACE INTO schedule VALUES(?,?,?,?,?)",
                    arrayOf(card.key,next.last,next.stability,next.difficulty,next.due))
                db.setTransactionSuccessful()
                return JSONObject().put("due",if(inserted)next.due else last?.due)
            } finally {db.endTransaction()}
        }
    }
}
