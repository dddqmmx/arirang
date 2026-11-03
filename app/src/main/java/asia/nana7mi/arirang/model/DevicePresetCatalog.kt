package asia.nana7mi.arirang.model

data class DevicePreset(
    val id: String,
    val label: String,
    val brand: String,
    val manufacturer: String,
    val model: String,
    val device: String,
    val product: String,
    val board: String,
    val hardware: String,
    val display: String,
    val host: String,
    val buildId: String,
    val tags: String,
    val type: String,
    val user: String,
    val fingerprint: String,
    val time: Long
)

object DevicePresetCatalog {
    const val CUSTOM_ID = "custom"

    /**
     * Pixel 8 Pro on Android 16, the last release of that branch for husky.
     *
     * Every value comes from the OTA Google publishes for this exact build
     * (`husky-ota-cp1a.260505.005-581f4501.zip`): the fingerprint, id and
     * incremental from `ro.system.build.fingerprint` and the OTA metadata, the
     * host from `ro.build.host`, and `date.utc` from `ro.build.date.utc` —
     * which is `Build.TIME` in milliseconds here. `display` is
     * `ro.build.display.id`, not the `ro.build.description` string a user build
     * also carries; Android spells those differently.
     */
    private val defaultPreset = DevicePreset(
        id = "pixel_8_pro_cp1a_260505_005",
        label = "Google Pixel 8 Pro (CP1A.260505.005)",
        brand = "google",
        manufacturer = "Google",
        model = "Pixel 8 Pro",
        device = "husky",
        product = "husky",
        board = "husky",
        hardware = "husky",
        display = "CP1A.260505.005",
        host = "184aed4401b2",
        buildId = "CP1A.260505.005",
        tags = "release-keys",
        type = "user",
        user = "android-build",
        fingerprint = "google/husky/husky:16/CP1A.260505.005/15081906:user/release-keys",
        time = 1774392233000L
    )

    val ALL: List<DevicePreset> = listOf(
        defaultPreset,
        // The previous default. Kept in the list so a config that selected it
        // still resolves to a label instead of reading as "Custom", and so the
        // older release stays one tap away.
        DevicePreset(
            id = "pixel_8_pro_ap2a_240805_005",
            label = "Google Pixel 8 Pro (AP2A.240805.005)",
            brand = "google",
            manufacturer = "Google",
            model = "Pixel 8 Pro",
            device = "husky",
            product = "husky",
            board = "husky",
            hardware = "husky",
            display = "husky-user 14 AP2A.240805.005 12025142 release-keys",
            host = "android-build",
            buildId = "AP2A.240805.005",
            tags = "release-keys",
            type = "user",
            user = "android-build",
            fingerprint = "google/husky/husky:14/AP2A.240805.005/12025142:user/release-keys",
            time = 1724191800000L
        ),
        DevicePreset(
            id = "pixel_8_ap2a_240805_005",
            label = "Google Pixel 8 (AP2A.240805.005)",
            brand = "google",
            manufacturer = "Google",
            model = "Pixel 8",
            device = "shiba",
            product = "shiba",
            board = "shiba",
            hardware = "shiba",
            display = "shiba-user 14 AP2A.240805.005 12025142 release-keys",
            host = "android-build",
            buildId = "AP2A.240805.005",
            tags = "release-keys",
            type = "user",
            user = "android-build",
            fingerprint = "google/shiba/shiba:14/AP2A.240805.005/12025142:user/release-keys",
            time = 1724191800000L
        ),
        DevicePreset(
            id = "pixel_8a_ap2a_240805_005_a1",
            label = "Google Pixel 8a (AP2A.240805.005.A1)",
            brand = "google",
            manufacturer = "Google",
            model = "Pixel 8a",
            device = "akita",
            product = "akita",
            board = "akita",
            hardware = "akita",
            display = "akita-user 14 AP2A.240805.005.A1 12030693 release-keys",
            host = "android-build",
            buildId = "AP2A.240805.005.A1",
            tags = "release-keys",
            type = "user",
            user = "android-build",
            fingerprint = "google/akita/akita:14/AP2A.240805.005.A1/12030693:user/release-keys",
            time = 1724191800000L
        ),
        DevicePreset(
            id = "pixel_7_pro_ap2a_240805_005",
            label = "Google Pixel 7 Pro (AP2A.240805.005)",
            brand = "google",
            manufacturer = "Google",
            model = "Pixel 7 Pro",
            device = "cheetah",
            product = "cheetah",
            board = "cheetah",
            hardware = "cheetah",
            display = "cheetah-user 14 AP2A.240805.005 12025142 release-keys",
            host = "android-build",
            buildId = "AP2A.240805.005",
            tags = "release-keys",
            type = "user",
            user = "android-build",
            fingerprint = "google/cheetah/cheetah:14/AP2A.240805.005/12025142:user/release-keys",
            time = 1724191800000L
        ),
        DevicePreset(
            id = "pixel_6_pro_ap2a_240805_005_f1",
            label = "Google Pixel 6 Pro (AP2A.240805.005.F1)",
            brand = "google",
            manufacturer = "Google",
            model = "Pixel 6 Pro",
            device = "raven",
            product = "raven",
            board = "raven",
            hardware = "raven",
            display = "raven-user 14 AP2A.240805.005.F1 12043167 release-keys",
            host = "android-build",
            buildId = "AP2A.240805.005.F1",
            tags = "release-keys",
            type = "user",
            user = "android-build",
            fingerprint = "google/raven/raven:14/AP2A.240805.005.F1/12043167:user/release-keys",
            time = 1724191800000L
        ),
        DevicePreset(
            id = "pixel_5_up1a_231105_001_b2",
            label = "Google Pixel 5 (UP1A.231105.001.B2)",
            brand = "google",
            manufacturer = "Google",
            model = "Pixel 5",
            device = "redfin",
            product = "redfin",
            board = "redfin",
            hardware = "redfin",
            display = "redfin-user 14 UP1A.231105.001.B2 11260668 release-keys",
            host = "android-build",
            buildId = "UP1A.231105.001.B2",
            tags = "release-keys",
            type = "user",
            user = "android-build",
            fingerprint = "google/redfin/redfin:14/UP1A.231105.001.B2/11260668:user/release-keys",
            time = 1699459200000L
        ),
        DevicePreset(
            id = "arirang_ap121",
            label = "Arirang AP121",
            brand = "Arirang",
            manufacturer = "May 11 Factory",
            model = "AP121",
            device = "AP121",
            product = "AP121",
            board = "AP121",
            hardware = "mt6589",
            display = "AP121-user 4.2.1 JOP40D release-keys",
            host = "android-build",
            buildId = "JOP40D",
            tags = "release-keys",
            type = "user",
            user = "android-build",
            fingerprint = "Arirang/AP121/AP121:4.2.1/JOP40D/20140827:user/release-keys",
            time = 1409097600000L
        )
    )

    fun defaultPreset(): DevicePreset = defaultPreset
}
