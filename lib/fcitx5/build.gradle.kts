plugins {
    id("org.fcitx.fcitx5.android.lib-convention")
    id("org.fcitx.fcitx5.android.native-lib-convention")
    id("org.fcitx.fcitx5.android.fcitx-headers")
}

import java.io.File
import java.util.Properties

/** Run a host process (Gradle Kotlin DSL here does not expose [Project.exec] on the script classpath). */
fun runHostProcess(workingDir: File?, vararg command: String) {
    val pb = ProcessBuilder(*command)
    if (workingDir != null) {
        pb.directory(workingDir)
    }
    pb.redirectErrorStream(true)
    val proc = pb.start()
    val combined = proc.inputStream.bufferedReader().readText()
    val code = proc.waitFor()
    check(code == 0) {
        "Command '${command.joinToString(" ")}' failed with exit $code:\n$combined"
    }
}

val bundledEcmGithubTar = "https://github.com/KDE/extra-cmake-modules/archive/refs/tags/v5.115.0.tar.gz"
val bundledEcmPatchVersion = "5.115.0"

val bundledEcmMarker: File
    get() = file("vendor/ecm/share/ECM/cmake/ECMConfig.cmake")

val bundledGettextMarker: File
    get() = file("vendor/gettext/bin/msgfmt.exe")

val bundledGettextItsMetainfoMarker: File
    get() = file("vendor/gettext/share/gettext/its/metainfo.its")

/** Prebuilt gettext (msgfmt/msgmerge) for Windows CMake; see https://github.com/mlocati/gettext-iconv-windows */
val bundledGettextZip =
    "https://github.com/mlocati/gettext-iconv-windows/releases/download/v1.0-v1.19/gettext1.0-iconv1.19-shared-64.zip"

/** GNU gettext ITS rules (not shipped in the mlocati bin zip); required for `msgfmt --xml` (e.g. metainfo). */
val bundledGettextMetainfoIts =
    "https://raw.githubusercontent.com/autotools-mirror/gettext/v0.22.5/gettext-tools/its/metainfo.its"
val bundledGettextMetainfoLoc =
    "https://raw.githubusercontent.com/autotools-mirror/gettext/v0.22.5/gettext-tools/its/metainfo.loc"

/**
 * On Windows, download KDE extra-cmake-modules and install into [vendor/ecm] using the Android SDK host CMake,
 * so MSYS2 ECM is optional. Other hosts should use the system package manager (README).
 */
tasks.register("prepareBundledEcm") {
    val marker = bundledEcmMarker
    outputs.file(marker)
    onlyIf {
        System.getProperty("os.name").lowercase().contains("windows") && !marker.isFile
    }
    doLast {
        val props = Properties()
        val lp = rootProject.file("local.properties")
        check(lp.isFile) { "local.properties not found (need sdk.dir)" }
        lp.reader().use { props.load(it) }
        val sdk = File(props.getProperty("sdk.dir") ?: error("sdk.dir missing in local.properties"))
        val cmakeExe = sdk.resolve("cmake/$cmakeVersion/bin/cmake.exe")
        val ninjaExe = sdk.resolve("cmake/$cmakeVersion/bin/ninja.exe")
        check(cmakeExe.isFile) {
            "Host CMake not found at $cmakeExe (install CMake ${cmakeVersion} via Android SDK Manager)"
        }
        check(ninjaExe.isFile) {
            "ninja not found at $ninjaExe (reinstall CMake ${cmakeVersion} from Android SDK Manager)"
        }
        val work = layout.buildDirectory.dir("bundled-ecm").get().asFile
        val srcDir = work.resolve("extra-cmake-modules-$bundledEcmPatchVersion")
        val vendorRoot = file("vendor/ecm")
        work.mkdirs()
        if (!srcDir.resolve("CMakeLists.txt").isFile) {
            val archive = work.resolve("extra-cmake-modules-$bundledEcmPatchVersion.tar.gz")
            // Prefer curl (Schannel) when the JVM hits PKIX with KDE/GitHub HTTPS.
            runHostProcess(null, "curl", "-fsSL", "-o", archive.absolutePath, bundledEcmGithubTar)
            runHostProcess(null, "tar", "-xzf", archive.absolutePath, "-C", work.absolutePath)
        }
        check(srcDir.resolve("CMakeLists.txt").isFile) {
            "Extracted extra-cmake-modules missing at $srcDir"
        }
        vendorRoot.deleteRecursively()
        srcDir.resolve("build").deleteRecursively()
        runHostProcess(
            srcDir,
            cmakeExe.absolutePath,
            "-G",
            "Ninja",
            "-S",
            ".",
            "-B",
            "build",
            "-DCMAKE_MAKE_PROGRAM=${ninjaExe.absolutePath.replace('\\', '/')}",
            "-DCMAKE_INSTALL_PREFIX=${vendorRoot.absolutePath.replace('\\', '/')}",
            "-DCMAKE_BUILD_TYPE=Release",
            "-DBUILD_TESTING=OFF",
        )
        runHostProcess(srcDir, cmakeExe.absolutePath, "--install", "build")
        check(marker.isFile) { "ECM install did not produce $marker" }
    }
}

