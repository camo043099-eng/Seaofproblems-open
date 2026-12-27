plugins { alias(libs.plugins.android.application) }

android {
    namespace = "app.seaofproblems.guardaprueba"
    compileSdk = 37
    defaultConfig {
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }
}
