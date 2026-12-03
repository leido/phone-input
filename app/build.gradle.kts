// SPDX-License-Identifier: GPL-3.0-or-later
//
// The Rust-core build tasks below follow NectarLink's android/app/build.gradle.kts
// (© Bee / thtbee, GPL-3.0-or-later): cargo-ndk builds nectarlink-ffi for the ABIs
// in `phoneinput.abis`, then UniFFI generates the Kotlin bindings from the built
// library. Both are registered as generated sources so AGP runs them when needed.
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/** The ABIs the Rust core is built for (`phoneinput.abis`): the device and the x86_64 emulator by default. */
val rustAbis: List<String> =
    (findProperty("phoneinput.abis") as String?)?.split(",")?.map(String::trim) ?: listOf("arm64-v8a")

/** The NectarLink checkout that holds the Rust workspace (`core/`, `Cargo.lock`, `third_party/`). */
val nectarlinkDir: java.io.File = rootProject.layout.projectDirectory.dir("nectarlink").asFile

android {
    namespace = "dev.phoneinput"
    compileSdk = 36
    ndkVersion = "30.0.14904198"

    defaultConfig {
        applicationId = "dev.phoneinput"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.2.0"
        // With one ABI the filter selects it; with several, the ABI splits below take over
        // (AGP rejects both at once).
        if (rustAbis.size == 1) ndk { abiFilters += rustAbis }
    }

    // Release signing: the key comes from the environment (PHONEINPUT_KEYSTORE: a .jks file;
    // PHONEINPUT_KEYSTORE_PASSWORD; alias `phoneinput`). Without it — a local build — the debug key is
    // used so the APK can be installed for testing; never publish such a build.
    val keystore = System.getenv("PHONEINPUT_KEYSTORE")?.let(::file)?.takeIf { it.exists() }
    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = keystore
                storePassword = System.getenv("PHONEINPUT_KEYSTORE_PASSWORD")
                keyAlias = "phoneinput"
                keyPassword = System.getenv("PHONEINPUT_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = if (keystore != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // One APK per ABI when more than one is built (CI builds arm64-v8a for phones and x86_64 for
    // the emulator): each carries only its own copy of the Rust core, so the phone download is
    // half the size of an APK holding both.
    splits {
        abi {
            isEnable = rustAbis.size > 1
            reset()
            include(*rustAbis.toTypedArray())
            isUniversalApk = false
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
}

/** Builds the Rust core into `<outputDir>/<abi>/libnectarlink_ffi.so` with cargo-ndk. */
abstract class CargoNdkBuild : DefaultTask() {
    @get:Inject abstract val exec: ExecOperations
    @get:Input abstract val abis: ListProperty<String>
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val crates: DirectoryProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val lockFile: RegularFileProperty
    @get:Input abstract val cargoPath: Property<String>
    @get:Internal abstract val workspace: DirectoryProperty
    @get:Internal abstract val ndk: DirectoryProperty
    /** What cargo-ndk builds, symbol table included: the Kotlin bindings are generated from it. */
    @get:OutputDirectory abstract val unstrippedDir: DirectoryProperty
    /** The same library with the static symbol table removed: what goes into the APK. */
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val unstripped = unstrippedDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        exec.exec {
            workingDir = workspace.get().asFile
            environment("ANDROID_NDK_HOME", ndk.get().asFile.absolutePath)
            // rustup's cargo proxy: the workspace pins its toolchain in rust-toolchain.toml.
            environment("PATH", "${File(cargoPath.get()).parent}${File.pathSeparator}${System.getenv("PATH")}")
            // Size over speed for the core, which was ~23 MB of code at `opt-level = 3`: optimise for
            // size (18.5 MB at "z", 20.5 at "s"; the core moves a few keystrokes a second, so the
            // slower code paths of "z" cost nothing felt) and link the whole dependency graph as one
            // unit. These override the workspace's `android` profile without touching the NectarLink checkout.
            environment("CARGO_PROFILE_ANDROID_OPT_LEVEL", "z")
            environment("CARGO_PROFILE_ANDROID_LTO", "fat")
            environment("CARGO_PROFILE_ANDROID_CODEGEN_UNITS", "1")
            commandLine(
                buildList {
                    addAll(listOf(cargoPath.get(), "ndk", "--platform", "26", "-o", unstripped.path))
                    abis.get().forEach { addAll(listOf("-t", it)) }
                    addAll(listOf("build", "--profile", "android", "--locked", "-p", "nectarlink-ffi"))
                },
            )
        }
        // Cargo also builds the dependencies that declare a cdylib (iroh, iroh-relay)
        // as shared libraries, and cargo-ndk copies them here. The core links them
        // statically and nothing loads them, so they stay out of the APK.
        unstripped.walk()
            .filter { it.isFile && it.extension == "so" && it.name != "libnectarlink_ffi.so" && it.name != "libc++_shared.so" }
            .forEach { it.delete() }

        // Strip the static symbol table (UniFFI's metadata lives there, so it is kept in
        // `unstrippedDir` for the bindgen task; at runtime JNA resolves through the dynamic table).
        val host = when {
            System.getProperty("os.name").startsWith("Mac") -> "darwin-x86_64"
            System.getProperty("os.name").startsWith("Windows") -> "windows-x86_64"
            else -> "linux-x86_64"
        }
        val stripTool = File(ndk.get().asFile, "toolchains/llvm/prebuilt/$host/bin/llvm-strip${if (host.startsWith("windows")) ".exe" else ""}")
        val output = outputDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        abis.get().forEach { abi ->
            val target = File(File(output, abi).apply { mkdirs() }, "libnectarlink_ffi.so")
            File(File(unstripped, abi), "libnectarlink_ffi.so").copyTo(target, overwrite = true)
            exec.exec { commandLine(stripTool.absolutePath, "--strip-all", target.absolutePath) }
        }
    }
}

/** Generates the Kotlin bindings (package `app.nectarlink.core`) from a built core library. */
abstract class UniffiBindgen : DefaultTask() {
    @get:Inject abstract val exec: ExecOperations
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val library: RegularFileProperty
    @get:Input abstract val cargoPath: Property<String>
    @get:Internal abstract val workspace: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        exec.exec {
            workingDir = workspace.get().asFile
            environment("PATH", "${File(cargoPath.get()).parent}${File.pathSeparator}${System.getenv("PATH")}")
            commandLine(
                cargoPath.get(), "run", "--quiet", "--locked", "-p", "nectarlink-ffi", "--features", "bindgen",
                "--bin", "uniffi-bindgen", "--", "generate", "--library", library.get().asFile.path,
                "--language", "kotlin", "--no-format", "--out-dir", outputDir.get().asFile.path,
            )
        }
    }
}

/** rustup's `cargo` proxy when installed (it honours the workspace's rust-toolchain.toml), else `cargo` from PATH. */
val rustCargo: String = listOf(
    File(System.getProperty("user.home"), ".cargo/bin/cargo"),
).firstOrNull { it.isFile }?.absolutePath ?: "cargo"

kotlin {
    compilerOptions {
        // Match compileOptions (Java 17); the JDK running Gradle may be newer.
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

androidComponents {
    onVariants { variant ->
        val suffix = variant.name.replaceFirstChar(Char::uppercase)
        val cargo = tasks.register<CargoNdkBuild>("cargoNdkBuild$suffix") {
            description = "Builds the Rust core (nectarlink-ffi) for Android."
            abis.set(rustAbis)
            crates.set(nectarlinkDir.resolve("core"))
            lockFile.set(nectarlinkDir.resolve("Cargo.lock"))
            cargoPath.set(rustCargo)
            workspace.set(nectarlinkDir)
            ndk.set(androidComponents.sdkComponents.ndkDirectory)
            unstrippedDir.set(layout.buildDirectory.dir("unstrippedNdk$suffix"))
            outputDir.set(layout.buildDirectory.dir("jniLibs/cargoNdkBuild$suffix"))
        }
        val bindgen = tasks.register<UniffiBindgen>("uniffiBindgen$suffix") {
            description = "Generates the Kotlin bindings for the Rust core."
            library.set(cargo.flatMap { it.unstrippedDir.file("${rustAbis.first()}/libnectarlink_ffi.so") })
            cargoPath.set(rustCargo)
            workspace.set(nectarlinkDir)
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(cargo, CargoNdkBuild::outputDir)
        variant.sources.java?.addGeneratedSourceDirectory(bindgen, UniffiBindgen::outputDir)
    }
}

dependencies {
    implementation(project(":feature"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.core)
    // UniFFI's Kotlin bindings call the core through JNA.
    implementation(libs.jna) { artifact { type = "aar" } }
    // Pairing by QR code (the PC shows it): CameraX + ZXing, no Google Play services.
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
}
