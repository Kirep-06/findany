import groovy.json.JsonSlurper
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use(::load)
}
val hasReleaseSigning = keystoreProps.getProperty("storeFile")
    ?.let { rootProject.file(it).isFile } == true

android {
    namespace = "com.findany.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.findany.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
    }

    signingConfigs {
        if (hasReleaseSigning) {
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
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        compose = true
        aidl = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

val roomSchema = layout.projectDirectory.file("schemas/com.findany.app.data.db.AppDatabase/1.json")
val fileEntriesDdl = providers.fileContents(roomSchema).asText.map { json ->
    val schema = JsonSlurper().parseText(json) as Map<*, *>
    val database = schema["database"] as Map<*, *>
    val entities = (database["entities"] as List<*>).filterIsInstance<Map<*, *>>()
    val table = entities.single { it["tableName"] == "file_entries" }
    val indices = (table["indices"] as List<*>).filterIsInstance<Map<*, *>>()
    (listOf(table) + indices).joinToString("\n") {
        (it["createSql"] as String).replace("\${TABLE_NAME}", "file_entries")
    }
}
val fullBenchmark = providers.systemProperty("findany.benchmark")
    .orElse(providers.environmentVariable("FINDANY_BENCHMARK"))
    .map { it.equals("true", ignoreCase = true) }
    .orElse(false)

tasks.withType<Test>().configureEach {
    val benchmarkEnabled = fullBenchmark.get()
    val ddl = fileEntriesDdl.get()
    inputs.property("findany.benchmark", benchmarkEnabled)
    inputs.property("findany.fileEntriesDdl", ddl)
    systemProperty("findany.benchmark", benchmarkEnabled)
    systemProperty("findany.fileEntriesDdl", ddl)
    testLogging.showStandardStreams = benchmarkEnabled
}

dependencies {
    implementation(libs.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.ktx)
    implementation(libs.lifecycle.viewmodel.savedstate)
    implementation(libs.room.ktx)
    implementation(libs.room.runtime)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    ksp(libs.room.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.sqlite.jdbc)
}
