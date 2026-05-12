import java.io.FileOutputStream
import java.net.URL
import java.net.URLClassLoader
import java.sql.Driver
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.util.logging.Logger
import java.util.zip.GZIPInputStream

plugins {
    id("org.fcitx.fcitx5.android.app-convention")
    id("org.fcitx.fcitx5.android.native-app-convention")
    id("org.fcitx.fcitx5.android.build-metadata")
    id("org.fcitx.fcitx5.android.data-descriptor")
    id("org.fcitx.fcitx5.android.fcitx-component")
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "org.fcitx.fcitx5.android"

    defaultConfig {
        applicationId = "org.fcitx.fcitx5.android"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        @Suppress("UnstableApiUsage")
        externalNativeBuild {
            cmake {
                targets(
                    // jni
                    "native-lib",
                    // copy fcitx5 built-in addon libraries
                    "copy-fcitx5-modules",
                    // android specific modules
                    "androidfrontend",
                    "androidkeyboard",
                    "androidnotification"
                )
            }
        }
    }

    buildFeatures {
        viewBinding = true
        resValues = true
    }

    buildTypes {
        release {
            resValue("mipmap", "app_icon", "@mipmap/ic_launcher")
            resValue("mipmap", "app_icon_round", "@mipmap/ic_launcher_round")
            resValue("string", "app_name", "@string/app_name_release")
            proguardFile("proguard-rules.pro")
        }
        debug {
            resValue("mipmap", "app_icon", "@mipmap/ic_launcher_debug")
            resValue("mipmap", "app_icon_round", "@mipmap/ic_launcher_round_debug")
            resValue("string", "app_name", "@string/app_name_debug")
        }
    }

    androidResources {
        @Suppress("UnstableApiUsage")
        generateLocaleConfig = true
    }

    // Build-time generated CE dictionary SQLite asset.
    sourceSets.named("main") {
        assets.directories.add(layout.buildDirectory.dir("generated/assets/cedict").get().asFile.absolutePath)
    }
}

/**
 * Offline CE dictionary build pipeline:
 * - downloads CC-CEDICT (MDBG mirror) as gzip
 * - converts it into a small SQLite DB shipped as an APK asset
 */
class DriverShim(private val driver: Driver) : Driver by driver {
    override fun getParentLogger() = runCatching { driver.parentLogger }.getOrNull()
        ?: Logger.getLogger("global")
}

val ceDictTools by configurations.creating

dependencies {
    // JDBC driver used by the Gradle task to generate the SQLite asset.
    ceDictTools(libs.sqlite.jdbc)
}

val ceDictWorkDir = layout.buildDirectory.dir("generated/cedict")
val ceDictAssetsDir = layout.buildDirectory.dir("generated/assets/cedict/cedict")
val ceDictGz = ceDictWorkDir.map { it.file("cedict.txt.gz").asFile }
val ceDictDb = ceDictAssetsDir.map { it.file("cedict.sqlite").asFile }
val ceDictMeta = ceDictAssetsDir.map { it.file("meta.properties").asFile }
val ceDictSrcUrl = "https://www.mdbg.net/chinese/export/cedict/cedict_1_0_ts_utf-8_mdbg.txt.gz"

val downloadCedict = tasks.register("downloadCedict") {
    description = "Download CC-CEDICT gzip (for offline CE gloss)"
    outputs.file(ceDictGz)
    doLast {
        val out = ceDictGz.get()
        out.parentFile.mkdirs()
        URL(ceDictSrcUrl).openStream().use { input ->
            FileOutputStream(out).use { output ->
                input.copyTo(output)
            }
        }
    }
}

