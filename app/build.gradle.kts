import java.util.Properties
import com.android.build.api.variant.impl.VariantOutputImpl

plugins {
    id("com.android.application")
}

// 与 BZK 同一套签名：keystore.properties + app-sign.keystore（都不入库）
val keystorePropertiesFile = rootProject.file("keystore.properties")
val signingProps = if (keystorePropertiesFile.exists()) {
    Properties().apply { load(keystorePropertiesFile.inputStream()) }
} else {
    null
}

android {
    namespace = "moe.lovefirefly.bzk.gboardext"
    compileSdk = 37

    defaultConfig {
        applicationId = "moe.lovefirefly.bzk.gboardext"
        minSdk = 27
        targetSdk = 36
        versionCode = 3
        versionName = "1.1.1"
    }

    signingConfigs {
        if (signingProps != null) {
            create("appSign") {
                keyAlias = signingProps["keyAlias"] as String
                keyPassword = signingProps["keyPassword"] as String
                storeFile = rootProject.file(signingProps["storeFile"] as String)
                storePassword = signingProps["storePassword"] as String
            }
        }
    }

    buildTypes {
        debug {
            if (signingProps != null) signingConfig = signingConfigs.getByName("appSign")
        }
        release {
            if (signingProps != null) signingConfig = signingConfigs.getByName("appSign")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // 第三方许可：仓库根的 `third_party/` **直接当作 assets 源目录**（不复制、不会漂移）⇒
    // APK 里就是 `THIRD_PARTY_NOTICES.md` + `licenses/*.txt`，设置页「关于 → 开源许可」读它。
    // 重新分发 .so / 模型导出件时，Apache-2.0、MIT、MPL-2.0 都要求附许可与 NOTICE。
    sourceSets.getByName("main").assets.srcDir(rootProject.file("third_party"))

    packaging {
        jniLibs {
            // Android 17 rejects loading writable native files. Legacy packaging places
            // module libraries in the installed, read-only nativeLibraryDir.
            useLegacyPackaging = true
        }
    }
}

// AGP 9 removed VariantOutput.outputFileName from the public API; the internal
// VariantOutputImpl is the workaround（与 BZK 一致）。
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            (output as VariantOutputImpl).outputFileName.set(
                "BetterZUIKey-GboardExt-v${output.versionName.get()}.apk"
            )
        }
    }
}

dependencies {
    // libxposed API 101+ —— 只编译期需要，框架在运行期提供
    compileOnly("io.github.libxposed:api:101.0.0")
    // 界面侧需要：通过 XposedService 写 remote preferences（模块内读）
    implementation("io.github.libxposed:service:101.0.0")
    // 与 BZK 同款的拖动界面（RecyclerView + ItemTouchHelper），版本取本地缓存里有的
    implementation("androidx.recyclerview:recyclerview:1.1.0")
    // 与 BZK 一致的 Material 3 风格（本地缓存版本）
    implementation("com.google.android.material:material:1.10.0")
    // 运行期在目标进程里按"结构"找混淆类/方法（不写死 nix/nhi 这类名字）
    implementation("org.luckypray:dexkit:2.2.0")
    // 语音引擎脚本宿主：Rhino（纯 Java、无 native、class 版本 52 ⇒ D8/ART 直接吃）。
    // 只用解释执行模式（Android 上不能让它生成字节码，见 ScriptEngine 的注释）。
    implementation("org.mozilla:rhino:1.7.15")
}
