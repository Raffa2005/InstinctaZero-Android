package com.instinctazero.android

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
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
        execSQL("CREATE INDEX IF NOT EXISTS attempts_at ON attempts(at)")
        execSQL("CREATE TABLE IF NOT EXISTS exposure(fen TEXT PRIMARY KEY, games INTEGER NOT NULL)")
        execSQL("CREATE TABLE IF NOT EXISTS muted(card TEXT PRIMARY KEY)")
        execSQL("CREATE TABLE IF NOT EXISTS options(id INTEGER PRIMARY KEY, value TEXT)")
        execSQL("CREATE TABLE IF NOT EXISTS played(id INTEGER PRIMARY KEY,game TEXT,at INTEGER,fen TEXT,move TEXT,counted INTEGER NOT NULL DEFAULT 0,UNIQUE(game,fen))")
        execSQL("CREATE TABLE IF NOT EXISTS game_heads(rep TEXT PRIMARY KEY,last_row INTEGER)")
        execSQL("CREATE TABLE IF NOT EXISTS game_sync(owner TEXT PRIMARY KEY,since INTEGER,cutoff INTEGER)")
    }
    private class Day(val date:LocalDate) {
        private var fresh=0
        private var correct=0
        private var missed=0
        private var drills=0
        fun count(source:String,right:Boolean) {
            when {
                source=="drill" -> drills++
                source=="introduction" -> fresh++
                right -> correct++
                else -> missed++
            }
        }
        fun json()=JSONObject().put("date",date.toString()).put("new",fresh)
            .put("correct",correct).put("missed",missed).put("drill",drills)
    }
    private var today:Day?=null
    private var activityZone=ZoneId.systemDefault()
    // A single answer can credit multiple repertoire cards. Group on the
    // question token and position + move, keeping separate alternatives.
    private fun activity(db:SQLiteDatabase,now:Long,week:Int?=null):List<Day> {
        val zone=ZoneId.systemDefault()
        val date=Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        if(week==null && zone==activityZone)today?.takeIf { it.date==date }?.let { return listOf(it) }
        val end=date.minusWeeks((week ?: 0).toLong())
        val days=List(if(week==null)1 else 7){Day(end.minusDays(it.toLong()))}
        fun start(day:LocalDate)=day.atStartOfDay(zone).toInstant().toEpochMilli().toString()
        db.rawQuery("""SELECT min(at),source,correct FROM attempts WHERE at>=? AND at<?
            GROUP BY substr(token,1,instr(token||'|','|')-1),substr(card,instr(card,'|')+1)""",
            arrayOf(start(days.last().date),start(end.plusDays(1)))).use { rows ->
            while(rows.moveToNext()){
                val day=Instant.ofEpochMilli(rows.getLong(0)).atZone(zone).toLocalDate()
                days[(end.toEpochDay()-day.toEpochDay()).toInt()].count(rows.getString(1),rows.getInt(2)==1)
            }
        }
        if(end==date){today=days.first();activityZone=zone}
        return days
    }
    private class Step(val parent:Step?,val fen:String,val uci:String,val san:String,val optional:Boolean) {
        val depth:Int=(parent?.depth ?: -1)+1
        fun path()=generateSequence(this){it.parent}.takeWhile { it.uci.isNotEmpty() }.toList().asReversed()
    }
    private class Card(val rep:String,val name:String,val before:Step,val move:String,val san:String,val role:String,val game:Int) {
        val key=rep+"|"+before.fen+"|"+move
        var popularity:Double?=null
    }
    private class Question(val cards:List<Card>,val route:Card=cards.first()) {
        val answers=cards.groupBy { it.move }
    }
    private data class Edge(val fen:String,val move:String,val san:String,val active:Boolean,val optional:Boolean,val kind:String,val inaccurate:Boolean,val game:Int)
    private var queue=listOf<Question>()
    private var index=0
    private var session=""
    private var drill=false
    private val frequency=hashMapOf<String,Int>()
    private val disabled=hashSetOf<String>()
    private var readMutes=false
    fun muted():JSONArray {
        if(!readMutes) {
            database().use { db -> db.rawQuery("SELECT card FROM muted",null).use {
                while(it.moveToNext())disabled.add(it.getString(0))
            } }
            readMutes=true
        }
        return JSONArray(disabled.toList())
    }
    private fun mute(q:JSONObject):JSONObject {
        muted()
        val rep=q.getString("rep")
        val fen=RepertoireStore.position(q.getString("fen"))
        val move=q.getString("uci")
        val key="$rep|$fen|$move"
        val off=q.getBoolean("off")
        if(off)store.librarySource().use { db ->
            val book=RepertoireIndexedBook(db,rep)
            require(book.edges(fen).any { it.uci==move && !book.deleted(it) }) { "Choose a repertoire move." }
        }
        database().use { it.execSQL(if(off)"INSERT OR IGNORE INTO muted VALUES(?)" else "DELETE FROM muted WHERE card=?",arrayOf(key)) }
        if(off)disabled.add(key) else disabled.remove(key)
        filtered=null
        return JSONObject().put("muted",muted())
    }

    fun handle(q:JSONObject):JSONObject {
        return when(q.getString("action")) {
            "training_mute" -> mute(q)
            "training_catalog" -> store.catalog().also { catalog -> database().use { db ->
                catalog.put("options",savedOptions(db)).put("today",activity(db,clock()).first().json())
            } }
            "training_activity" -> database().use { db ->
                val week=q.optInt("week").also { require(it in 0..5200) }
                val days=activity(db,clock(),week)
                JSONObject().put("days",JSONArray(days.map { it.json() }))
            }
            "training_options" -> {
                val value=q.getJSONObject("options").toString()
                require(value.length<=32768)
                database().use { it.execSQL("INSERT OR REPLACE INTO options VALUES(1,?)",arrayOf(value)) }
                JSONObject()
            }
            "training_start" -> plan(q,false)
            "training_refresh" -> {
                require(q.getString("token")==token() && index<queue.size)
                plan(q,false,queue[index])
            }
            "training_stats" -> plan(q,true)
            "training_close" -> {
                queue=emptyList();session="";familiarity.clear();stats=Progress(emptyList(),0)
                // No question state survives closing. Reuse a bounded compiled selection
                // on quick re-entry, never hold a large course open in the background.
                if(paths.values.sumOf { it.size }>32000) {
                    forest=emptyList();paths=emptyMap();filtered=null;selection=emptySet();sources.clear()
                    coverage=emptyMap();frequency.clear();progress.clear()
                }
                JSONObject()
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
    // Only the owner's decisions survive the download. Sync and plan are serialized
    // here, so a response never changes a question already on the board.
    data class Window(val owner:String,val since:Long,val cutoff:Long,val requested:Long)
    private var pendingReviews=true
    private fun savedOptions(db:SQLiteDatabase)=db.rawQuery("SELECT value FROM options WHERE id=1",null).use {
        if(it.moveToFirst())JSONObject(it.getString(0)) else JSONObject()
    }
    fun window(account:String):Window?=database().use { db ->
        val prefs=savedOptions(db)
        if(!prefs.optBoolean("gameReviews",true))return null
        val now=clock()
        val user=RepertoireStore.hash(account.lowercase().toByteArray())
        val start=prefs.optLong("gamesFrom")
        db.rawQuery("SELECT since,cutoff FROM game_sync WHERE owner=?",arrayOf(user)).use {
            if(it.moveToFirst())Window(user,maxOf(start,it.getLong(0)),maxOf(start,it.getLong(1)),now)
            else maxOf(start,now-ReviewSchedule.DAY).let { first -> Window(user,first,first,now) }
        }
    }

    fun ingest(window:Window,batch:OpeningBatch):Boolean=database().use { db ->
        val prefs=savedOptions(db)
        if(!prefs.optBoolean("gameReviews",true) || prefs.optLong("gamesFrom")>window.requested)return false
        var changed=false
        db.beginTransaction()
        try {
            db.compileStatement("INSERT OR IGNORE INTO played(game,at,fen,move) VALUES(?,?,?,?)").use { insert ->
                for(game in batch.games) {
                    if(game.at<window.cutoff || game.at>clock()+300000L)continue
                    insert.bindString(1,game.key);insert.bindLong(2,game.at)
                    for((fen,move) in game.moves) {
                        insert.bindString(3,fen);insert.bindString(4,move)
                        if(insert.executeInsert()!=-1L)changed=true
                    }
                }
            }
            // Lichess sorts by start, not finish. Overlap two hours, deduplicating
            // by game + decision position. Catch up longer gaps one page at a time.
            val next=batch.next ?: maxOf(window.since,window.requested-7200000L)
            db.execSQL("INSERT OR REPLACE INTO game_sync VALUES(?,?,?)",arrayOf(window.owner,next,window.cutoff))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        if(changed)pendingReviews=true
        changed
    }

    // Resolve only the position on screen (or an actual game deviation).
    // Do not generate legal re-entries for every position when building a queue.
    private fun bookReplies(db:SQLiteDatabase,cards:List<Card>):Map<String,String> {
        val fen=cards.first().before.fen
        val required=cards.mapTo(hashSetOf()) { it.move }
        return buildMap {
            for(rep in cards.map { it.rep }.distinct()){
                val book=RepertoireIndexedBook(db,rep)
                for(edge in book.edges(fen)){
                    if(edge.uci in required || "$rep|$fen|${edge.uci}" in disabled)continue
                    if(book.coveredReply(edge))put(edge.uci,edge.san)
                }
            }
        }
    }

    private fun applyGames(cards:List<Card>) {
        if(!pendingReviews)return
        database().use { db ->
            val end=db.compileStatement("SELECT COALESCE(MAX(rowid),0) FROM played").use { it.simpleQueryForLong() }
            val heads=selection.associateWith { rep ->
                db.rawQuery("SELECT last_row FROM game_heads WHERE rep=?",arrayOf(rep)).use { if(it.moveToFirst())it.getLong(0) else 0L }
            }
            val start=heads.values.minOrNull() ?: return
            if(start==end){pendingReviews=false;return}
            val byFen=cards.distinctBy { it.key }.groupBy { it.before.fen }
            val updates=hashMapOf<String,ReviewSchedule>()
            val counts=hashMapOf<String,Int>()
            db.beginTransaction()
            try {
                store.withLazySource { source ->
                    val covered=hashMapOf<String,Map<String,String>>()
                    db.rawQuery("SELECT rowid,at,fen,move,counted FROM played WHERE rowid>? ORDER BY at,rowid",arrayOf(start.toString())).use { rows ->
                        while(rows.moveToNext()){
                            val row=rows.getLong(0)
                            val at=rows.getLong(1)
                            val fen=rows.getString(2)
                            val move=rows.getString(3)
                            val answers=byFen[fen] ?: continue
                            if(rows.getInt(4)==0) {
                                counts[fen]=(counts[fen] ?: frequency[fen] ?: 0)+1
                                db.execSQL("UPDATE played SET counted=1 WHERE rowid=?",arrayOf(row))
                            }
                            val matches=answers.filter { it.move==move }
                            // A played alternative only reviews that move. A deviation
                            // brings the main response back, not every unplayed alternative.
                            if(matches.isEmpty() && (selection.any { "$it|$fen|$move" in disabled } ||
                                    move in covered.getOrPut(fen) { bookReplies(source(),answers) }))continue
                            val grade=matches.ifEmpty { answers.sortedBy { it.role=="alternative" }.distinctBy { it.rep } }
                            for(card in grade) {
                                if(row<=heads.getValue(card.rep))continue
                                val old=updates[card.key] ?: progress[card.key]
                                if(old!=null && old.last>=at)continue
                                updates[card.key]=ReviewSchedule.next(old,at,matches.isNotEmpty())
                            }
                        }
                    }
                }
                for((key,s) in updates)db.execSQL("INSERT OR REPLACE INTO schedule VALUES(?,?,?,?,?)",arrayOf(key,s.last,s.stability,s.difficulty,s.due))
                for((fen,n) in counts)db.execSQL("INSERT OR REPLACE INTO exposure VALUES(?,?)",arrayOf(fen,n))
                for(rep in selection)db.execSQL("INSERT OR REPLACE INTO game_heads VALUES(?,?)",arrayOf(rep,end))
                db.setTransactionSuccessful()
            } finally {db.endTransaction()}
            progress.putAll(updates);frequency.putAll(counts)
            pendingReviews=false
        }
    }

    private fun token()=session+":"+index
    private fun current():JSONObject {
        val result=JSONObject().put("stats",stats.json()).put("total",queue.size).put("index",index)
        val question=queue.getOrNull(index) ?: return result
        val card=question.route
        val route=card.before.path()
        val root=route.firstOrNull()?.parent ?: card.before
        // Pause before a rewind or line switch, not at every known move
        // skipped between questions. Two routes may transpose to the same FEN.
        val next=queue.getOrNull(index+1)?.route?.before?.path()
        val continuation=next?.takeIf { path ->
            path.size>route.size && path.first().parent?.fen==root.fen &&
                route.indices.all { path[it].uci==route[it].uci }
        }?.get(route.size)?.uci
        val answers=JSONArray()
        for((move,group) in question.answers)answers.put(JSONObject().put("uci",move).put("san",group.first().san)
            .put("lineEnd",move!=continuation)
            .put("new",group.none { progress.containsKey(it.key) }))
        // Pace the lead-in, never the player's response. A long familiar stretch
        // advances rapidly while a short, recently learned one stays legible.
        val pace=route.map { step ->
            val previous=step.parent!!
            val days=familiarity[previous.fen] ?: familiarity[previous.parent?.fen] ?: 0L
            when { days>=30 -> 65;days>=7 -> 100;days>=1 -> 145;else -> 195 }
        }
        return result.put("token",token()).put("name",card.name).put("fen",card.before.fen).put("game",card.game)
            .put("answer",card.move).put("san",card.san).put("rep",card.rep)
            .put("reps",JSONArray(question.cards.map { it.rep }.distinct())).put("answers",answers)
            .put("bookReplies",JSONObject(store.withLazySource { bookReplies(it(),question.cards) }))
            .put("new",answers.getJSONObject(0).getBoolean("new")).put("pace",JSONArray(pace))
            .put("root",root.fen).put("moves",JSONArray(route.map { it.uci })).put("last",card.before.uci)
    }

    // Cache one selected repertoire forest, never one copy per branch. Walk
    // occurrence ancestry before collapsing transpositions to a single review.
    // Keep only the selected forest. An exact one-commit delta permits reusing
    // other books and the source part of small books on local extensions.
    private class Source {
        val roots=mutableListOf<Pair<Int,Step>>()
        val children=hashMapOf<Int,MutableList<Pair<Int,Edge>>>()
        var size=0
    }
    private val sources=hashMapOf<String,Source>()
    private var selection=emptySet<String>()
    private var revision=-1L
    private var forest=listOf<Card>()
    private var paths=emptyMap<String,List<Step>>()
    private var filtered:List<Card>?=null
    private val progress=hashMapOf<String,ReviewSchedule>()
    private var stats=Progress(emptyList(),0)
    private fun load(options:JSONObject) {
        val raw=options.getJSONArray("ids")
        require(raw.length() in 1..128 && options.toString().length<=32768)
        val ids=(0 until raw.length()).map { raw.getString(it) }.toSet()
        val current=UnifiedRepertoireDatabase.generation.get()
        if(selection==ids && revision==current)return
        val delta=store.trainerDelta?.takeIf { it.generation==current && revision+1==current && selection==ids }
        if(delta==null)sources.clear() else {
            for(rep in delta.sourceChanged)if(rep !in delta.branches)sources.remove(rep)
            if(ids.none { it in delta.affected }){revision=current;return}
        }
        muted()
        val cards=mutableListOf<Card>()
        val steps=hashMapOf<String,List<Step>>()
        val snapshot=store.librarySource().use { db ->
            val generation=UnifiedRepertoireDatabase.generation.get()
            if(generation!=current)sources.clear()
            val reused=if(delta!=null && generation==current)forest.groupBy { it.rep } else emptyMap()
            for(rep in ids) {
                if(delta!=null && rep !in delta.affected && rep in reused){
                    cards.addAll(reused.getValue(rep))
                    steps[rep]=paths.getValue(rep)
                } else {
                    val path=mutableListOf<Step>()
                    collect(db,rep,cards,path,delta?.branches?.get(rep).orEmpty())
                    steps[rep]=path
                }
            }
            generation
        }
        val state=hashMapOf<String,ReviewSchedule>()
        database().use { db ->
            frequency.clear()
            db.rawQuery("SELECT fen,games FROM exposure",null).use { while(it.moveToNext())if(it.getInt(1)>0)frequency[it.getString(0)]=it.getInt(1) }
            db.rawQuery("SELECT card,last,stability,difficulty,due FROM schedule",null).use {
                while(it.moveToNext())state[it.getString(0)]=ReviewSchedule(it.getLong(1),it.getDouble(2),it.getDouble(3),it.getLong(4))
            }
        }
        progress.clear();progress.putAll(state)
        forest=cards;paths=steps;filtered=null;selection=ids;revision=snapshot;pendingReviews=true
    }

    // Mutes cut edges in a single repertoire, not every descendant FEN.
    // Keep an occurrence's original path if possible. For an interrupted
    // path, reconnect only at an identical position reachable by live edges.
    private fun enabledCards():List<Card> {
        filtered?.let { return it }
        val cards=if(disabled.isEmpty())forest else forest.groupBy { it.rep }.flatMap { (rep,book) ->
            if(disabled.none { it.startsWith("$rep|") })return@flatMap book
            val outgoing=hashMapOf<String,MutableList<Step>>()
            val original=hashSetOf<Step>()
            val reached=hashMapOf<String,Step>()
            val pending=ArrayDeque<Step>()
            fun reach(step:Step){
                if(reached.putIfAbsent(step.fen,step)==null)pending.addLast(step)
            }
            for(step in paths[rep].orEmpty()){
                val parent=step.parent!!
                if(parent.parent==null){original.add(parent);reach(parent)}
                if(rep+"|"+parent.fen+"|"+step.uci in disabled)continue
                if(parent in original){original.add(step);reach(step)}
                else outgoing.getOrPut(parent.fen){mutableListOf()}.add(step)
            }
            while(pending.isNotEmpty()){
                val from=pending.removeFirst()
                for(step in outgoing[from.fen].orEmpty())if(step.fen !in reached && from.depth<512)
                    reach(Step(from,step.fen,step.uci,step.san,step.optional))
            }
            book.mapNotNull { card ->
                when {
                    card.key in disabled -> null
                    card.before.parent==null || card.before in original -> card
                    else -> reached[card.before.fen]?.let { live ->
                        Card(rep,card.name,live,card.move,card.san,card.role,card.game)
                    }
                }
            }
        }
        coverage=cards.distinctBy { Triple(it.rep,it.before.fen,it.game) }.groupingBy { it.before.fen }.eachCount()
        filtered=cards
        return cards
    }
    private fun eligible(card:Card,branch:String?):Boolean {
        if(branch==null)return true
        var node:Step?=card.before
        while(node!=null){
            if(node.fen==branch)return true
            node=node.parent
        }
        return false
    }
    private inner class Progress(cards:List<Card>,val now:Long) {
        val positions=cards.groupBy { it.before.fen }.mapValues { (_,at) ->
            if(at.size<2)at else at.sortedBy { it.role=="alternative" }
        }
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

    private val familiarity=hashMapOf<String,Long>()
    private var coverage=mapOf<String,Int>()

    // Group before scheduling: an overdue alternative pulls in the whole
    // position. Equal moves in overlapping books are asked just once.
    private fun order(positions:Map<String,List<Card>>,now:Long):List<Question> {
        val pending=linkedMapOf<String,Question>()
        val early=hashSetOf<String>()
        familiarity.clear()
        for((fen,cards) in positions){
            val earliest=cards.minOf { progress[it.key]?.due ?: 0L }
            familiarity[fen]=cards.minOf { c->progress[c.key]?.let { (it.due-it.last)/ReviewSchedule.DAY } ?: 0L }
            if(!drill && earliest>now){
                val close=cards.any { c->
                    val state=progress.getValue(c.key)
                    val interval=state.due-state.last
                    interval>=ReviewSchedule.DAY && interval<7*ReviewSchedule.DAY && state.due-now<=interval/5
                }
                if(!close)continue
                early.add(fen)
            }
            pending[fen]=Question(cards)
        }
        if(drill || pending.isEmpty())return pending.values.toList()
        fun priority(q:Question):Double {
            val card=q.route
            // Discount a nearby ancestor's exposure for unseen lines. Do not
            // pass the start position's ubiquitous count into every opening.
            var exposure=frequency[card.before.fen]?.toDouble() ?: 0.0
            if(exposure==0.0){
                var node=card.before.parent?.parent
                var weight=.18
                while(node?.parent!=null && weight>.002){
                    val games=frequency[node.fen]
                    if(games!=null){exposure=games*weight;break}
                    weight*=.22;node=node.parent?.parent
                }
            }
            val fallback=if(frequency.containsKey(card.before.fen))0.0 else
                card.popularity ?: store.popularity.bonus(card.before.fen).also { card.popularity=it }
            val relevance=1.0+fallback+kotlin.math.ln1p(exposure)+.55*kotlin.math.ln((coverage[card.before.fen] ?: 1).toDouble())
            val need=q.cards.maxOf { c->
                val state=progress[c.key]
                if(state==null)1.0 else {
                    val interval=(state.due-state.last).coerceAtLeast(ReviewSchedule.DAY)
                    1.0+.65*((now-state.due).toDouble()/interval).coerceIn(0.0,1.0)
                }
            }
            return relevance*need
        }
        // Connect each question to the closest earlier review on its own
        // route. A well-known position stays in the lead-in, not in the quiz.
        // Strictly shorter canonical routes keep transpositions acyclic.
        class Line(val cards:List<Card>,val ordinal:Int,parentScheduled:Boolean){
            val children=mutableListOf<Line>()
            val before=cards.first().before
            val near=before.fen in early
            // Retain already known forks for clustering, but only pull a
            // near-due move forward below an actually scheduled question.
            val question=if(near && !parentScheduled)null else pending[before.fen]
            val scheduled=parentScheduled || question!=null
            var score=when { question==null -> -1.0;near -> 0.0;else -> priority(question) }
        }
        val roots=mutableListOf<Line>()
        val lines=hashMapOf<String,Line>()
        val ordered=positions.values.withIndex().sortedBy { it.value.first().before.depth }
        for((i,cards) in ordered){
            val card=cards.first()
            var step=card.before
            var parent:Line?=null
            while(step.parent!=null){
                val before=step.parent!!
                val prior=lines[before.fen]
                if(prior!=null && prior.before.depth<card.before.depth &&
                    prior.cards.any { it.rep==card.rep && it.move==step.uci }){
                    parent=prior;break
                }
                step=before
            }
            val line=Line(cards,i,parent?.scheduled==true)
            lines[card.before.fen]=line
            if(parent==null)roots.add(line) else parent.children.add(line)
        }
        // A frequency/recall score picks which line to enter. Stay on its
        // strongest continuation until the end. At a fork, give nearby
        // siblings a bounded bonus over opening a different system.
        for((_,cards) in ordered.asReversed()){
            val line=lines.getValue(cards.first().before.fen)
            line.children.removeAll { it.score<0.0 }
            line.children.sortByDescending { it.score }
            line.score=maxOf(line.score,line.children.firstOrNull()?.score ?: -1.0)
        }
        val ranking=compareByDescending<Line> { it.score }.thenBy { it.ordinal }
        val frontier=java.util.PriorityQueue(ranking)
        roots.filterTo(frontier) { it.score>0.0 }
        val nearby=ArrayDeque<Line>()
        return buildList {
            while(frontier.isNotEmpty() || nearby.isNotEmpty()){
                val local=nearby.lastOrNull()
                val best=frontier.peek()
                var line=if(local!=null && (best==null || local.score*2.0>=best.score))
                    nearby.removeLast() else {
                        // Losing the current thread also loses its bonus.
                        frontier.addAll(nearby);nearby.clear()
                        frontier.remove()
                    }
                while(true){
                    line.question?.let(::add)
                    if(line.children.isEmpty())break
                    for(i in line.children.lastIndex downTo 1){
                        val sibling=line.children[i]
                        if(sibling.score<=0.0)continue
                        if(line.before.depth<2)frontier.add(sibling) else nearby.addLast(sibling)
                    }
                    line=line.children.first()
                }
            }
        }
    }

    private fun plan(q:JSONObject,preview:Boolean,active:Question?=null):JSONObject {
        val settings=q.getJSONObject("options")
        load(settings)
        val branch=q.optString("branch").takeIf { it.isNotBlank() }?.let(RepertoireStore::position)
        val enabled=enabledCards()
        if(active==null && settings.optBoolean("gameReviews",true))applyGames(enabled)
        val scoped=enabled.asSequence().filter { eligible(it,branch) }
        // Keep a route through the chosen branch first, but include other
        // enabled answers at that exact position reached by transposition.
        val cards=if(branch==null)scoped.distinctBy { it.key }.toList() else {
            val inside=scoped.toList()
            val fens=inside.mapTo(hashSetOf()){it.before.fen}
            (inside.asSequence()+enabled.asSequence().filter { it.before.fen in fens })
                .distinctBy { it.key }.toList()
        }
        val now=clock()
        val totals=Progress(cards,now)
        if(preview)return totals.json()
        stats=totals
        drill=q.optBoolean("drill")
        if(active!=null){
            // Preserve the question token and already graded alternatives when
            // the same route survives. Never rewind completed drill positions.
            val done=queue.take(index)
            val exclude=done.mapTo(hashSetOf()){it.route.before.fen}
            val before=active.route.before
            val retained=totals.positions[before.fen]?.let { cardsHere ->
                val path=before.path().map { it.uci }
                val route=cardsHere.firstOrNull { it.before.path().map { step->step.uci }==path }
                if(route==null)null else Question(cardsHere,route)
            }
            if(retained!=null)exclude.add(before.fen)
            else session=UUID.randomUUID().toString()
            queue=done+listOfNotNull(retained)+order(totals.positions,now).filterNot { it.route.before.fen in exclude }
            return current().put("retained",retained!=null).put("available",totals.positions.size)
        }
        index=0;session=UUID.randomUUID().toString()
        database().use { db -> db.execSQL("INSERT OR REPLACE INTO options VALUES(1,?)",arrayOf(settings.toString())) }
        queue=order(totals.positions,now)
        return current().put("available",totals.positions.size)
    }

    private fun collect(db:SQLiteDatabase,rep:String,cards:MutableList<Card>,steps:MutableList<Step>,dirty:List<Int>) {
        val (name,colour)=db.rawQuery("SELECT name,side FROM uz_library WHERE rep=?",arrayOf(rep)).use {
            if(!it.moveToFirst())return
            it.getString(0) to if(it.getString(1)=="black")'b' else 'w'
        }
        // Keep the source tree separate from the position union. Only personal
        // position edges can be attached across distinct occurrence paths.
        val local=hashMapOf<String,MutableList<Edge>>()
        val authored=mutableListOf<Triple<Int,String,Edge>>()
        val preferred=hashMapOf<String,String>()
        val cached=sources.remove(rep)
        val sourceTree=cached ?: Source()
        val roots=sourceTree.roots
        val children=sourceTree.children
        val ranges=if(cached==null)listOf("") else buildList {
            add("AND o.oid>='a:' AND o.oid<'a;'")
            if(dirty.isNotEmpty()){
                // Only numeric IDs from this exact committed source generation.
                val ids=dirty.toHashSet()
                for(group in children.values) {
                    val size=group.size
                    group.removeAll { it.first in ids }
                    sourceTree.size-=size-group.size
                }
                add("AND o.oid IN ("+dirty.joinToString(",") { "'s:$it'" }+")")
            }
        }
        // A course may flag a candidate with ?, ?? or ?! inside an illustration.
        // Such a move must not be required as the response.
        val columns=RepertoirePositionBook.readColumns(db)
        val game=if("game_number" in columns)"n.game_number" else "0"
        val glyphs=if("nags" in columns)"n.nags" else "NULL"
        val inaccurate=Regex("""\b[246]\b""")
        for(range in ranges)db.rawQuery("""SELECT o.origin,o.ordinal,n.parent_id,CASE WHEN o.origin=2 THEN o.before_fen END,
                   o.fen,o.uci,o.san,o.active,o.optional,o.kind,$glyphs,$game
            FROM uz_occurrences o LEFT JOIN nodes n ON o.origin=0 AND n.id=o.ordinal
            WHERE o.rep=? AND o.allowed=1 $range
            AND (o.origin!=2 OR NOT EXISTS (SELECT 1 FROM uz_entries e WHERE e.rep=o.rep AND e.entry_key=o.path AND (e.deleted=1 OR e.kind='analysis')))
            """,arrayOf(rep)).use { r ->
            while(r.moveToNext()) {
                val id=r.getInt(1)
                if(r.getString(5).isEmpty()) {
                    if(r.getInt(7)==1)roots.add(id to Step(null,r.getString(4),"","",false))
                    continue
                }
                val edge=Edge(r.getString(4),r.getString(5),r.getString(6),r.getInt(7)==1,r.getInt(8)==1,r.getString(9),r.getString(10)?.let(inaccurate::containsMatchIn)==true,r.getInt(11))
                if(!StudyDatabase.uciPattern.matches(edge.move))continue
                if(r.getInt(0)==2) authored.add(Triple(id,r.getString(3),edge))
                else { children.getOrPut(r.getInt(2)){mutableListOf()}.add(id to edge);sourceTree.size++ }
            }
        }
        // Preserve ordinal order within sibling groups without sorting the whole
        // joined SQL result (including long FENs) again for each CursorWindow.
        if(cached==null || dirty.isNotEmpty()) {
            roots.sortBy { it.first }
            for(group in children.values)if(group.size>1)group.sortBy { it.first }
        }
        for((_,before,edge) in authored.sortedBy { it.first })local.getOrPut(before){mutableListOf()}.add(edge)
        if(sources.values.sumOf { it.size }+sourceTree.size<=32000)sources[rep]=sourceTree
        val illustrative=hashSetOf<String>()
        db.rawQuery("""SELECT "before",uci,kind FROM uz_entries WHERE rep=? AND valid_edge=1
            AND kind IN ('main','refutation','information') AND deleted IS NOT 1""",arrayOf(rep)).use {
            while(it.moveToNext()) {
                if(it.getString(2)=="main")preferred[it.getString(0)]=it.getString(1)
                else illustrative.add(it.getString(0)+"|"+it.getString(1))
            }
        }
        val informational=setOf("refutation","information","analysis")
        val book=RepertoireIndexedBook(db,rep)
        val visitedLocal=hashSetOf<String>()
        fun walk(id:Int?,at:Step,depth:Int) {
            if(depth>512)return
            val own=at.fen.substringAfter(' ').firstOrNull()==colour
            val source=if(id==null)emptyList() else children[id].orEmpty()
            val additions=local[at.fen].orEmpty()
            val chosen=preferred[at.fen]
            val main=source.any {it.second.active && !it.second.optional} || additions.any {it.active && !it.optional}
            fun visit(child:Int?,edge:Edge) {
                if(own && edge.inaccurate && edge.optional && book.badChoice(at.fen,edge.move))return
                val optional=own && (if(chosen!=null)edge.move!=chosen else edge.optional && (!at.optional || main))
                val next=Step(at,edge.fen,edge.move,edge.san,edge.optional)
                if(!edge.active) {
                    // Only the first crossing counts. Never schedule our own bad
                    // move or blindly turn the entire explanatory tail into answers.
                    if(!own && edge.kind in informational) {
                        val replies=(if(child==null)emptyList() else children[child].orEmpty()).map { it.second }+local[edge.fen].orEmpty()
                        val choices=replies.filter { !it.inaccurate && it.kind!="model_game" && it.kind!="refutation" &&
                            edge.fen+"|"+it.move !in illustrative }.distinctBy { it.move }
                        val valid=choices.filter { it.active }
                        val repliesToTrain=valid.ifEmpty { listOfNotNull(choices.firstOrNull { it.move==preferred[edge.fen] } ?: choices.singleOrNull()) }
                        if(repliesToTrain.isNotEmpty())steps.add(next)
                        for(reply in repliesToTrain)cards.add(Card(rep,name,next,reply.move,reply.san,
                            if(reply.optional && valid.size>1)"alternative" else "response",reply.game))
                    }
                    return
                }
                steps.add(next)
                if(own) {
                    val card=Card(rep,name,at,edge.move,edge.san,if(optional)"alternative" else "main",edge.game)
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
    class Seed(val revision:Long,val selected:Set<String>,val byEdge:Map<String,List<String>>,val byPosition:Map<String,String>) {
        fun request(account:String)=JSONObject().put("account",account).put("keys",JSONArray(byEdge.keys.toList()))
            .put("positions",JSONArray(byPosition.keys.toList()))
    }
    fun prepareSeed(q:JSONObject):Seed {
        load(q.getJSONObject("options"))
        val enabled=enabledCards()
        val keys=enabled.distinctBy { it.key }.groupBy(
            {RepertoirePositionBook.edgeKey(it.before.fen,it.move)},{it.key})
        require(keys.size in 1..100000)
        val positions=enabled.map { it.before.fen }.distinct().associateBy { RepertoirePositionBook.edgeKey(it,"") }
        return Seed(revision,selection,keys,positions)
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
        if(games<=0)return result
        val counts=hashMapOf<String,Int>()
        val reached=data.optJSONObject("positions")
        if(reached!=null)for(id in reached.keys()){
            val count=reached.getInt(id)
            require(count in 1..games)
            counts[seed.byPosition.getValue(id)]=count
        }
        if(records.isEmpty() && counts.isEmpty())return result
        database().use { db ->
            db.beginTransaction()
            try {
                if(reached!=null)db.compileStatement("INSERT OR REPLACE INTO exposure VALUES(?,?)").use { insert ->
                    for(fen in seed.byPosition.values){
                        insert.bindString(1,fen);insert.bindLong(2,(counts[fen] ?: 0).toLong());insert.executeInsert()
                    }
                }
                // A manual reset supersedes already downloaded observations for these books.
                for(rep in seed.selected)db.execSQL("INSERT OR REPLACE INTO game_heads SELECT ?,COALESCE(MAX(rowid),0) FROM played",arrayOf(rep))
                // Re-seeding replaces the schedule, not the record of work done.
                if(records.isNotEmpty())db.execSQL(
                    "DELETE FROM schedule WHERE substr(card,1,instr(card,'|')-1) IN (${seed.selected.joinToString(","){"?"}})",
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
        if(reached!=null){frequency.keys.removeAll(seed.byPosition.values.toHashSet());frequency.putAll(counts)}
        if(records.isEmpty())return result
        progress.keys.removeAll { it.substringBefore('|') in seed.selected }
        progress.putAll(records)
        queue=emptyList();session=""
        return result
    }

    private fun grade(q:JSONObject):JSONObject {
        require(q.getString("token")==token() && index<queue.size)
        val question=queue[index]
        val move=q.getString("uci")
        val matched=question.answers.getValue(move)
        val correct=q.getBoolean("correct")
        // A shown answer is a lesson, not a recall attempt. Exploring before
        // playing it must leave both the history and its new status untouched.
        val guided=matched.none { it.key in progress }
        if(guided && !correct)return JSONObject().put("stats",stats.json())
        val now=clock()
        val source=when { drill -> "drill";guided -> "introduction";else -> "move" }
        val updates=hashMapOf<String,ReviewSchedule>()
        var recorded=false
        val day=database().use { db ->
            val total=activity(db,now).first()
            db.beginTransaction()
            try {
                // Drills record activity only, never touch the review schedule.
                for(card in if(drill)matched.take(1) else matched){
                    val old=progress[card.key]
                    val path=card.before.path().joinToString(" "){it.uci}
                    val attempt=token()+"|"+card.key
                    db.execSQL("INSERT OR IGNORE INTO attempts VALUES(?,?,?,?,?,?)",
                        arrayOf<Any?>(attempt,card.key,now,if(guided)null else if(correct)1 else 0,path,source))
                    if(!db.compileStatement("SELECT changes()").use { it.simpleQueryForLong()>0 })continue
                    recorded=true
                    if(drill)continue
                    val next=ReviewSchedule.next(old,now,correct).let {
                        if(guided)it.copy(due=now+600_000L) else it
                    }
                    db.execSQL("INSERT OR REPLACE INTO schedule VALUES(?,?,?,?,?)",
                        arrayOf<Any>(card.key,next.last,next.stability,next.difficulty,next.due))
                    updates[card.key]=next
                }
                db.setTransactionSuccessful()
            } finally {db.endTransaction()}
            if(recorded)total.count(source,correct)
            total.json()
        }
        if(drill)return JSONObject().put("stats",stats.json()).put("today",day)
        val fen=question.route.before.fen
        stats.count(fen,-1)
        progress.putAll(updates)
        stats.count(fen,1)
        familiarity[fen]=question.cards.minOf { c->progress[c.key]?.let { (it.due-it.last)/ReviewSchedule.DAY } ?: 0L }
        return JSONObject().put("today",day).put("due",matched.minOf { progress.getValue(it.key).due }).put("stats",stats.json())
    }
}
