package com.instinctazero.android

import android.database.sqlite.SQLiteDatabase
import java.io.Reader
import java.io.File
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** All file parsing, projection, export and position search run off the UI thread.
 * Source files are read-only. The editable PGN is a view of the same moves and notes
 * that the board saves, not a second file that can drift out of date. */
internal class StudyShelf(private val studies:StudyDatabase,private val books:RepertoireStore,private val cacheDir:File?=null) {
    companion object {
        // Only a chess-specific clipboard offer crosses the bridge before consent.
        fun clipboard(raw:String):Pair<String,String>? {
            val text=raw.trim().removePrefix("\uFEFF").trimStart()
            if(text.isEmpty())return null
            if(text.length<=200 && text.count { it=='/' }==7) {
                val fields=text.split(Regex("\\s+"))
                val board=fields.first()
                if(board.count { it=='K' }==1 && board.count { it=='k' }==1) {
                    val fen=runCatching { PositionFen.checked(if(fields.size==4)"$text 0 1" else text) }.getOrNull()
                    if(fen!=null)return "fen" to fen
                }
            }
            val start=text.take(1024)
            if(Regex("""^(?:\[\w+\s+"[^"\r\n]*"\s*]|\d+\.{1,3}\s*(?:[KQRBN]?[a-h1-8]?x?[a-h][1-8]|[O0]-[O0]))""").containsMatchIn(start))
                return "pgn" to raw
            return null
        }
    }

