package asia.nana7mi.arirang.hook.gms

import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GmsReflectionTest {

    @Suppress("unused")
    private class ObfuscatedStaticStatus private constructor(val code: Int, val label: String) {
        override fun toString(): String = "Status{statusCode=$label, resolution=null}"

        companion object {
            @JvmField
            val a = ObfuscatedStaticStatus(16, "CANCELED")

            @JvmField
            val b = ObfuscatedStaticStatus(-1, "SUCCESS_CACHE")

            @JvmField
            val c = ObfuscatedStaticStatus(0, "SUCCESS")
        }
    }

    @Suppress("unused")
    private class StatusCodeMethodStatus private constructor(private val statusCode: Int, val label: String) {
        fun getStatusCode(): Int = statusCode
        override fun toString(): String = "Status{statusCode=$label}"

        companion object {
            @JvmField
            val a = StatusCodeMethodStatus(-1, "SUCCESS_CACHE")

            @JvmField
            val b = StatusCodeMethodStatus(0, "OK")
        }
    }

    @Suppress("unused")
    private class MultiArgCtorStatus(val code: Int, val message: String?)

    @Test
    fun `resolves obfuscated static SUCCESS status field without picking SUCCESS_CACHE`() {
        val status = ObfuscatedStaticStatus::class.java.successStatus()
        assertSame(ObfuscatedStaticStatus.c, status)
    }

    @Test
    fun `prefers exact statusCode zero over SUCCESS_CACHE`() {
        val status = StatusCodeMethodStatus::class.java.successStatus()
        assertSame(StatusCodeMethodStatus.b, status)
    }

    @Test
    fun `falls back to multi-arg int constructor when no static field matches`() {
        val status = MultiArgCtorStatus::class.java.successStatus() as MultiArgCtorStatus
        assertTrue(status.code == 0 && status.message == null)
    }
}
