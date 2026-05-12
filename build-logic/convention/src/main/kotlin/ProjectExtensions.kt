/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2024-2026 Fcitx5 for Android Contributors
 */

import com.android.build.api.dsl.ApkSigningConfig
import org.gradle.accessors.dm.LibrariesForLibs
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.kotlin.dsl.the
import java.io.File
import java.util.Properties
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

fun Project.runCmd(cmd: String, defaultValue: String = ""): String {
    val output = providers.exec {
        commandLine = cmd.split(" ")
    }
    return if (output.result.get().exitValue == 0) {
        output.standardOutput.asText.get().trim()
    } else {
        defaultValue
    }
}

val Project.libs get() = the<LibrariesForLibs>()

val Project.assetsDir: File
    get() = file("src/main/assets").also { it.mkdirs() }

val Project.cleanTask: Task
    get() = tasks.getByName("clean")

val Project.cmakeVersion
    get() = ep("CMAKE_VERSION", "cmakeVersion") { Versions.defaultCMake }

val Project.ndkVersion
    get() = ep("NDK_VERSION", "ndkVersion") { Versions.defaultNDK }

val Project.buildToolsVersion
    get() = ep("BUILD_TOOLS_VERSION", "buildTools") { Versions.defaultBuildTools }

val Project.buildVersionName
    get() = ep("BUILD_VERSION_NAME", "buildVersionName") {
        runCmd("git describe --tags --long --always", Versions.baseVersionName)
    }

val Project.buildCommitHash
    get() = ep("BUILD_COMMIT_HASH", "buildCommitHash") {
        runCmd("git rev-parse HEAD", "N/A")
    }

val Project.buildTimestamp
    get() = ep("BUILD_TIMESTAMP", "buildTimestamp") {
        System.currentTimeMillis().toString()
    }

val Project.buildAbiOverride: String?
    get() = epn("BUILD_ABI", "buildABI")

/**
 * Directory containing ECMConfig.cmake for `-DECM_DIR` (optional).
 * Precedence: [ECM_DIR] / Gradle `ecmDir` / `ecm.dir` in local.properties, then an optional
 * checked-in tree at `lib/fcitx5/vendor/ecm/share/ECM/cmake` if `ECMConfig.cmake` is present.
 */
val Project.ecmCmakeDir: String?
    get() {
        rootProject.epn("ECM_DIR", "ecmDir")?.let { return it }
        rootProject.localProperty("ecm.dir")?.let { return it }
        val bundled = rootProject.projectDir.resolve("lib/fcitx5/vendor/ecm/share/ECM/cmake")
        return if (bundled.resolve("ECMConfig.cmake").isFile) {
            bundled.absolutePath.replace('\\', '/')
        } else {
            null
        }
    }

/**
 * CMake hints for Windows `find_package(Gettext)`.
 *
 * [CMAKE_PROGRAM_PATH] must include `lib/fcitx5/vendor/gettext/bin` even before it exists at Gradle
 * configuration time: `:lib:fcitx5:prepareBundledGettext` runs before `configureCMake` and populates it.
 * Optional MSYS2 / `gettext.bin` dirs are appended when already present.
 */
fun Project.gettextCmakeHints(): List<String> {
    if (!System.getProperty("os.name").lowercase().contains("windows")) {
        return emptyList()
    }
    val sep = ";"
    val parts = LinkedHashSet<String>()
    parts.add(rootProject.projectDir.resolve("lib/fcitx5/vendor/gettext/bin").absolutePath.replace('\\', '/'))
    rootProject.localProperty("gettext.bin")?.trim()?.let { parts.add(File(it).absolutePath.replace('\\', '/')) }
    for (d in listOf(
            File("C:/msys64/ucrt64/bin"),
            File("C:/msys64/mingw64/bin"),
            File("D:/msys64/ucrt64/bin"),
        )) {
        if (d.resolve("msgfmt.exe").isFile) {
            parts.add(d.absolutePath.replace('\\', '/'))
        }
    }
    return listOf("-DCMAKE_PROGRAM_PATH=${parts.joinToString(sep)}")
}

fun Project.localProperty(name: String): String? {
    val f = rootProject.file("local.properties")
    if (!f.isFile) return null
    return runCatching {
        Properties().apply { f.inputStream().use { load(it) } }.getProperty(name)?.trim()
    }.getOrNull()?.takeIf { it.isNotEmpty() }
}

val Project.signKeyBase64: String?
    get() = epn("SIGN_KEY_BASE64", "signKeyBase64")

val Project.signKeyFile: String?
    get() = epn("SIGN_KEY_FILE", "signKeyFile")

private var signKeyTempFile: File? = null

val Project.signKey: File?
    get() {
        signKeyFile?.let {
            val file = File(it)
            if (file.exists()) return file
        }
        @OptIn(ExperimentalEncodingApi::class)
        signKeyBase64?.let {
            if (signKeyTempFile?.exists() == true) {
                return signKeyTempFile
            }
            val buildDir = layout.buildDirectory.asFile.get()
            buildDir.mkdirs()
            val file = File.createTempFile("sign-", ".ks", buildDir)
            try {
                file.writeBytes(Base64.decode(it))
                file.deleteOnExit()
                signKeyTempFile = file
                return file
            } catch (e: Exception) {
                println(e.localizedMessage ?: e.stackTraceToString())
                file.delete()
            }
        }
        return null
    }

val Project.signKeyPwd: String?
    get() = epn("SIGN_KEY_PWD", "signKeyPwd")

val Project.signKeyAlias: String?
    get() = epn("SIGN_KEY_ALIAS", "signKeyAlias")

fun NamedDomainObjectContainer<out ApkSigningConfig>.fromProjectEnv(project: Project): ApkSigningConfig? {
    val keyFile = project.signKey ?: return null
    val name = "release"
    return findByName(name) ?: create(name) {
        storeFile = keyFile
        storePassword = project.signKeyPwd
        keyAlias = project.signKeyAlias
        keyPassword = project.signKeyPwd
    }
}
