package asia.nana7mi.arirang.selfcheck.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckContentParserTest {

    @Test
    fun `parses key-value lines and warning markers`() {
        val raw = """
            Android ID: 30bb****fe97c
            /sys/devices/soc0/serial_number = 1234****90 ⚠ LEAK
            网关：192.168.1.1
        """.trimIndent()

        val blocks = CheckContentParser.parse(raw)
        assertEquals(3, blocks.size)
        assertEquals(ContentBlock.KeyValue("Android ID", "30bb****fe97c", false), blocks[0])
        assertEquals(
            ContentBlock.KeyValue("/sys/devices/soc0/serial_number", "1234****90 ⚠ LEAK", true),
            blocks[1]
        )
        assertEquals(ContentBlock.KeyValue("网关", "192.168.1.1", false), blocks[2])
    }

    @Test
    fun `parses installed apps channels into grouped tag lists`() {
        val raw = """
            getInstalledApplications: 2
            com.android.settings
            com.example.demo

            getInstalledPackages: 0
        """.trimIndent()

        val blocks = CheckContentParser.parse(raw)
        assertEquals(2, blocks.size)
        val first = blocks[0] as ContentBlock.Group
        assertEquals("getInstalledApplications", first.title)
        assertEquals("2", first.badge)
        assertEquals(
            listOf(ContentBlock.TagList(listOf("com.android.settings", "com.example.demo"))),
            first.items
        )
        val second = blocks[1] as ContentBlock.Group
        assertEquals("getInstalledPackages", second.title)
        assertEquals("0", second.badge)
        assertTrue(second.items.isEmpty())
    }

    @Test
    fun `parses sensor precision axes`() {
        val raw = """
            Accelerometer:
              X: 0.12  Y: 9.81  Z: -0.04
              → 2 decimal place(s)
            Worst case: 2 decimal place(s)
        """.trimIndent()

        val blocks = CheckContentParser.parse(raw)
        assertEquals(2, blocks.size)
        assertEquals(
            ContentBlock.SensorAxis("Accelerometer", "0.12", "9.81", "-0.04", "2 decimal place(s)"),
            blocks[0]
        )
        assertEquals(ContentBlock.KeyValue("Worst case", "2 decimal place(s)", false), blocks[1])
    }

    @Test
    fun `parses pipe-delimited sensors and paired mac rows`() {
        val sensors = CheckContentParser.parse("BMI26X Accelerometer | Bosch\nAK09918 Magnetometer | AKM")
        assertEquals(
            listOf(
                ContentBlock.DualLabel("BMI26X Accelerometer", "Bosch"),
                ContentBlock.DualLabel("AK09918 Magnetometer", "AKM")
            ),
            sensors
        )

        val bt = CheckContentParser.parse(
            "Device name: Pixel\n\nAirPods\nAA:BB:CC:DD:EE:FF\nWatch\n11:22:33:44:55:66"
        )
        assertEquals(3, bt.size)
        assertEquals(ContentBlock.KeyValue("Device name", "Pixel", false), bt[0])
        assertEquals(ContentBlock.DualLabel("AirPods", "AA:BB:CC:DD:EE:FF"), bt[1])
        assertEquals(ContentBlock.DualLabel("Watch", "11:22:33:44:55:66"), bt[2])
    }

    @Test
    fun `splits pipe-separated multi key-value lines`() {
        val blocks = CheckContentParser.parse("Accuracy: 82.5m | Time: 17:49:30\nIndex: 12 | MTU: 1500")
        assertEquals(
            listOf(
                ContentBlock.KeyValue("Accuracy", "82.5m", false),
                ContentBlock.KeyValue("Time", "17:49:30", false),
                ContentBlock.KeyValue("Index", "12", false),
                ContentBlock.KeyValue("MTU", "1500", false),
            ),
            blocks
        )
    }

    @Test
    fun `parses compact equals rows from timezone and locale checks`() {
        val blocks = CheckContentParser.parse(
            "java.util.TimeZone.getDefault=Asia/Shanghai\nConfiguration.locales[0]=zh-CN"
        )
        assertEquals(
            listOf(
                ContentBlock.KeyValue("java.util.TimeZone.getDefault", "Asia/Shanghai", false),
                ContentBlock.KeyValue("Configuration.locales[0]", "zh-CN", false),
            ),
            blocks
        )
    }
}