val generateCeDictSqlite = tasks.register("generateCeDictSqlite") {
    description = "Generate SQLite asset for offline CE gloss"
    dependsOn(downloadCedict)
    inputs.file(ceDictGz)
    outputs.files(ceDictDb, ceDictMeta)
    doLast {
        val dbFile = ceDictDb.get()
        val metaFile = ceDictMeta.get()
        dbFile.parentFile.mkdirs()

        // Load sqlite-jdbc into an isolated classloader.
        val jars = ceDictTools.resolve().map { it.toURI().toURL() }.toTypedArray()
        val cl = URLClassLoader(jars, javaClass.classLoader)
        val jdbcDriver = (cl.loadClass("org.sqlite.JDBC").getDeclaredConstructor().newInstance() as Driver)
        DriverManager.registerDriver(DriverShim(jdbcDriver))

        // Rebuild deterministically.
        if (dbFile.exists()) dbFile.delete()

        val conn = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath.replace('\\', '/')}")
        conn.autoCommit = false
        conn.createStatement().use { st ->
            st.execute(
                """
                PRAGMA journal_mode=OFF;
                PRAGMA synchronous=OFF;
                PRAGMA temp_store=MEMORY;
                PRAGMA locking_mode=EXCLUSIVE;
                """.trimIndent()
            )
            st.execute(
                """
                CREATE TABLE entries(
                  simp TEXT NOT NULL,
                  trad TEXT NOT NULL,
                  pinyin TEXT NOT NULL,
                  english TEXT NOT NULL
                );
                """.trimIndent()
            )
        }

        val insert: PreparedStatement =
            conn.prepareStatement("INSERT INTO entries(simp, trad, pinyin, english) VALUES(?,?,?,?)")

        var count = 0
        GZIPInputStream(ceDictGz.get().inputStream()).bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { line ->
                if (line.isBlank() || line.startsWith("#")) return@forEach
                // Format: trad simp [pin yin] /def1/def2/.../
                val firstSpace = line.indexOf(' ')
                if (firstSpace <= 0) return@forEach
                val secondSpace = line.indexOf(' ', startIndex = firstSpace + 1)
                if (secondSpace <= firstSpace) return@forEach
                val lb = line.indexOf('[', startIndex = secondSpace + 1)
                val rb = line.indexOf(']', startIndex = lb + 1)
                if (lb < 0 || rb < 0 || rb <= lb) return@forEach
                val firstSlash = line.indexOf('/', startIndex = rb + 1)
                if (firstSlash < 0) return@forEach
                val trad = line.substring(0, firstSpace)
                val simp = line.substring(firstSpace + 1, secondSpace)
                val pinyin = line.substring(lb + 1, rb)
                val englishRaw = line.substring(firstSlash).trim()
                val english = englishRaw.trim('/').replace('/', ';').trim()
                if (simp.isEmpty() || trad.isEmpty() || english.isEmpty()) return@forEach
                insert.setString(1, simp)
                insert.setString(2, trad)
                insert.setString(3, pinyin)
                insert.setString(4, english)
                insert.addBatch()
                count++
                if (count % 5000 == 0) {
                    insert.executeBatch()
                }
            }
        }
        insert.executeBatch()
        insert.close()

        conn.createStatement().use { st ->
            st.execute("CREATE INDEX idx_entries_simp ON entries(simp);")
            st.execute("CREATE INDEX idx_entries_trad ON entries(trad);")
        }
        conn.commit()
        conn.close()

        metaFile.writeText(
            """
            sourceUrl=$ceDictSrcUrl
            entryCount=$count
            """.trimIndent()
        )
    }
}

tasks.matching { it.name.endsWith("Assets") && it.name.startsWith("merge") }.configureEach {
    dependsOn(generateCeDictSqlite)
}

fcitxComponent {
    includeLibs = listOf(
        "fcitx5",
        "fcitx5-lua",
        "libime",
        "fcitx5-chinese-addons"
    )
    // exclude (delete immediately after install) tables that nobody would use
    excludeFiles = listOf("cangjie", "erbi", "qxm", "wanfeng").map {
        "usr/share/fcitx5/inputmethod/$it.conf"
    }
    installPrebuiltAssets = true
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    ksp(project(":codegen"))
    implementation(project(":lib:fcitx5"))
    implementation(project(":lib:fcitx5-lua"))
    implementation(project(":lib:libime"))
    implementation(project(":lib:fcitx5-chinese-addons"))
    implementation(project(":lib:common"))
    implementation(libs.kotlinx.coroutines)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.autofill)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.coordinatorlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.livedata)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.common)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.navigation.fragment)
    implementation(libs.androidx.navigation.ui)
    implementation(libs.androidx.paging)
    implementation(libs.androidx.preference)
    implementation(libs.androidx.recyclerview)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.paging)
    implementation(libs.androidx.startup)
    implementation(libs.androidx.viewpager2)
    implementation(libs.material)
    implementation(libs.arrow.core)
    implementation(libs.arrow.functions)
    implementation(libs.imagecropper)
    implementation(libs.flexbox)
    implementation(libs.dependency)
    implementation(libs.timber)
    implementation(libs.splitties.bitflags)
    implementation(libs.splitties.dimensions)
    implementation(libs.splitties.resources)
    implementation(libs.splitties.views.dsl)
    implementation(libs.splitties.views.dsl.appcompat)
    implementation(libs.splitties.views.dsl.constraintlayout)
    implementation(libs.splitties.views.dsl.coordinatorlayout)
    implementation(libs.splitties.views.dsl.recyclerview)
    implementation(libs.splitties.views.recyclerview)
    implementation(libs.aboutlibraries.core)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.lifecycle.testing)
    androidTestImplementation(libs.junit)
}

configurations {
    all {
        // remove Baseline Profile Installer or whatever it is...
        exclude(group = "androidx.profileinstaller", module = "profileinstaller")
        // remove unwanted splitties libraries...
        exclude(group = "com.louiscad.splitties", module = "splitties-appctx")
        exclude(group = "com.louiscad.splitties", module = "splitties-systemservices")
    }
}
