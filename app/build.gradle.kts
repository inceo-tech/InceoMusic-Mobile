import java.security.MessageDigest
import java.security.SecureRandom
import java.time.LocalDateTime
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    // Records and compares the screenshot tests' pictures.
    alias(libs.plugins.roborazzi)
}

// The phone app's own version, apart from the desktop app's.
val appVersion = "0.0.3"

// Keep the default release small, but allow a separate APK for 32-bit ARM phones.
val releaseAbi = providers.gradleProperty("aeriAbi").orElse("arm64-v8a").get()
require(releaseAbi in setOf("arm64-v8a", "armeabi-v7a")) {
    "aeriAbi must be arm64-v8a or armeabi-v7a"
}

// 0.4.1 is 401, 1.12.3 is 11203: each part below 100, and a later version always counts higher.
val appVersionCode: Int = appVersion.substringBefore('-').split('.').map { it.toInt() }
    .let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }

// A real release key, when keystore.properties (never committed) says where it is. See README.md.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// `text` XORed with random bytes made for this build, and those bytes, both in hex. That only keeps
// it from being a plain string in the APK: both halves are in there, so whoever takes the app
// apart can put them together. It is no real secrecy.
fun masked(text: String): Pair<String, String> {
    val plain = text.toByteArray()
    val pad = ByteArray(plain.size).also { SecureRandom().nextBytes(it) }
    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    return hex(ByteArray(plain.size) { (plain[it].toInt() xor pad[it].toInt()).toByte() }) to hex(pad)
}

// The Last.fm API key and secret, from YTM_LASTFM_API_KEY and YTM_LASTFM_API_SECRET (the same
// variables the desktop build reads), masked. A build without them has Last.fm off.
val lastFm: Pair<String, String> = run {
    val key = providers.environmentVariable("YTM_LASTFM_API_KEY").orNull?.trim().orEmpty()
    val secret = providers.environmentVariable("YTM_LASTFM_API_SECRET").orNull?.trim().orEmpty()
    masked(if (key.isEmpty() || secret.isEmpty()) "" else "$key\n$secret")
}

// The access key for the lyrics proxy, from LYRICS_PROXY_KEY (the same variable the desktop build
// reads), masked. A build without one sends no key.
val lyricsKey: Pair<String, String> = run {
    val key = providers.environmentVariable("LYRICS_PROXY_KEY").orNull?.trim().orEmpty()
    // The form the proxy takes: a release with any other key would have it refused. The value stays
    // out of the message, which ends up in the build's log.
    check(key.isEmpty() || Regex("[A-Za-z0-9_-]{32,128}").matches(key)) {
        "LYRICS_PROXY_KEY isn't a key: it takes 32 to 128 letters, digits, - and _"
    }
    masked(key)
}

// Only the release workflow sets this (see the signing below): it made this build.
val releaseWorkflow = !System.getenv("REQUIRE_RELEASE_KEY").isNullOrEmpty()

// The Discord application id, from DISCORD_APP_ID. A build without one has Discord off.
val discordAppId: Long = run {
    val id = providers.environmentVariable("DISCORD_APP_ID").orNull?.trim().orEmpty()
    // The value stays out of the message, which ends up in the build's log.
    checkNotNull(if (id.isEmpty()) 0L else id.toLongOrNull()?.takeIf { it > 0 }) {
        "DISCORD_APP_ID isn't an application id: it takes a positive number"
    }
}

/** Puts the license texts of what is in the app into the APK, from the repository's own files. */
abstract class LicenseAssets : DefaultTask() {
    /** Each file's name in the APK's licenses folder, and the file. */
    @get:Input
    abstract val names: ListProperty<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val files: ListProperty<RegularFile>

    /** QuickJS's table header, which opens with the Unicode license. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val unicodeHeader: RegularFileProperty

    @get:OutputDirectory
    abstract val out: DirectoryProperty

    @TaskAction
    fun copy() {
        val dir = out.get().asFile.resolve("licenses")
        dir.deleteRecursively()
        dir.mkdirs()
        names.get().zip(files.get()).forEach { (name, file) -> file.asFile.copyTo(dir.resolve(name)) }
        val header = unicodeHeader.get().asFile.readText().replace("\r\n", "\n")
        val license = header.substringAfter("/*\nUNICODE LICENSE", "").substringBefore("\n*/", "")
        check(license.isNotEmpty()) { "No Unicode license at the top of ${unicodeHeader.get().asFile}" }
        dir.resolve("Unicode-3.0.txt").writeText("UNICODE LICENSE$license\n")
    }
}

