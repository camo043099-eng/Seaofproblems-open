plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "app.seaofproblems"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.seaofproblems.open"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "4.0-open"
        buildConfigField("boolean", "ENSAYO_PROPIO", (providers.gradleProperty("ensayoPropio").orNull == "true").toString())
        buildConfigField("boolean", "ENSAYO_FICHA", (providers.gradleProperty("ensayoFicha").orNull == "true").toString())
        buildConfigField("boolean", "ENSAYO_SABR", (providers.gradleProperty("ensayoSabr").orNull == "true").toString())
        buildConfigField("boolean", "ENSAYO_FASTVEIL", "false")
        buildConfigField("boolean", "ENSAYO_RECETA", (providers.gradleProperty("ensayoReceta").orNull == "true").toString())
        buildConfigField("boolean", "ENSAYO_CAUSA_VIVO", "false")
        buildConfigField("boolean", "ENSAYO_OFICIAL", "false")
        buildConfigField("boolean", "ENSAYO_MWEB", "false")
        buildConfigField("boolean", "ENSAYO_LIBRE", (providers.gradleProperty("ensayoLibre").orNull == "true").toString())
        buildConfigField("boolean", "DIAGNOSTICO_INTEGRIDAD", (providers.gradleProperty("diagnosticoIntegridad").orNull == "true").toString())

        buildConfigField("String", "COMMIT_GIT", "\"open\"")
        buildConfigField("String", "RAMA_GIT", "\"open\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"


    }
    buildFeatures { buildConfig = true }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    packaging {
        resources {
            pickFirsts += setOf("META-INF/CONTRIBUTORS.md", "META-INF/LICENSE.md", "META-INF/NOTICE.md")   // avisos de licencia repetidos entre bibliotecas
        }
        jniLibs {
            excludes += setOf(
                "**/armeabi-v7a/libffmpeg.so",
                "**/armeabi-v7a/libffmpegkit.so",
                "**/armeabi-v7a/libffmpegkit_abidetect.so",
                "**/x86/libffmpeg.so",
                "**/x86/libffmpegkit.so",
                "**/x86/libffmpegkit_abidetect.so",
                "**/x86_64/libffmpeg.so",
                "**/x86_64/libffmpegkit.so",
                "**/x86_64/libffmpegkit_abidetect.so"
            )
        }
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    testImplementation(libs.junit)
    testImplementation("org.json:json:20231013")   // org.json real para las pruebas de escritorio (el de Android viene sin implementar)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)

    val media3Version = "1.10.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-dash:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version")
    implementation("com.github.axet:lame:1.0.9") // codificador MP3 (LAME) para las descargas de audio de YouTube // SoundCloud solo sirve HLS
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-session:$media3Version")
    implementation("androidx.media3:media3-datasource-okhttp:$media3Version")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.mozilla:rhino:1.8.1") // motor JS aislado para extensiones de audio (Qobuz, Lossless FLAC) según UMtify (GPL-3.0)
    implementation("com.atilika.kuromoji:kuromoji-ipadic:0.9.0") // diccionario japonés sin red: lectura (kana) del kanji para la pronunciación de las letras
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:language-id:17.0.6")
    implementation("androidx.webkit:webkit:1.18.0") // TV nueva: inyectar el script de SOP al empezar la página y el puente limitado al origen
    implementation("androidx.work:work-runtime-ktx:2.10.0") // Parte 23/39: trabajos periódicos en segundo plano
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
}