/**
 * On Windows, unpack portable gettext so `find_package(Gettext)` can find msgfmt/msgmerge without MSYS2.
 */
tasks.register("prepareBundledGettext") {
    val marker = bundledGettextMarker
    val itsMarker = bundledGettextItsMetainfoMarker
    outputs.files(marker, itsMarker)
    onlyIf {
        val win = System.getProperty("os.name").lowercase().contains("windows")
        win && (!marker.isFile || !itsMarker.isFile)
    }
    doLast {
        if (!marker.isFile) {
            val work = layout.buildDirectory.dir("bundled-gettext").get().asFile
            val archive = work.resolve("gettext-shared-64.zip")
            val stage = work.resolve("unpack")
            work.mkdirs()
            stage.deleteRecursively()
            stage.mkdirs()
            runHostProcess(null, "curl", "-fsSL", "-o", archive.absolutePath, bundledGettextZip)
            runHostProcess(null, "tar", "-xf", archive.absolutePath, "-C", stage.absolutePath)
            val msgfmt = stage.walkTopDown().maxDepth(8).find { it.isFile && it.name.equals("msgfmt.exe", ignoreCase = true) }
                ?: error("msgfmt.exe not found after extracting gettext bundle")
            val binDir = msgfmt.parentFile ?: error("invalid msgfmt path")
            val msgmerge = binDir.resolve("msgmerge.exe")
            check(msgmerge.isFile) { "msgmerge.exe missing in $binDir (gettext bundle layout changed?)" }
            val vendorBin = file("vendor/gettext/bin")
            vendorBin.deleteRecursively()
            binDir.copyRecursively(vendorBin, overwrite = true)
            check(marker.isFile) { "gettext unpack did not produce $marker" }
        }
        if (!itsMarker.isFile) {
            val itsDir = file("vendor/gettext/share/gettext/its")
            itsDir.mkdirs()
            runHostProcess(
                null,
                "curl",
                "-fsSL",
                "-o",
                itsDir.resolve("metainfo.its").absolutePath,
                bundledGettextMetainfoIts,
            )
            runHostProcess(
                null,
                "curl",
                "-fsSL",
                "-o",
                itsDir.resolve("metainfo.loc").absolutePath,
                bundledGettextMetainfoLoc,
            )
            check(itsMarker.isFile) { "Failed to download gettext ITS rules into $itsDir" }
        }
    }
}

if (System.getProperty("os.name").lowercase().contains("windows")) {
    afterEvaluate {
        tasks.matching { it.name.startsWith("configureCMake") }.configureEach {
            dependsOn(tasks.named("prepareBundledEcm"))
            dependsOn(tasks.named("prepareBundledGettext"))
        }
    }
}

fcitxHeaders {
    installDevelComponent = true
}

android {
    namespace = "org.fcitx.fcitx5.android.lib.fcitx5"

    defaultConfig {
        @Suppress("UnstableApiUsage")
        externalNativeBuild {
            cmake {
                targets(
                    // dummy "cmake" target
                    "cmake",
                    "devel",
                    // fcitx5
                    "Fcitx5Core",
                    "Fcitx5Config",
                    "Fcitx5Utils",
                    // fcitx5 modules
                    "clipboard",
                    "imselector",
                    "notifications",
                    "quickphrase",
                    "spell",
                    "unicode"
                )
            }
        }
    }

    prefab {
        create("cmake") {
            headerOnly = true
            headers = "src/main/cpp/cmake"
        }
        create("devel") {
            headerOnly = true
            headers = "build/devel/usr/lib/cmake"
        }
        val headersPrefix = "build/headers/usr/include/Fcitx5"
        create("Fcitx5Core") {
            libraryName = "libFcitx5Core"
            headers = "$headersPrefix/Core"
        }
        create("Fcitx5Config") {
            libraryName = "libFcitx5Config"
            headers = "$headersPrefix/Config"
        }
        create("Fcitx5Utils") {
            libraryName = "libFcitx5Utils"
            headers = "$headersPrefix/Utils"
        }
        val moduleHeadersPrefix = "$headersPrefix/Module/fcitx-module"
        create("clipboard") {
            libraryName = "libclipboard"
            headers = "$moduleHeadersPrefix/clipboard"
        }
        create("imselector") {
            libraryName = "libimselector"
            // module imselector has no public headers
        }
        create("notifications") {
            // module notifications is not built since dbus is disabled
            headerOnly = true
            headers = "$moduleHeadersPrefix/notifications"
        }
        create("quickphrase") {
            libraryName = "libquickphrase"
            headers = "$moduleHeadersPrefix/quickphrase"
        }
        create("spell") {
            libraryName = "libspell"
            headers = "$moduleHeadersPrefix/spell"
        }
        create("unicode") {
            libraryName = "libunicode"
            headers = "$moduleHeadersPrefix/unicode"
        }
    }
}
