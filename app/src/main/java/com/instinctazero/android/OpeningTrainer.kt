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
    private data class Step(val parent:Step?,val fen:String,val uci:String,val san:String,val optional:Boolean,val choice:Boolean=false) {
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
            "training_start" -> plan(q,false)
            "training_stats" -> plan(q,true)
            "training_close" -> {
                queue=emptyList();session="";forest=emptyList();selection=emptySet()
                progress.clear();stats=Progress(emptyList(),0);JSONObject()
            }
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
        val result=JSONObject().put("stats",stats.json()).put("total",queue.size).put("index",index)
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
            .put("new",!progress.containsKey(card.key)).put("root",root.fen).put("moves",JSONArray(route.map { it.uci })).put("last",card.before.uci)
    }

    // Cache one selected repertoire forest, never one copy per branch. Walk
    // occurrence ancestry before collapsing transpositions to a single review.
    private var selection=emptySet<String>()
    private var revision=-1L
    private var forest=listOf<Card>()
    private val progress=hashMapOf<String,ReviewSchedule>()
    private var stats=Progress(emptyList(),0)
    private fun load(options:JSONObject) {
        val raw=options.getJSONArray("ids")
        require(raw.length() in 1..128 && options.toString().length<=32768)
        val ids=(0 until raw.length()).map { raw.getString(it) }.toSet()
        if(selection==ids && revision==UnifiedRepertoireDatabase.generation.get())return
        val cards=mutableListOf<Card>()
        val snapshot=store.librarySource().use { db ->
            val generation=UnifiedRepertoireDatabase.generation.get()
            for(rep in ids)collect(db,rep,cards)
            generation
        }
        val state=hashMapOf<String,ReviewSchedule>()
        database().use { db ->
            db.rawQuery("SELECT card,last,stability,difficulty,due FROM schedule",null).use {
                while(it.moveToNext())state[it.getString(0)]=ReviewSchedule(it.getLong(1),it.getDouble(2),it.getDouble(3),it.getLong(4))
            }
        }
        progress.clear();progress.putAll(state)
        forest=cards;selection=ids;revision=snapshot
    }
    private fun eligible(card:Card,branch:String?,alternatives:Boolean):Boolean {
        if(!alternatives && card.role=="alternative")return false
        var node:Step?=card.before
        while(node!=null){
            if(node.fen==branch)return true
            if(!alternatives && node.choice)return false
            node=node.parent
        }
        return branch==null
    }
    private inner class Progress(cards:List<Card>,val now:Long) {
        val positions=cards.groupBy { it.before.fen }
        val counts=IntArray(3)
        var due=0
        fun count(fen:String,delta:Int) {
            var unseen=true;var known=true;var ready=false
            for(card in positions.getValue(fen)){
                val state=progress[card.key]
                if(state!=null)unseen=false
                if(state==null || state.due-state.last<7*ReviewSchedule.DAY)known=false
                if(state!=null && state.due<=now)ready=true
            }
            counts[if(unseen)0 else if(known)2 else 1]+=delta
            if(ready)due+=delta
        }
        init { for(fen in positions.keys)count(fen,1) }
        fun json()=JSONObject().put("positions",positions.size).put("new",counts[0]).put("learning",counts[1])
            .put("known",counts[2]).put("due",due)
    }

    private fun plan(q:JSONObject,preview:Boolean):JSONObject {
        val settings=q.getJSONObject("options")
        load(settings)
        val branch=q.optString("branch").takeIf { it.isNotBlank() }?.let(RepertoireStore::position)
        val alternatives=settings.optBoolean("alternatives")
        val cards=forest.asSequence().filter { eligible(it,branch,alternatives) }.distinctBy { it.key }.toList()
        val now=clock()
        val totals=Progress(cards,now)
        if(preview)return totals.json()
        stats=totals;index=0;session=UUID.randomUUID().toString()
        drill=q.optBoolean("drill")
        database().use { db -> db.execSQL("INSERT OR REPLACE INTO options VALUES(1,?)",arrayOf(settings.toString())) }
        queue=cards.filter { card -> drill || (progress[card.key]?.due ?: 0)<=now }
        return current().put("available",cards.size)
    }

    private fun collect(db:SQLiteDatabase,rep:String,cards:MutableList<Card>) {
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
        fun walk(id:Int?,at:Step,depth:Int) {
            if(depth>512)return
            val own=at.fen.substringAfter(' ').firstOrNull()==colour
            val source=if(id==null)emptyList() else children[id].orEmpty()
            val additions=local[at.fen].orEmpty()
            val chosen=preferred[at.fen]
            val main=source.any {it.second.active && !it.second.optional} || additions.any {it.active && !it.optional}
            fun visit(child:Int?,edge:Edge) {
                val optional=own && (if(chosen!=null)edge.move!=chosen else edge.optional && (!at.optional || main))
                val next=Step(at,edge.fen,edge.move,edge.san,edge.optional,optional)
                if(!edge.active) {
                    // Only the first crossing counts. Never schedule our own bad
                    // move or blindly turn the entire explanatory tail into answers.
                    if(!own && edge.kind in informational) {
                        val replies=(if(child==null)emptyList() else children[child].orEmpty()).map { it.second }+local[edge.fen].orEmpty()
                        val choices=replies.filter { !it.inaccurate && it.kind!="model_game" && it.kind!="refutation" &&
                            edge.fen+"|"+it.move !in illustrative }.distinctBy { it.move }
                        val reply=choices.firstOrNull { it.move==preferred[edge.fen] }
                            ?: choices.singleOrNull { it.active && !it.optional }
                            ?: choices.singleOrNull() ?: return
                        val card=Card(rep,name,next,reply.move,reply.san,"response")
                        cards.add(card)
                    }
                    return
                }
                if(own) {
                    val card=Card(rep,name,at,edge.move,edge.san,if(optional)"alternative" else "main")
                    cards.add(card)
                }
                walk(child,next,depth+1)
            }
            for((child,edge) in source)visit(child,edge)
            if(additions.isNotEmpty() && visitedLocal.add(at.fen))
                for(edge in additions)visit(null,edge)
        }
        for((id,root) in roots)walk(id,root,0)
        // Explicit new lines may start beyond an informational source cutoff.
        // Train the saved continuation, never the preceding illustrative moves.
        if(local.isNotEmpty())db.rawQuery("""SELECT "before" FROM uz_entries WHERE rep=? AND anchored=1
            AND added=1 AND deleted IS NOT 1 AND valid_edge=1""",arrayOf(rep)).use { rows ->
            while(rows.moveToNext()) {
                val fen=rows.getString(0)
                if(fen !in visitedLocal)walk(null,Step(null,fen,"","",false),0)
            }
        }
    }

    // Only opaque edge IDs travel to our paired PC. The archive never receives
    // names of repertoires, comments, positions in plaintext or review records.
    class Seed(val revision:Long,val selected:Set<String>,val byEdge:Map<String,List<String>>) {
        fun request(account:String)=JSONObject().put("account",account).put("keys",JSONArray(byEdge.keys.toList()))
    }
    fun prepareSeed(q:JSONObject):Seed {
        load(q.getJSONObject("options"))
        val keys=forest.distinctBy { it.key }.groupBy(
            {RepertoirePositionBook.edgeKey(it.before.fen,it.move)},{it.key})
        require(keys.size in 1..100000)
        return Seed(revision,selection,keys)
    }
    fun initialize(seed:Seed,data:JSONObject):JSONObject {
        require(seed.revision==UnifiedRepertoireDatabase.generation.get())
        val played=data.getJSONObject("played")
        val games=data.getInt("games")
        val records=hashMapOf<String,ReviewSchedule>()
        for(id in played.keys()){
            val dates=played.getJSONArray(id)
            require(dates.length() in 1..3)
            var state:ReviewSchedule?=null
            for(i in dates.length()-1 downTo 0){
                val time=dates.getLong(i)
                require(time>(state?.last ?: 0L) && time<=clock()+ReviewSchedule.DAY)
                state=ReviewSchedule.next(state,time,true)
            }
            // Game success is evidence of familiarity, not proof of durable
            // recall. Never push the first review out by more than a month.
            val last=requireNotNull(state)
            val preset=last.copy(stability=minOf(30.0,last.stability),due=minOf(last.due,last.last+30*ReviewSchedule.DAY))
            for(key in seed.byEdge.getValue(id))records[key]=preset
        }
        val result=JSONObject().put("games",games).put("matched",records.size)
        if(records.isEmpty() || games<=0)return result
        database().use { db ->
            db.beginTransaction()
            try {
                for(table in listOf("schedule","attempts"))db.execSQL(
                    "DELETE FROM $table WHERE substr(card,1,instr(card,'|')-1) IN (${seed.selected.joinToString(","){"?"}})",
                    seed.selected.toTypedArray())
                db.compileStatement("INSERT INTO schedule VALUES(?,?,?,?,?)").use { insert ->
                    for((key,s) in records) {
                        insert.bindString(1,key);insert.bindLong(2,s.last);insert.bindDouble(3,s.stability)
                        insert.bindDouble(4,s.difficulty);insert.bindLong(5,s.due);insert.executeInsert()
                    }
                }
                db.setTransactionSuccessful()
            } finally {db.endTransaction()}
        }
        progress.keys.removeAll { it.substringBefore('|') in seed.selected }
        progress.putAll(records)
        queue=emptyList();session=""
        return result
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
                    arrayOf<Any>(token(),card.key,now,if(correct)1 else 0,path,"review"))
                val inserted=db.compileStatement("SELECT changes()").use { it.simpleQueryForLong()>0 }
                if(inserted)db.execSQL("INSERT OR REPLACE INTO schedule VALUES(?,?,?,?,?)",
                    arrayOf<Any>(card.key,next.last,next.stability,next.difficulty,next.due))
                db.setTransactionSuccessful()
                if(inserted){
                    stats.count(card.before.fen,-1)
                    progress[card.key]=next
                    stats.count(card.before.fen,1)
                }
                return JSONObject().put("due",if(inserted)next.due else last?.due).put("stats",stats.json())
            } finally {db.endTransaction()}
        }
    }
}