    private fun id()=UUID.randomUUID().toString().replace("-","")
    private fun <T> write(block:(SQLiteDatabase)->T):T=studies.open().use { db ->
        db.beginTransaction()
        try { block(db).also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }
    // Fingerprint the original stream, never the editable board or filename. A
    // private spool bounds memory and avoids re-opening a changing content URI.
    fun importFile(name:String,reader:Reader):JSONObject {
        val temp=File.createTempFile("course-", ".tmp",cacheDir)
        try {
            val sha=MessageDigest.getInstance("SHA-256")
            DigestOutputStream(temp.outputStream().buffered(),sha).writer().use { reader.copyTo(it) }
            val key=android.util.Base64.encodeToString(sha.digest(),android.util.Base64.NO_WRAP)
            val previous=studies.open().use { db ->
                db.rawQuery("SELECT file FROM course_sources WHERE digest=?",arrayOf(key)).use {
                    if(it.moveToFirst())it.getString(0) else null
                }
            }
            val match=previous ?: legacyMatch(name,temp)
            if(match!=null)return write { db ->
                db.execSQL("INSERT OR IGNORE INTO course_sources VALUES(?,?)",arrayOf(key,match))
                db.delete("closed_courses","file=?",arrayOf(match))
                db.rawQuery("SELECT name,chapters,rep FROM courses WHERE id=?",arrayOf(match)).use {
                    check(it.moveToFirst())
                    JSONObject().put("file",match).put("name",it.getString(0)).put("count",it.getInt(1))
                        .put("rep",it.getString(2)).put("existing",true)
                }
            }
            return temp.bufferedReader().use { insertCourse(name,it,key) }
        }finally{temp.delete()}
    }

    // Older versions kept no input fingerprint. Only adopt a previous copy if
    // its actual headers, annotations and entire variation tree still agree.
    private fun legacyMatch(name:String,input:File):String?=studies.open().use { db ->
        val candidates=
            db.rawQuery("SELECT id,chapters FROM courses WHERE name=? AND id NOT IN (SELECT file FROM course_sources) ORDER BY rep IS NULL,rowid DESC",arrayOf(name.take(180))).use { r ->
                buildList { while(r.moveToNext())add(r.getString(0) to r.getInt(1)) }
            }
            .toMutableList()
        if(candidates.isEmpty())return@use null
        var n=0
        input.bufferedReader().use { source ->
            Chapter.read(source){ chapter ->
                n++
                if(candidates.isNotEmpty()){
                    val expected=buildString { chapter.write(this) }
                    candidates.removeAll { (id,count) ->
                        n>count || buildString { fromBoard("pgn:$id:$n",db).write(this) }!=expected
                    }
                }
            }
        }
        candidates.firstOrNull { it.second==n }?.first
    }

    private fun insertCourse(name:String,reader:Reader,digest:String):JSONObject=write { db ->
        val file=id()
        var count=0
        val move=db.compileStatement("INSERT INTO moves VALUES(?,?,?,?,?)")
        val detail=db.compileStatement("INSERT INTO details VALUES(?,?,?,?,?)")
        try {
            Chapter.read(reader) { chapter ->
                val slot="pgn:$file:"+ ++count
                val meta=chapter.metadata(slot)
                db.execSQL("INSERT INTO boards VALUES(?,?,0)",arrayOf(slot,meta.toString()))
                chapter.walk { ply,ordinal ->
                    move.bindString(1,slot);move.bindLong(2,ply.id.toLong());move.bindLong(3,ply.parent!!.id.toLong())
                    move.bindLong(4,ordinal.toLong());move.bindString(5,ply.uci);move.executeInsert()
                    detail.bindString(1,slot);detail.bindLong(2,ply.id.toLong())
                    detail.bindString(3,RepertoireStore.position(ply.fen))
                    detail.bindString(4,ply.san);detail.bindString(5,ply.notes());detail.executeInsert()
                }
            }
        }finally {move.close();detail.close()}
        require(count>0)
        db.execSQL("INSERT INTO courses VALUES(?,?,?,NULL)",arrayOf(file,name.take(180),count))
        db.execSQL("INSERT INTO course_sources VALUES(?,?)",arrayOf(digest,file))
        JSONObject().put("file",file).put("name",name).put("count",count)
    }
    private fun snapshot(slot:String,label:String):JSONObject=write { db ->
        val key="saved:"+id()
        val meta=db.rawQuery("SELECT metadata FROM boards WHERE slot=?",arrayOf(slot)).use {
            require(it.moveToFirst());JSONObject(it.getString(0))
        }
        if(!meta.isNull("gameId"))meta.put("fromGames",true)
        meta.put("workspace",key).put("title",label).remove("gameId")
        meta.remove("course")
        meta.remove("editedPosition")
        db.execSQL("INSERT INTO boards VALUES(?,?,1)",arrayOf(key,meta.toString()))
        db.execSQL("INSERT INTO moves SELECT ?,id,parent,ordinal,uci FROM moves WHERE slot=?",arrayOf(key,slot))
        db.execSQL("INSERT INTO details SELECT ?,id,fen,san,notes FROM details WHERE slot=?",arrayOf(key,slot))
        db.execSQL("INSERT INTO shelf VALUES(?,?,?,1)",arrayOf(key,System.currentTimeMillis(),label))
        JSONObject().put("slot",key)
    }
    // Never discard a game workspace or a course chapter to tidy the recent list.
    // Imported trees can contain sidelines before the user has made a single edit.
    private val historySlots = """
        SELECT s.slot FROM shelf s WHERE s.stamp>=0 AND (s.pinned=1 OR (
          EXISTS (SELECT 1 FROM moves m WHERE m.slot=s.slot AND m.ordinal>0)
          AND ((s.slot NOT GLOB 'pgn:*' AND s.slot NOT GLOB 'rep:*') OR
            EXISTS (SELECT 1 FROM details d WHERE d.slot=s.slot AND d.notes='{"personal":true}'))
        ))
    """.trimIndent()

    private fun library(section:String)=studies.open().use { db ->
        val files=JSONArray()
        if(section!="history")db.rawQuery("SELECT id,name,chapters,rep,id IN (SELECT file FROM closed_courses) FROM courses ORDER BY rowid DESC",null).use { r ->
            while(r.moveToNext())files.put(JSONObject().put("file",r.getString(0)).put("name",r.getString(1))
                .put("count",r.getInt(2)).put("rep",r.getString(3)).put("closed",r.getInt(4)!=0))
        }
        val boards=JSONArray()
        if(section=="history" || section.isEmpty())db.rawQuery("SELECT b.slot,b.metadata,s.pinned FROM shelf s JOIN boards b ON b.slot=s.slot WHERE s.slot IN ($historySlots) ORDER BY s.pinned DESC,s.stamp DESC",null).use { r ->
            var recent=0
            while(r.moveToNext()){
                if(r.getInt(2)==0 && ++recent>32)break
                val m=JSONObject(r.getString(1))
                boards.put(JSONObject().put("slot",r.getString(0)).put("name",m.optString("title")).put("fromGames",m.optBoolean("fromGames") || !m.isNull("gameId")).put("pinned",r.getInt(2)==1)
                    .put("ply",m.optJSONArray("cursor")?.length() ?: 0)
                    .put("black",m.optBoolean("black")).put("last",m.optJSONArray("cursor")?.let { it.optString(it.length()-1) })
                    .put("fen",m.optString("previewFen").ifEmpty { preview(db,r.getString(0),m) }))
            }
        }
        JSONObject().put("files",files).put("boards",boards).also {
            if(section!="history" && section!="link") {
                val list=books.catalog().getJSONArray("repertoires")
                if(section=="books" && list.length()>0) {
                    val counts=mutableMapOf<String,Int>()
                    books.librarySource().use { source ->
                        if(source.rawQuery("SELECT 1 FROM sqlite_master WHERE name='games'",null).use { r->r.moveToFirst() })
                            source.rawQuery("SELECT repertoire_id,count(*) FROM games GROUP BY repertoire_id",null).use { r->
                                while(r.moveToNext())counts[r.getString(0)]=r.getInt(1)
                            }
                    }
                    for(i in 0 until files.length())files.getJSONObject(i).also { f ->
                        if(f.has("rep"))counts[f.getString("rep")]=f.getInt("count")
                    }
                    for(i in 0 until list.length())list.getJSONObject(i).also { book ->
                        book.put("count",counts[book.getString("id")] ?: 1)
                    }
                }
                it.put("books",list)
            }
        }
    }
    private fun preview(db:SQLiteDatabase,slot:String,meta:JSONObject):String {
        var fen=meta.getString("initialFen")
        var parent=0
        val path=meta.optJSONArray("cursor") ?: return fen
        for(i in 0 until path.length()) {
            db.rawQuery("SELECT m.id,d.fen FROM moves m JOIN details d USING(slot,id) WHERE m.slot=? AND m.parent=? AND m.uci=?",
                arrayOf(slot,parent.toString(),path.getString(i))).use { r ->
                if(!r.moveToFirst())return fen
                parent=r.getInt(0);fen=r.getString(1)
            }
        }
        return fen
    }
    private fun fromBoard(slot:String,db:SQLiteDatabase?=null):Chapter {
        val state=if(db==null)JSONObject(studies.current(requested=slot)) else requireNotNull(studies.readBoard(db,slot))
        val chapter=Chapter(state.optJSONObject("headers") ?: JSONObject().put("Event",state.optString("title")),state.getString("initialFen"))
        chapter.start.comment=state.optString("rootNote")
        val map=mutableMapOf(0 to chapter.start)
        val rows=state.getJSONArray("nodes")
        val children=(0 until rows.length()).map { rows.getJSONObject(it) }.groupBy { it.getInt("p") }
        val queue=ArrayDeque<Int>()
        queue.add(0)
        while(queue.isNotEmpty()){
            val parent=queue.removeFirst()
            for(n in children[parent].orEmpty()){
                val u=n.getString("u")
                val notes=n.optString("note").takeIf { it.isNotBlank() }?.let(::JSONObject)
                val p=map.getValue(parent)
                var fen=n.optString("fen")
                var san=n.optString("san")
                if(fen.isBlank() || san.isBlank()){
                    san=RepertoireLegalMoves.san(p.fen,u)
                    fen=RepertoireLegalMoves.from(p.fen).first { it.uci==u }.fen
                }
                val key=n.getInt("id")
                map[key]=chapter.append(p,u,san,fen,notes?.optString("after").orEmpty(),
                    notes?.optString("before").orEmpty(),notes?.optString("nag").orEmpty())
                queue.add(key)
            }
        }
        return chapter
    }

    private fun link(file:String,side:String):JSONObject {
        val entries=JSONObject()
        var root=""
        val name=studies.open().use { db ->
            db.rawQuery("SELECT name,chapters FROM courses WHERE id=? AND rep IS NULL",arrayOf(file)).use { rows ->
                require(rows.moveToFirst())
                for(i in 1..rows.getInt(1)){
                    val chapter=fromBoard("pgn:$file:$i",db)
                    val start=RepertoireStore.position(chapter.initial)
                    if(i==1)root=start
                    require(start==root) { "A repertoire needs a common starting position." }
                    for(p in chapter.nodes){
                        val fen=RepertoireStore.position(p.fen)
                        if(p.comment.isNotBlank()){
                            val key=RepertoirePositionBook.commentKey(fen)
                            val old=entries.optJSONObject(key)?.optString("comment")
                            entries.put(key,JSONObject().put("scope","comment").put("fen",fen)
                                .put("comment",listOfNotNull(old,p.comment).distinct().joinToString("\n").also { require(it.length<=65536) }))
                        }
                        val before=RepertoireStore.position(p.parent?.fen ?: continue)
                        val key=RepertoirePositionBook.edgeKey(before,p.uci)
                        if(!entries.has(key))entries.put(key,JSONObject().put("scope","position").put("added",true)
                            .put("kind","repertoire").put("before",before).put("fen",fen).put("san",p.san)
                            .put("uci",p.uci).put("chapter",i))
                    }
                }
                rows.getString(0).substringBeforeLast('.').take(80)
            }
        }
        val rep=books.saveRepertoire(JSONObject().put("name",name).put("side",side).put("root",root),entries).getString("created_id")
        write { it.execSQL("UPDATE courses SET rep=? WHERE id=?",arrayOf(rep,file)) }
        return JSONObject().put("rep",rep)
    }

    private fun linked(file:String):String=studies.open().use { db ->
        db.rawQuery("SELECT rep FROM courses WHERE id=?",arrayOf(file)).use { r ->
            if(r.moveToFirst())r.getString(0).orEmpty() else ""
        }
    }
    private fun fileFor(rep:String)=studies.open().use { db ->
        db.rawQuery("SELECT id FROM courses WHERE rep=?",arrayOf(rep)).use { r -> if(r.moveToFirst())r.getString(0) else "" }
    }
    private fun chapters(file:String,rep:String):JSONArray {
        val out=JSONArray()
        if(file.isNotBlank())studies.open().use { db ->
            db.rawQuery("SELECT slot,metadata FROM boards WHERE slot GLOB ? ORDER BY length(slot),slot",arrayOf("pgn:$file:*")).use { r ->
                while(r.moveToNext()){
                    val meta=JSONObject(r.getString(1))
                    val chapter=Chapter(meta.optJSONObject("headers") ?: JSONObject(),meta.getString("initialFen"))
                    val info=chapter.listing(r.getString(0).substringAfterLast(':').toInt())
                    if(info.getString("name")=="Starting position")info.put("name",meta.optString("title"))
                    out.put(info)
                }
            }
        } else books.librarySource().use { db ->
            val local=db.rawQuery("SELECT local FROM uz_library WHERE rep=?",arrayOf(rep)).use {it.moveToFirst() && it.getInt(0)==1}
            if(local)out.put(JSONObject().put("n",1).put("name","My lines"))
            else db.rawQuery("SELECT * FROM games WHERE repertoire_id=? ORDER BY game_number",arrayOf(rep)).use { r ->
                val metadata=r.getColumnIndex("metadata")
                while(r.moveToNext()) {
                    val n=r.getInt(r.getColumnIndexOrThrow("game_number"))
                    val extra=if(metadata<0)null else r.getString(metadata)?.let { JSONObject(it) }
                    val chapter=Chapter(JSONObject(r.getString(r.getColumnIndexOrThrow("headers"))),Chapter.START)
                    val info=chapter.listing(n,extra)
                    if(info.getString("name")=="Starting position"){
                        val moves=db.rawQuery("SELECT san FROM nodes WHERE repertoire_id=? AND game_number=? AND san IS NOT NULL ORDER BY id LIMIT 6",arrayOf(rep,n.toString())).use { rows ->
                            buildList { while(rows.moveToNext())add(rows.getString(0)) }.joinToString(" ")
                        }
                        if(moves.isNotBlank())info.put("name",moves)
                    }
                    out.put(info)
                }
            }
        }
        return out
    }

    private fun source(db:SQLiteDatabase,rep:String,index:Int):Chapter {
        db.rawQuery("SELECT name,root FROM uz_library WHERE rep=? AND local=1",arrayOf(rep)).use {
            if(it.moveToFirst())return Chapter(JSONObject().put("Event",it.getString(0)),it.getString(1)+" 0 1")
        }
        val chapter=db.rawQuery("SELECT headers FROM games WHERE repertoire_id=? AND game_number=?",arrayOf(rep,index.toString())).use {
            require(it.moveToFirst())
            val tags=JSONObject(it.getString(0))
            Chapter(tags,tags.optString("FEN",Chapter.START))
        }
        val row=mutableMapOf<Int,Chapter.Ply>()
        db.rawQuery("SELECT id,parent_id,uci,san,fen,comment,starting_comment,nags FROM nodes WHERE repertoire_id=? AND game_number=? ORDER BY id",arrayOf(rep,index.toString())).use { r ->
            while(r.moveToNext()){
                if(r.isNull(1)){
                    chapter.start.comment=r.getString(5).orEmpty()
                    row[r.getInt(0)]=chapter.start
                } else {
                    val parent=row[r.getInt(1)] ?: continue
                    if(r.getString(2)=="0000")continue // Non-playable annotations never become moves.
                    val nags=JSONArray(r.getString(7) ?: "[]")
                    row[r.getInt(0)]=chapter.append(parent,r.getString(2),r.getString(3),r.getString(4),
                        r.getString(5).orEmpty(),r.getString(6).orEmpty(),(0 until nags.length()).joinToString(" ") { "$"+nags.getInt(it) })
                }
            }
        }
        return chapter
    }

    private class Overlay(edits:JSONObject) {
        val notes=mutableMapOf<String,String>()
        val edges=mutableMapOf<String,MutableList<JSONObject>>()
        init {
            for(k in edits.keys()){
                val e=edits.getJSONObject(k)
                if(e.optString("scope")=="comment")notes[e.getString("fen")]=e.getString("comment")
                else if(e.has("before"))edges.getOrPut(RepertoireStore.position(e.getString("before"))) { mutableListOf() }.add(e)
            }
        }
        fun apply(chapter:Chapter):Chapter {
            val expanded=mutableSetOf<String>()
            val queue=ArrayDeque<Chapter.Ply>()
            queue.add(chapter.start)
            while(queue.isNotEmpty()){
                val p=queue.removeFirst()
                val fen=RepertoireStore.position(p.fen)
                notes[fen]?.let { note ->
                    if(p.comment!=note && p.comment.isNotBlank())p.comment=listOf(note,"Source: "+p.comment).filter(String::isNotBlank).joinToString("\n")
                    else p.comment=note
                }
                val first=expanded.add(fen)
                for(e in edges[fen].orEmpty()){
                    val u=e.optString("uci")
                    var child=p.children.find { it.uci==u }
                    if(e.optBoolean("deleted")){p.children.remove(child);continue}
                    if(child==null && first && e.optBoolean("added") && !e.has("chapter"))
                        child=chapter.append(p,u,e.getString("san"),e.getString("fen"))
                    if(child!=null)when(e.optString("kind")){
                        "main" -> {p.children.remove(child);p.children.add(0,child)}
                        "alternative","analysis","refutation","information" -> child.comment=(child.comment+" ["+e.getString("kind")+"]").trim()
                    }
                }
                queue.addAll(p.children)
            }
            return chapter
        }
    }

    private fun find(target:String,approximate:Boolean,only:String,fileId:String,analyses:Boolean):JSONArray {
        val wanted=RepertoireStore.position(target)
        val hits=mutableListOf<JSONObject>()
        val side=wanted.substringAfter(' ').first()
        fun squares(fen:String)=buildString(64){
            for(c in fen)when(c){
                ' ' -> break
                '/' -> Unit
                in '1'..'8' -> repeat(c-'0'){append('.')}
                else -> append(c)
            }
        }
        val pattern=squares(wanted)
        fun distance(fen:String):Int {
            if(fen==wanted)return 0
            if(!approximate || fen.substringAfter(' ').firstOrNull()!=side)return 100
            val actual=squares(fen)
            if(actual.length!=64 || pattern.length!=64)return 100
            var cost=0
            for(i in 0..63)if(actual[i]!=pattern[i] && ++cost>6)return 100
            return cost.coerceAtLeast(1)
        }
        if(analyses || fileId.isNotBlank())studies.open().use { db ->
            val best=mutableMapOf<String,JSONObject>()
            val scope=if(analyses)"slot IN ($historySlots)" else "slot GLOB ?"
            val args=if(analyses)emptyArray<String>() else arrayOf("pgn:$fileId:*")
            val filter=if(approximate)"" else " AND fen=?"
            db.rawQuery("SELECT slot,fen,id FROM details WHERE $scope$filter",if(approximate)args else args+wanted).use { r ->
                while(r.moveToNext()){
                    val diff=distance(r.getString(1))
                    if(diff>6)continue
                    val key=r.getString(0)
                    if(diff>=(best[key]?.optInt("distance") ?: 100))continue
                    best[key]=JSONObject().put("slot",key).put("target",r.getString(1)).put("node",r.getInt(2)).put("distance",diff)
                }
            }
            db.rawQuery("SELECT slot,metadata FROM boards WHERE $scope ORDER BY length(slot),slot",args).use { r ->
                while(r.moveToNext()){
                    val slot=r.getString(0)
                    val meta=JSONObject(r.getString(1))
                    val initial=RepertoireStore.position(meta.getString("initialFen"))
                    val diff=distance(initial)
                    val hit=if(diff<=6 && diff<=(best[slot]?.optInt("distance") ?: 100))
                        JSONObject().put("slot",slot).put("target",initial).put("node",0).put("distance",diff)
                    else best[slot] ?: continue
                    if(!analyses)hit.put("file",fileId).put("n",slot.substringAfterLast(':').toInt())
                    hits.add(hit.put("fromGames",meta.optBoolean("fromGames") || !meta.isNull("gameId")).put("name",meta.optString("title")).put("ply",meta.optJSONArray("cursor")?.length() ?: 0))
                }
            }
            return JSONArray(hits.sortedBy { it.getInt("distance") })
        }
        val catalog=books.catalog().getJSONArray("repertoires")
        books.librarySource().use { db ->
            for(i in 0 until catalog.length()){
                val book=catalog.getJSONObject(i)
                val rep=book.getString("id")
                if(only.isNotBlank() && rep!=only)continue
                val best=mutableMapOf<Int,JSONObject>()
                fun offer(index:Int,fen:String,ply:Int,move:String){
                    val diff=distance(fen)
                    if(diff>6 || diff>=(best[index]?.optInt("distance") ?: 100))return
                    best[index]=JSONObject().put("rep",rep).put("n",index).put("name",book.getString("name")+" · "+index)
                        .put("target",fen).put("distance",diff).put("ply",ply).put("san",move)
                }
                val file=fileFor(rep)
                if(book.optBoolean("local")){
                    val overlay=Overlay(books.bookEdits(rep))
                    for(index in 1..chapters(file,rep).length()){
                        val page=page(file,rep,index,db,overlay)
                        offer(index,RepertoireStore.position(page.initial),0,"")
                        page.walk { p,_->offer(index,RepertoireStore.position(p.fen),0,p.san) }
                    }
                } else {
                    val filter=if(approximate)"" else " AND n.fen=?"
                    val args=if(approximate)arrayOf(rep) else arrayOf(rep,wanted)
                    db.rawQuery("SELECT n.game_number,n.fen,n.ply,n.san FROM nodes n JOIN uz_occurrences o ON o.rep=n.repertoire_id AND o.oid='s:'||n.id WHERE n.repertoire_id=? AND o.allowed=1 $filter",args).use { r ->
                        while(r.moveToNext())offer(r.getInt(0),r.getString(1),r.getInt(2),r.getString(3).orEmpty())
                    }
                    val overlay=Overlay(books.bookEdits(rep))
                    val incoming=overlay.edges.values.flatten().filter { it.optBoolean("added") && !it.optBoolean("deleted") }.groupBy { it.optString("fen") }
                    for(fen in incoming.keys)if(distance(fen)<=6){
                        val pending=ArrayDeque<String>();pending.add(fen)
                        val seen=mutableSetOf<String>()
                        while(pending.isNotEmpty()){
                            val key=pending.removeFirst()
                            if(!seen.add(key))continue
                            db.rawQuery("SELECT DISTINCT game_number FROM nodes WHERE repertoire_id=? AND fen=?",arrayOf(rep,key)).use { r ->
                                while(r.moveToNext())offer(r.getInt(0),fen,0,"")
                            }
                            for(e in incoming[key].orEmpty())pending.add(e.getString("before"))
                        }
                    }
                }
                if(best.isNotEmpty()){
                    val rows=chapters(file,rep)
                    for(j in 0 until rows.length()){
                        val row=rows.getJSONObject(j)
                        best[row.getInt("n")]?.apply {
                            put("count",rows.length())
                            put("courseName",book.getString("name"))
                            put("name",row.getString("name"))
                        }
                    }
                    hits.addAll(best.values)
                }
            }
        }
        return JSONArray(hits.sortedBy { it.getInt("distance") })
    }

    private fun page(file:String,rep:String,index:Int,db:SQLiteDatabase?,overlay:Overlay?):Chapter {
        val chapter=if(file.isNotEmpty())fromBoard("pgn:$file:$index") else source(requireNotNull(db),rep,index)
        return overlay?.apply(chapter) ?: chapter
    }
    fun export(request:JSONObject,out:Appendable) {
        val slot=request.optString("slot")
        if(slot.isNotEmpty()){fromBoard(slot).write(out);return}
        val rep=request.optString("rep").ifBlank { linked(request.optString("file")) }
        val file=request.optString("file").ifBlank { fileFor(rep) }
        val count=chapters(file,rep).length()
        require(count>0)
        val overlay=rep.takeIf { it.isNotBlank() }?.let { Overlay(books.bookEdits(it)) }
        books.librarySource().use { db ->
            for(i in 1..count)page(file,rep,i,db,overlay).write(out)
        }
    }
    fun run(q:JSONObject):JSONObject {
        val slot=q.optString("slot")
        val file=q.optString("file")
        val rep=q.optString("rep")
        require(slot.isEmpty() || StudyDatabase.validSlot(slot))
        return when(q.getString("action")){
            "library" -> library(q.optString("section"))
            "rename" -> {
                require(rep.isNotBlank())
                books.saveRepertoire(JSONObject().put("id",rep).put("name",q.getString("name")))
            }
            // Visibility belongs to the individual import, not its name, source file or repertoire.
            "file_visibility" -> write { db ->
                if(q.getBoolean("closed"))db.execSQL("INSERT OR IGNORE INTO closed_courses SELECT id FROM courses WHERE id=?",arrayOf(file))
                else db.delete("closed_courses","file=?",arrayOf(file))
                JSONObject().put("closed",q.getBoolean("closed"))
            }
            "close" -> write { db ->
                db.execSQL("UPDATE shelf SET stamp=-1 WHERE slot=? AND pinned=0",arrayOf(slot))
                JSONObject().put("closed",true)
            }
            "delete" -> write { db ->
                require(slot.startsWith("saved:"))
                require(db.rawQuery("SELECT 1 FROM shelf WHERE slot=? AND pinned=1 AND slot NOT IN (SELECT slot FROM active)",arrayOf(slot)).use { it.moveToFirst() })
                for(table in listOf("moves","details","boards","shelf"))db.delete(table,"slot=?",arrayOf(slot))
                JSONObject().put("deleted",true)
            }
            "search" -> JSONObject().put("hits",find(q.getString("fen"),q.optBoolean("near"),rep,if(rep.isEmpty())file else "",q.optBoolean("analyses")))
            "save" -> snapshot(slot,q.getString("name").trim().take(100).ifEmpty { "Analysis" })
            "link" -> link(file,q.getString("side"))
            "list" -> JSONObject().put("rows",chapters(file.ifEmpty { fileFor(rep) },rep))
            "open" -> open(q)
            else -> error("Unknown operation")
        }
    }

    private fun open(q:JSONObject):JSONObject {
        val rep=q.optString("rep").ifBlank { linked(q.optString("file")) }
        val file=q.optString("file").ifBlank { fileFor(rep) }
        val n=q.optInt("n",1)
        if(rep.isEmpty()){
            val key=q.optString("slot").ifBlank { "pgn:$file:$n" }
            return JSONObject(studies.current(requested=key))
        }
        val chapter=books.librarySource().use { db -> page(file,rep,n,db,Overlay(books.bookEdits(rep))) }
        // Keep analysis of an older source available, never replace it with an updated book.
        val state=chapter.state("")
        val version=RepertoireStore.hash(state.toString().toByteArray()).take(20)
        val key="rep:$rep:$n:$version"
        val existing=JSONObject(studies.current(requested=key))
        if(existing.has("v"))return existing
        val black=books.catalog().getJSONArray("repertoires").let { list ->
            (0 until list.length()).map { list.getJSONObject(it) }.find { it.optString("id")==rep }?.optString("side")=="black"
        }
        return state.put("workspace",key).put("black",black).put("revision",0).put("fresh",true)
    }
}
