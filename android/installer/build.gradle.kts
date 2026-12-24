import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

/** The released ShieldHero this installer carries: release/ShieldHero-<version>.apk, byte for byte. */
val shieldVersion = "1.5.7"
val shieldApk = rootProject.file("release/ShieldHero-$shieldVersion.apk")

abstract class BundleApk : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val apk: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        apk.get().asFile.copyTo(outputDir.get().asFile.resolve("shieldhero.apk"), overwrite = true)
    }
}

android {
    namespace = "com.shieldhero.installer"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.shieldhero.installer"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = shieldVersion
    }

    val keystoreProps = rootProject.file("signing/keystore.properties")
    signingConfigs {
        if (keystoreProps.exists()) {
            val p = Properties().apply { keystoreProps.inputStream().use { load(it) } }
            create("release") {
                storeFile = rootProject.file(p.getProperty("storeFile"))
                storePassword = p.getProperty("storePassword")
                keyAlias = p.getProperty("keyAlias")
                keyPassword = p.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            if (keystoreProps.exists()) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

val bundleApk = tasks.register<BundleApk>("bundleShieldHeroApk") {
    apk.set(shieldApk)
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(bundleApk, BundleApk::outputDir)
    }
}
