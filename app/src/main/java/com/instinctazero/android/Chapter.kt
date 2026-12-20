package com.instinctazero.android

import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.move.MoveList
import org.json.JSONArray
import org.json.JSONObject
import java.io.Reader

/** One chapter in source order. IDs are local to the chapter, not repertoire identities. */
internal class Chapter(val headers: JSONObject, val initial: String) {
    class Ply(val id:Int, val parent:Ply?, val uci:String, val san:String, val fen:String,
              var comment:String="", var before:String="", var nags:String="") {
        val children=mutableListOf<Ply>()
        fun notes()=if(comment.isEmpty() && before.isEmpty() && nags.isEmpty()) "" else
            JSONObject().put("after",comment).put("before",before).put("nag",nags).toString()
    }
    val start=Ply(0,null,"","",initial)
    val nodes=mutableListOf(start)
    fun append(parent:Ply,u:String,san:String,fen:String,comment:String="",before:String="",nag:String=""):Ply {
        val child=Ply(nodes.size,parent,u,san,fen,comment,before,nag)
        nodes.add(child)
        parent.children.add(child)
        return child
    }
    fun title(extra:JSONObject?=null):String {
        val tags=mutableMapOf<String,String>()
        for(source in listOfNotNull(extra,headers)) for(key in source.keys()) {
            val value=(source.opt(key) as? String)?.trim() ?: continue
            if(value.isNotEmpty() && value!="?" && value!="*")tags[key.lowercase().replace("_","")]=value
        }
        val named=listOf("chaptername","chaptertitle","linename","line","title","name","chapter","section","studyname")
            .firstNotNullOfOrNull { tags[it] }
        val players=listOfNotNull(tags["white"],tags["black"]).filterNot {
            it.lowercase() in setOf("player","opponent","white","black","unknown")
        }.joinToString(" – ")
        val event=tags["event"]?.takeUnless { it.lowercase() in setOf("casual game","training","?","unknown") }
        val opening=listOfNotNull(tags["opening"],tags["variation"],tags["subvariation"]).distinct().joinToString(" · ")
        return (named ?: players.ifEmpty { event ?: opening }).take(160)
            .ifBlank { generateSequence(start.children.firstOrNull()) { it.children.firstOrNull() }
                .take(6).joinToString(" ") { it.san }.ifBlank { "Starting position" } }
    }
    fun listing(n:Int,extra:JSONObject?=null):JSONObject {
        val item=JSONObject().put("n",n).put("name",title(extra))
        for(tag in listOf("White","Black","WhiteElo","BlackElo","Result","Event","Site","Round","Date","Opening","Variation","ECO")) {
            val v=headers.optString(tag)
            if(v.isNotBlank() && v!="?" && v!="*")item.put(tag,v)
        }
        return item
    }
    fun metadata(slot:String)=JSONObject().put("v",2).put("workspace",slot).put("initialFen",initial)
        .put("title",title()).put("subtitle",headers.optString("Result","*")).put("tab","moves")
        .put("headers",headers).put("rootNote",start.comment).put("cursor",JSONArray())
    fun walk(visit:(Ply,Int)->Unit) {
        val queue=ArrayDeque<Ply>()
        queue.add(start)
        while(queue.isNotEmpty()){
            val parent=queue.removeFirst()
            parent.children.forEachIndexed { index,child -> visit(child,index);queue.add(child) }
        }
    }
    fun state(slot:String):JSONObject {
        val rows=JSONArray()
        walk { p,i -> rows.put(JSONObject().put("id",p.id).put("p",p.parent!!.id).put("o",i)
            .put("u",p.uci).put("note",p.notes()).put("fen",p.fen).put("san",p.san)) }
        return metadata(slot).put("nodes",rows)
    }

