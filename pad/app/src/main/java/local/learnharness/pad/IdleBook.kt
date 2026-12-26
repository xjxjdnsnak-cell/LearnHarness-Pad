package local.learnharness.pad

import java.util.Base64
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future

// The transport thread copies one small part. Room access and rendering stay
// on workers. A repeated offset after a lost reply never applies the push twice.
internal data class BookPart(val id:String,val offset:Int,val read:Int,val chunk:String,val last:Boolean)
internal data class BookReply(val next:Int,val read:Int,val chunk:String?=null,val last:Boolean=false)

internal class IdleBook {
    private class Job(val id:String,val scope:String) {
        val request=StringBuilder()
        var answer:Future<String>?=null
    }
    private val worker=Executors.newSingleThreadExecutor { r -> Thread(r,"IdleNotes").apply { isDaemon=true } }
    @Volatile private var current:Job?=null

    @Synchronized fun step(part:BookPart,scope:String,process:(String,()->Boolean)->String):BookReply {
        require(part.chunk.length<=CHUNK && part.offset>=0 && part.read>=0)
        val job=current?.takeIf { it.id==part.id && it.scope==scope } ?: run {
            require(part.offset==0 && part.read==0 && part.id.length==36 && UUID.fromString(part.id).toString()==part.id)
            reset()
            Job(part.id,scope).also { current=it }
        }
        val end=part.offset+part.chunk.length
        require(end in 1..LIMIT)
        if(part.offset==job.request.length && job.answer==null) {
            require(part.chunk.isNotEmpty())
            job.request.append(part.chunk)
            if(part.last)job.answer=worker.submit<String> {
                val body=String(Base64.getDecoder().decode(job.request.toString()),Charsets.UTF_8)
                check(current===job)
                val output=process(body) { current===job }
                check(current===job)
                Base64.getEncoder().encodeToString(output.toByteArray()).also { require(it.length<=LIMIT) }
            }
        } else {
            require(end==job.request.length && job.request.substring(part.offset)==part.chunk)
        }
        val fallback=BookReply(end,part.read)
        val pending=job.answer ?: return fallback
        if(!pending.isDone)return fallback
        val answer=pending.get()
        require(part.read<answer.length)
        val limit=minOf(part.read+CHUNK,answer.length)
        return BookReply(end,part.read,answer.substring(part.read,limit),limit==answer.length)
    }
    @Synchronized fun reset() {
        val old=current
        current=null
        old?.answer?.cancel(false)
    }
    fun close() { reset(); worker.shutdownNow() }
    private companion object {
        const val CHUNK=16*1024
        const val LIMIT=8*1024*1024
    }
}
