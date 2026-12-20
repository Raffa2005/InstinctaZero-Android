package com.instinctazero.android

import kotlin.math.*

// FSRS-6, default population parameters, Again (1) / Good (3). Stability is
// the interval at 90% retention. No answer-quality inference from move speed.
// https://github.com/open-spaced-repetition/py-fsrs/blob/main/fsrs/scheduler.py
internal data class ReviewSchedule(val last:Long,val stability:Double,val difficulty:Double,val due:Long) {
    companion object {
        const val DAY=86_400_000L
        private const val DECAY = -0.1542
        private val factor=0.9.pow(1.0/DECAY)-1
        fun next(old:ReviewSchedule?,now:Long,correct:Boolean):ReviewSchedule {
            val grade=if(correct)3 else 1
            fun initial(g:Int)=6.4133-exp(0.8334*(g-1))+1
            val d:Double
            val s:Double
            if(old==null) {
                d=initial(grade)
                s=if(correct)2.3065 else 0.212
            } else {
                val days=max(0L,now-old.last)/DAY
                val strength=old.stability
                val difficulty=old.difficulty
                d=0.001*initial(4)+0.999*(difficulty-3.0194*(grade-3)*(10-difficulty)/9)
                val recall=(1+factor*days/strength).pow(DECAY)
                s=when {
                    days==0L -> strength*max(if(correct)1.0 else 0.0,exp(0.5425*(grade-3+0.0912))*strength.pow(-0.0658))
                    correct -> strength*(1+exp(1.8722)*(11-difficulty)*strength.pow(-0.1666)*expm1((1-recall)*0.796))
                    else -> min(strength/exp(0.5425*0.0912),
                        1.4835*difficulty.pow(-0.0614)*((strength+1).pow(0.2629)-1)*exp((1-recall)*1.6483))
                }
            }
            val interval=if(correct)DAY*s.roundToLong().coerceIn(1,36500) else 600_000L
            return ReviewSchedule(now,s.coerceAtLeast(.001),d.coerceIn(1.0,10.0),now+interval)
        }
    }
}