    /** Serialize the principal move, its sibling variations and then the continuation. */
    fun write(out:Appendable) {
        val tags=JSONObject(headers.toString())
        if(initial!=START)tags.put("SetUp","1").put("FEN",initial)
        val result=tags.optString("Result").takeIf { it in results } ?: "*"
        tags.put("Result",result)
        for(k in listOf("Event","Site","Date","Round","White","Black","Result").union(tags.keys().asSequence().toSet())) {
            if(!k.matches(Regex("[A-Za-z0-9_]+")))continue
            val v=tags.optString(k,"?").replace("\\","\\\\").replace("\"","\\\"").replace('\n',' ').replace('\r',' ')
            out.append("[$k \"$v\"]\n")
        }
        out.append("\n")
        fun note(text:String) { if(text.isNotBlank())out.append("{"+text.replace('}',')')+"} ") }
        note(start.comment)
        val parts=initial.split(" ")
        val offset=(parts[5].toInt()-1)*2+if(parts[1]=="w")0 else 1
        data class Step(val parent:Ply,val ply:Int,val alt:Int=0,val numbered:Boolean=false)
        val stack=ArrayDeque<Step>()
        stack.add(Step(start,offset,numbered=true))
        while(stack.isNotEmpty()){
            val s=stack.removeLast()
            if(s.alt<0){out.append(") ");continue}
            val p=s.parent.children.getOrNull(s.alt) ?: continue
            if(s.alt>0)out.append("(")
            note(p.before)
            if(s.ply%2==0 || s.numbered || p.before.isNotBlank())
                out.append((s.ply/2+1).toString()+if(s.ply%2==0)". " else "... ")
            out.append(p.san+" ")
            if(p.nags.isNotBlank())out.append(p.nags+" ")
            note(p.comment)
            val split=s.alt==0 && s.parent.children.size>1
            stack.add(Step(p,s.ply+1,numbered=split || p.comment.isNotBlank()))
            if(split)for(i in s.parent.children.lastIndex downTo 1){
                stack.add(Step(s.parent,0,-1));stack.add(Step(s.parent,s.ply,i,true))
            }
        }
        out.append(result+"\n\n")
    }
    companion object {
        const val START="rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
        val results=setOf("*","1-0","0-1","1/2-1/2")
        private val header=Regex("""^\[(\w+)\s+"((?:\\.|[^"\\])*)"\s*\]$""")
        private val token=Regex("""\{[^}]*\}|;[^\n]*|\(|\)|\$\d+|[^\s{}();$]+""")
        private val moveNumber=Regex("""^(?:\d+\.+|\.+)""")
        private val annotation=Regex("""[!?]+$""")
        private val nags=listOf("","!","?","!!","??","!?","?!")
        fun read(input:Reader, accept:(Chapter)->Unit) {
            var tags=JSONObject()
            val body=StringBuilder()
            var comment=false
            fun flush(){
                if(body.isBlank() && tags.length()==0)return
                val initial=tags.optString("FEN",START)
                require(initial.split(' ').size==6)
                val page=Chapter(tags,initial)
                page.parse(body.toString())
                accept(page)
                tags=JSONObject()
                body.clear()
            }
            input.forEachLine { raw ->
                val line=raw.trim().removePrefix("\uFEFF")
                val match=if(!comment)header.matchEntire(line) else null
                if(match!=null){
                    if(body.isNotBlank())flush()
                    tags.put(match.groupValues[1],match.groupValues[2].replace(Regex("""\\(["\\])""")) { it.groupValues[1] })
                }else if(!line.startsWith("%") && line.isNotEmpty()){
                    for(ch in line){
                        if(!comment && ch==';')break
                        if(ch=='{')comment=true
                        if(ch=='}')comment=false
                    }
                    body.appendLine(line)
                    if(!comment && line.substringAfterLast(' ') in results)flush()
                }
            }
            require(!comment)
            flush()
        }
    }

    private fun parse(body:String){
        val board=Board()
        board.loadFromFen(initial)
        var here=start
        var pending=""
        val stack=ArrayDeque<Ply>()
        var first=true
        fun nag(value:String) { here.nags=(here.nags+" "+value).trim() }
        fun join(a:String,b:String)=if(a.isBlank())b else a+"\n"+b
        for(item in token.findAll(body)){
            val t=item.value.replaceFirst(moveNumber,"")
            when {
                t.isEmpty() || t=="e.p." -> Unit
                t.startsWith("{") || t.startsWith(";") -> {
                    val text=t.drop(1).removeSuffix("}").trim()
                    if(first && here!==start || first && stack.isNotEmpty())pending=join(pending,text)
                    else here.comment=join(here.comment,text)
                }
                t=="(" -> {stack.add(here);here=requireNotNull(here.parent);first=true}
                t==")" -> {here=stack.removeLast();first=false}
                t in results -> if(stack.isEmpty())headers.put("Result",t)
                t.startsWith("$") -> nag(t)
                else -> {
                    val suffix=annotation.find(t)?.value.orEmpty()
                    val san=t.removeSuffix(suffix).replace('0','O')
                    if(san.isNotBlank()){
                        board.loadFromFen(here.fen)
                        val move=MoveList(here.fen).apply { addSanMove(san,true,true) }.single()
                        require(move in board.legalMoves() && board.doMove(move)) { "Illegal move at ply "+nodes.size+" "+san+" "+move }
                        here=append(here,move.toString(),san,RepertoireLegalMoves.canonical(board)+" "+board.fen.split(' ').takeLast(2).joinToString(" "),before=pending)
                        first=false;pending=""
                    }
                    val n=nags.indexOf(suffix)
                    if(n>0)nag("$"+n)
                }
            }
        }
        require(stack.isEmpty() && (nodes.size>1 || headers.length()>0))
    }
}
