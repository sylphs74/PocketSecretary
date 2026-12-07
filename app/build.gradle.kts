plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.sylphs74.pocketsecretary"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.sylphs74.pocketsecretary"
        // Office365 の標準のアプリ（組織ごとの値。公開版では空になり、利用者が設定画面で入力する）
        buildConfigField("String", "O365_CLIENT_ID", "\"${providers.gradleProperty("secretary.o365.clientId").orNull.orEmpty()}\"")
        buildConfigField("String", "O365_TENANT", "\"${providers.gradleProperty("secretary.o365.tenant").orNull.orEmpty()}\"")
        minSdk = 31
        targetSdk = 36
        // CI では実行番号でバージョンを上げ、上書きアップデートできるようにする
        val baseVersion = "2.0.0"
        val run = System.getenv("GITHUB_RUN_NUMBER")
        val ref = System.getenv("GITHUB_REF_NAME")
        versionCode = run?.toIntOrNull() ?: 1
        versionName = when {
            ref != null && ref.startsWith("v") -> ref.removePrefix("v")
            run != null -> "$baseVersion-build.$run"
            else -> "$baseVersion-dev"
        }
        // 端末内 LLM（LiteRT-LM）のネイティブライブラリは 64 ビット ARM の分だけ入れる（APK を小さくするため）
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("SIGNING_KEYSTORE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = System.getenv("SIGNING_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // キーストアが無ければデバッグ鍵で署名（自分用の配布を想定）
            signingConfig = if (System.getenv("SIGNING_KEYSTORE") != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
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
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            excludes += "/META-INF/{LICENSE.md,NOTICE.md,LICENSE.txt,NOTICE.txt}"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

// Compose のマッピングファイル（リリースのスタックトレースを読み解く補助）は作らない。
// 端末内 LLM のライブラリに新しい Java の形式のクラスが含まれていて、作る処理が読めずに止まるため
composeCompiler {
    includeComposeMappingFile.set(false)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.android.mail)
    implementation(libs.play.services.location)
    implementation(libs.android.activation)
    implementation(libs.bouncycastle.prov)
    // 端末内 LLM
    implementation(libs.litertlm.android)
    // 3D モデル（VRM・GLB）を画像に描く
    implementation(libs.filament.android)
    implementation(libs.gltfio.android)

    testImplementation(libs.junit)
    // 単体テストで org.json を本物の実装で動かす（Android の JSON は端末の外ではスタブのため）
    testImplementation("org.json:json:20240303")
}
