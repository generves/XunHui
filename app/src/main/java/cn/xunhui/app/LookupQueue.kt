package cn.xunhui.app

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class PausedLookup(val keys:List<String>,val limited:Set<String>,val approved:Boolean,
                                 val classify:Boolean,val fresh:Boolean,val retryAt:Long)

// All state changes run on the calling dispatcher (the main thread in AppState).
internal class LookupQueue(size:Int,waiting:Set<Int> = emptySet(),var approved:Boolean=false) {
    val pending=(0 until size).toMutableSet()
    val limited=waiting.toMutableSet()

    suspend fun run(ask:suspend (Int)->Boolean,wait:suspend (Int,Int)->Unit,
                    attempt:suspend (Int,Boolean)->Boolean){
        val first=pending.filterNot {it in limited}
        searchBatch(first.size){n->
            val i=first[n]
            if(attempt(i,false))limited.add(i) else pending.remove(i)
        }
        if(pending.isEmpty())return
        if(!approved && !ask(pending.size))return
        approved=true
        var consecutive=0
        while(pending.isNotEmpty()){
            currentCoroutineContext().ensureActive()
            wait(pending.size,consecutive)
            val i=pending.first()
            if(attempt(i,true))consecutive++
            else {
                pending.remove(i)
                limited.remove(i)
                consecutive=0
            }
        }
    }
}