androidComponents {
    onVariants { variant ->
        val root = rootProject.layout.projectDirectory
        val task = tasks.register<LicenseAssets>("${variant.name}LicenseAssets") {
            listOf(
                "THIRD_PARTY_NOTICES.md" to "THIRD_PARTY_NOTICES.md",
                "LICENSE" to "LICENSE",
                "licenses/Apache-2.0.txt" to "Apache-2.0.txt",
                "licenses/OFL-1.1.txt" to "OFL-1.1.txt",
                "solver/src/main/cpp/quickjs/LICENSE" to "QuickJS.txt",
            ).forEach { (path, name) ->
                names.add(name)
                files.add(root.file(path))
            }
            unicodeHeader.set(root.file("solver/src/main/cpp/quickjs/libunicode-table.h"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(task, LicenseAssets::out)
    }
}

android {
    namespace = "io.github.grapedjuice.ytmrs"
    // The NDK the :solver module builds with: also strips its library when the APK is packed.
    ndkVersion = "27.3.13750724"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.manishkhator.inceomusic"
        minSdk = 26
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion
        buildConfigField("String", "LASTFM_MASKED", "\"${lastFm.first}\"")
        buildConfigField("String", "LASTFM_PAD", "\"${lastFm.second}\"")
        buildConfigField("String", "LYRICS_KEY_MASKED", "\"${lyricsKey.first}\"")
        buildConfigField("String", "LYRICS_KEY_PAD", "\"${lyricsKey.second}\"")
        buildConfigField("boolean", "RELEASE_WORKFLOW", "$releaseWorkflow")
        buildConfigField("long", "DISCORD_APP_ID", "${discordAppId}L")
        manifestPlaceholders["discordScheme"] = "discord-$discordAppId"
    }

    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // The release key from keystore.properties when there is one; otherwise the debug
            // key, so the build still installs for testing (not for publishing). The release
            // workflow sets REQUIRE_RELEASE_KEY, which turns that fallback into an error.
            signingConfig = signingConfigs.findByName("release") ?: run {
                check(!releaseWorkflow) {
                    "REQUIRE_RELEASE_KEY is set but keystore.properties has no storeFile: not signing with the debug key."
                }
                signingConfigs.getByName("debug")
            }
            // One ABI per release APK keeps downloads small on both 32-bit and 64-bit phones.
            ndk { abiFilters += releaseAbi }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // The app's text is English only: leave out the libraries' strings in other languages.
    androidResources {
        localeFilters += "en"
    }

    testOptions {
        unitTests {
            // The screen tests draw with the app's own strings, fonts and drawables.
            isIncludeAndroidResources = true
            // Robolectric reaches into these on Java 17 and later.
            all {
                it.jvmArgs(
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.net=ALL-UNNAMED",
                    "--add-opens=java.base/java.security=ALL-UNNAMED",
                    "--add-opens=java.base/java.text=ALL-UNNAMED",
                    "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                )
            }
        }
    }

    packaging {
        // Native libraries go in compressed (QuickJS: about 780 KB, 380 KB packed) and are
        // unpacked at install, which costs the APK less than storing them page-aligned.
        jniLibs.useLegacyPackaging = true
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // Only used by a debugger attached to coroutines, and by Kotlin reflection, which the app does not use.
        resources.excludes += "DebugProbesKt.bin"
        resources.excludes += "kotlin/**.kotlin_builtins"
    }
}

dependencies {
    implementation(project(":player"))
    implementation(project(":innertube"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.material.color.utilities)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    // Draws what is behind a bar, blurred and bent at the rim: the Liquid Glass look.
    implementation(libs.backdrop)

    testImplementation(libs.junit)
    // Screen tests without a phone: Robolectric runs them, Roborazzi takes the pictures.
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    // The empty activity the tests draw in: debug builds only.
    debugImplementation(libs.compose.ui.test.manifest)
}

tasks.register("packageDiscordComponent") {
    group = "build"
    description = "Builds the downloadable Discord Rich Presence component zips from DISCORD_SDK_DIR."
    val sdkDirectoryProvider = androidComponents.sdkComponents.sdkDirectory
    val ndkVersionValue = android.ndkVersion
    val compileSdkValue = android.compileSdk ?: 37
    doLast {
        val sdkDirPath = System.getenv("DISCORD_SDK_DIR")?.trim()?.takeIf { it.isNotEmpty() }
            ?: error("Set DISCORD_SDK_DIR to the unzipped Discord Social SDK directory")
        val sdkDir = file(sdkDirPath)
        val aar = sdkDir.resolve("lib/release/discord_partner_sdk.aar")
        check(aar.isFile) { "Missing $aar" }
        val androidSdk = sdkDirectoryProvider.get().asFile
        val ndkDir = androidSdk.resolve("ndk/$ndkVersionValue")
        val toolchain = ndkDir.resolve("build/cmake/android.toolchain.cmake")
        val isWin = System.getProperty("os.name").lowercase().contains("win")
        val cmakeName = if (isWin) "bin/cmake.exe" else "bin/cmake"
        val d8Name = if (isWin) "d8.bat" else "d8"
        val javacBin = if (isWin) "javac.exe" else "javac"
        // Version folders, newest first: by their numbers, a preview below its release.
        fun newestFirst(dir: File): List<File> {
            fun numbers(s: String) = Regex("\\d+").findAll(s).map { it.value.toInt() }.toList()
            val order = Comparator<File> { a, b ->
                val x = numbers(a.name.substringBefore('-'))
                val y = numbers(b.name.substringBefore('-'))
                (0 until maxOf(x.size, y.size))
                    .map { x.getOrElse(it) { 0 }.compareTo(y.getOrElse(it) { 0 }) }
                    .firstOrNull { it != 0 }
                    ?: compareValuesBy(a, b, { '-' !in it.name }, { numbers(it.name.substringAfter('-', "")).lastOrNull() ?: 0 })
            }
            return dir.listFiles()?.filter { it.isDirectory }?.sortedWith(order.reversed()).orEmpty()
        }
        val sdkCmake = newestFirst(androidSdk.resolve("cmake")).map { it.resolve(cmakeName) }.firstOrNull { it.canExecute() }
        val cmakeCmd = sdkCmake?.absolutePath ?: (if (isWin) "cmake.exe" else "cmake").also { cmd ->
            val found = runCatching {
                ProcessBuilder(cmd, "--version").redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0
            }.getOrDefault(false)
            check(found) { "No cmake in $androidSdk/cmake or on PATH: install it with sdkmanager \"cmake;3.22.1\"" }
        }
        // The SDK's cmake comes with ninja beside it. On Windows no other generator builds for Android here.
        val ninja = sdkCmake?.resolveSibling(if (isWin) "ninja.exe" else "ninja")?.takeIf { it.isFile }
        val generator = when {
            ninja != null -> listOf("-G", "Ninja", "-DCMAKE_MAKE_PROGRAM=${ninja.invariantSeparatorsPath}")
            isWin -> listOf("-G", "Ninja")
            else -> emptyList()
        }
        val javacCmd = File(System.getProperty("java.home"), "bin/$javacBin").takeIf { it.isFile }?.absolutePath ?: javacBin
        val stripBin = ndkDir.resolve("toolchains/llvm/prebuilt").listFiles()
            ?.firstOrNull { it.isDirectory }
            ?.resolve("bin")
            ?.let { bin -> bin.resolve("llvm-strip").takeIf { it.exists() } ?: bin.resolve("llvm-strip.exe").takeIf { it.exists() } }
            ?: error("llvm-strip not found in $ndkDir: unstripped libraries would carry local paths")
        val d8 = newestFirst(androidSdk.resolve("build-tools")).firstOrNull()?.resolve(d8Name)?.takeIf { it.canExecute() }
            ?: error("$d8Name not found in $androidSdk/build-tools")
        // One fixed entry time, so the same inputs make the same zip. Not 1 January 1980, which Java
        // writes with an extra timestamp that depends on the time zone.
        val zipTime = LocalDateTime.of(1980, 2, 1, 0, 0)
        val androidJar = androidSdk.resolve("platforms/android-$compileSdkValue/android.jar")
            .takeIf { it.isFile }
            ?: androidSdk.resolve("platforms").listFiles()?.filter { it.isDirectory }
                ?.sortedByDescending { it.name }?.firstOrNull()?.resolve("android.jar")
            ?: error("android.jar not found in $androidSdk/platforms")
        val outDir = layout.buildDirectory.dir("outputs/discord").get().asFile
        val workDir = layout.buildDirectory.dir("tmp/discord-component").get().asFile
        workDir.deleteRecursively()
        workDir.mkdirs()
        outDir.mkdirs()

        val jars = mutableListOf<String>()
        ZipFile(aar).use { zip ->
            for (jarName in listOf("libs/discord_partner_sdk.jar", "libs/libwebrtc.jar")) {
                val entry = zip.getEntry(jarName) ?: continue
                val dest = workDir.resolve(jarName.substringAfterLast('/'))
                zip.getInputStream(entry).use { input -> dest.outputStream().use { input.copyTo(it) } }
                jars += dest.absolutePath
            }
        }
        check(jars.isNotEmpty()) { "No SDK jars found in $aar" }
        val bridgeSrcDir = workDir.resolve("bridge-src/com/discord/socialsdk").apply { mkdirs() }
        val bridgeClsDir = workDir.resolve("bridge-cls").apply { mkdirs() }
        bridgeSrcDir.resolve("DiscordJniBridge.java").writeText(
            """
            package com.discord.socialsdk;
            import android.app.Activity;
            public final class DiscordJniBridge {
                static {
                    DiscordSocialSdkInit.getEngineActivity();
                    System.loadLibrary("discord_jni");
                }
                public static void setEngineActivity(Activity activity) {
                    DiscordSocialSdkInit.setEngineActivity(activity);
                }
                public static native boolean nativeInit(long applicationId);
                public static native void nativeUpdateToken(byte[] token);
                public static native boolean nativeIsReady();
                public static native void nativeSetActivity(
                    byte[] title, byte[] artist, byte[] album, byte[] appName,
                    byte[] largeImageUrl, byte[] smallImageUrl, byte[] smallText, byte[] detailsUrl, byte[] stateUrl, byte[] largeUrl,
                    byte[] buttonLabel, byte[] buttonUrl, byte[] button2Label, byte[] button2Url,
                    long startTimestampMs, long endTimestampMs, int statusDisplayType, boolean isPlaying
                );
                public static native void nativeClearActivity();
                public static native int nativeConsumePresenceResult();
                public static native void nativeRunCallbacks();
                public static native void nativeDispose();
            }
            """.trimIndent() + "\n"
        )
        ProcessBuilder(
            javacCmd, "--release", "11",
            "-cp", (listOf(androidJar.absolutePath) + jars).joinToString(File.pathSeparator),
            "-d", bridgeClsDir.absolutePath,
            bridgeSrcDir.resolve("DiscordJniBridge.java").absolutePath,
        ).inheritIO().start().waitFor().also { check(it == 0) { "javac failed ($it)" } }
        val bridgeJar = workDir.resolve("discord_jni_bridge.jar")
        ZipOutputStream(bridgeJar.outputStream()).use { zos ->
            bridgeClsDir.walkTopDown().filter { it.isFile }.sortedBy { it.relativeTo(bridgeClsDir).invariantSeparatorsPath }.forEach { f ->
                val rel = f.relativeTo(bridgeClsDir).invariantSeparatorsPath
                zos.putNextEntry(ZipEntry(rel).apply { setTimeLocal(zipTime) })
                f.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        val dexOut = workDir.resolve("dex")
        dexOut.mkdirs()
        ProcessBuilder(
            listOf(d8.absolutePath, "--release", "--min-api", "26", "--lib", androidJar.absolutePath, "--output", dexOut.absolutePath) + jars + bridgeJar.absolutePath,
        ).inheritIO().start().waitFor().also { check(it == 0) { "d8 failed ($it)" } }
        val dexFile = dexOut.resolve("classes.dex")

        for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")) {
            val buildDir = workDir.resolve("cmake-$abi")
            ProcessBuilder(
                listOf(
                    cmakeCmd,
                    "-S", file("src/main/cpp").absolutePath,
                    "-B", buildDir.absolutePath,
                    "-DCMAKE_TOOLCHAIN_FILE=${toolchain.absolutePath}",
                    "-DANDROID_ABI=$abi",
                    "-DANDROID_PLATFORM=android-26",
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DDISCORD_SDK_DIR=${sdkDir.absolutePath}",
                ) + generator,
            ).inheritIO().start().waitFor().also { check(it == 0) { "cmake configure failed ($it)" } }
            ProcessBuilder(cmakeCmd, "--build", buildDir.absolutePath, "--config", "Release")
                .inheritIO().start().waitFor().also { check(it == 0) { "cmake build failed ($it)" } }
            val jniSo = buildDir.resolve("libdiscord_jni.so")
            val sdkSo = workDir.resolve("libdiscord_partner_sdk-$abi.so")
            ZipFile(aar).use { zip ->
                val entry = zip.getEntry("jni/$abi/libdiscord_partner_sdk.so")
                    ?: error("jni/$abi/libdiscord_partner_sdk.so not found in $aar")
                zip.getInputStream(entry).use { input -> sdkSo.outputStream().use { input.copyTo(it) } }
            }
            ProcessBuilder(stripBin.absolutePath, "--strip-unneeded", jniSo.absolutePath, sdkSo.absolutePath)
                .inheritIO().start().waitFor().also { check(it == 0) { "llvm-strip failed ($it)" } }
            val zipFile = outDir.resolve("discord-rpc-$abi.zip")
            ZipOutputStream(zipFile.outputStream()).use { zos ->
                listOf(
                    "libdiscord_partner_sdk.so" to sdkSo,
                    "libdiscord_jni.so" to jniSo,
                    "classes.dex" to dexFile,
                ).forEach { (name, f) ->
                    zos.putNextEntry(ZipEntry(name).apply { setTimeLocal(zipTime) })
                    f.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
            val sha = MessageDigest.getInstance("SHA-256")
                .digest(zipFile.readBytes()).joinToString("") { "%02x".format(it) }
            outDir.resolve("discord-rpc-$abi.zip.sha256").writeText("$sha  ${zipFile.name}\n")
        }
    }
}
