import org.gradle.process.ExecOperations
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
}

android {
    namespace = "app.aetherfiles.core.nearby"
    ndkVersion = "28.2.13676358"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

/**
 * Builds the Rust engine (rust/) for each Android ABI with cargo-ndk. Uses the
 * toolchain tools/setup.ps1 puts in .toolchain/ when it is there, else cargo on PATH.
 */
abstract class CargoNdkBuild : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input
    abstract val abis: ListProperty<String>

    @get:Input
    abstract val platform: Property<Int>

    @get:Internal
    abstract val crateDir: DirectoryProperty

    @get:Internal
    abstract val ndkDir: DirectoryProperty

    @get:Internal
    abstract val toolchainDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun build() {
        val out = outputDir.get().asFile.apply {
            deleteRecursively()
            mkdirs()
        }
        val toolchain = toolchainDir.get().asFile
        val bin = toolchain.resolve("cargo/bin")
        val windows = System.getProperty("os.name").startsWith("Windows")
        exec.exec {
            workingDir = crateDir.get().asFile
            environment("ANDROID_NDK_HOME", ndkDir.get().asFile.path)
            val cargo = if (bin.isDirectory) {
                environment("RUSTUP_HOME", toolchain.resolve("rustup").path)
                environment("CARGO_HOME", toolchain.resolve("cargo").path)
                val extra = listOf(bin, toolchain.resolve("llvm-mingw/bin")).joinToString(File.pathSeparator)
                environment("PATH", extra + File.pathSeparator + System.getenv("PATH"))
                bin.resolve(if (windows) "cargo.exe" else "cargo").path
            } else {
                "cargo"
            }
            commandLine(
                listOf(cargo, "ndk", "--platform", platform.get().toString(), "-o", out.path) +
                    abis.get().flatMap { listOf("-t", it) } +
                    listOf("build", "--release", "--locked"),
            )
        }
    }
}

val rustCrate = layout.projectDirectory.dir("rust")
val buildRust = tasks.register<CargoNdkBuild>("buildRust") {
    sources.from(rustCrate.file("Cargo.toml"), rustCrate.file("Cargo.lock"), rustCrate.dir("src"))
    // A narrower list (for example arm64-v8a) builds faster for a single test device.
    abis.set(
        providers.gradleProperty("aether.abis").orElse("arm64-v8a,armeabi-v7a,x86_64")
            .map { list -> list.split(',').map(String::trim).filter(String::isNotEmpty) },
    )
    platform.set(26)
    crateDir.set(rustCrate)
    ndkDir.set(androidComponents.sdkComponents.ndkDirectory)
    toolchainDir.set(rootProject.layout.projectDirectory.dir(".toolchain"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildRust, CargoNdkBuild::outputDir)
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:storage"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
}
