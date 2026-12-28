package local.learnharness.pad

import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class IdleBookTest {
    @Test fun newPairIsPrivateAndExistingDeviceIsUnchanged() {
        assertFalse(initialNoteAccess(UUID.randomUUID().toString()))
        assertFalse(initialNoteAccess("usb-host"))
        assertFalse(initialNoteAccess(null))
        assertTrue(initialNoteAccess("existing-lan"))
        assertTrue(initialNoteAccess("existing-iroh"))
    }

    @Test(timeout=4000) fun partsDoNotWaitForSlowRenderOrDuplicateAPush() {
        val book=IdleBook()
        val id=UUID.randomUUID().toString()
        val gate=CountDownLatch(1)
        var calls=0
        val answer="含回收站和中文字符".repeat(3000)
        val bytes=Base64.getEncoder().encodeToString("独立测试".toByteArray())
        val start=BookPart(id,0,0,bytes.take(4),false)
        val next=BookPart(id,4,0,bytes.drop(4),true)
        fun poll(part:BookPart)=book.step(part,"pc1/page") { text,current->
            assertEquals("独立测试",text)
            calls++
            gate.await()
            check(current())
            answer
        }
        try {
            assertEquals(4,poll(start).next)
            assertEquals(4,poll(start).next)
            assertNull(poll(next).chunk)
            assertNull(poll(next).chunk)
            gate.countDown()
            val result=StringBuilder()
            while(true) {
                val part=BookPart(id,bytes.length,result.length,"",true)
                val p=poll(part)
                if(p.chunk==null) { Thread.sleep(2); continue }
                assertEquals(p,poll(part))
                assertTrue(p.chunk.length<=16384)
                result.append(p.chunk)
                if(p.last)break
            }
            assertEquals(1,calls)
            assertEquals(answer,String(Base64.getDecoder().decode(result.toString())))
            assertTrue(runCatching { book.step(next,"pc2/page") { _,_-> "unreachable" } }.isFailure)
            book.reset()
            assertTrue(runCatching { poll(next) }.isFailure)
            assertTrue(runCatching { poll(start.copy(chunk="x".repeat(16385))) }.isFailure)
        } finally { gate.countDown();book.close() }
    }

    @Test(timeout=3000) fun revokeDuringExportInvalidatesTheResult() {
        val book=IdleBook()
        val start=CountDownLatch(1)
        val gate=CountDownLatch(1)
        val stopped=CountDownLatch(1)
        val input=BookPart(UUID.randomUUID().toString(),0,0,"YQ==",true)
        try {
            book.step(input,"first") { _,current->
                start.countDown()
                gate.await()
                if(!current())stopped.countDown()
                "private"
            }
            assertTrue(start.await(1,TimeUnit.SECONDS))
            book.reset()
            gate.countDown()
            assertTrue(stopped.await(1,TimeUnit.SECONDS))
        } finally { gate.countDown(); book.close() }
    }
}
