package com.instinctazero.android

import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.ln1p

/** Offline, aggregate-only Lichess Elite frequencies. Format: tools/repertoire/Popularity.java.
 * Accessed on the repertoire executor. Even the maximum boost is less than one direct game. */
internal class OpeningPopularity(bytes:ByteArray) {
    private val data=ByteBuffer.wrap(bytes)
    private val digest=MessageDigest.getInstance("SHA-256")
    private val key=ByteArray(32)
    private val prefix=ByteBuffer.wrap(key)
    // Do not reshuffle whole systems over tiny differences at ubiquitous
    // starting positions. Saturate at roughly 10% of the corpus.
    private fun weight(n:Int)=.05*ln1p(minOf(n,28000).toDouble())
    fun bonus(fen:String):Double {
        if(fen==RepertoireStore.START_POSITION)return weight(28000)
        digest.update(fen.toByteArray(Charsets.US_ASCII))
        digest.digest(key,0,key.size)
        val hash=prefix.getLong(0)
        var lo=0
        var hi=data.limit()/10-1
        while(lo<=hi) {
            val mid=(lo+hi) ushr 1
            val stored=data.getLong(mid*10)
            when {
                stored<hash -> lo=mid+1
                stored>hash -> hi=mid-1
                else -> return weight(data.getShort(mid*10+8).toInt() and 65535)
            }
        }
        return 0.0
    }
}
