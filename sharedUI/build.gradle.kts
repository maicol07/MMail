import io.github.kingsword09.symbolcraft.model.SymbolVariant
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.symbolCraft)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.sqldelight)
}

kotlin {
    android {
        namespace = providers.gradleProperty("appPackageName").get() + ".shared"
        compileSdk {
            version = release(providers.gradleProperty("androidCompileSdk").get().toInt()) {
                minorApiLevel = providers.gradleProperty("androidCompileSdkMinor").get().toInt()
            }
        }
        minSdk = providers.gradleProperty("androidMinSdk").get().toInt()
        androidResources.enable = true
        compilerOptions { jvmTarget.set(JvmTarget.JVM_21) }
        withHostTest {}
    }

    sourceSets {
        commonMain { kotlin.srcDir("build/generated/source/symbolcraft/commonMain/kotlin") }
        commonMain.dependencies {
            api(libs.compose.runtime)
            api(libs.compose.ui)
            api(libs.compose.foundation)
            implementation(libs.compose.animation)
            api(libs.compose.material3)
            implementation(libs.compose.resources)
            implementation(libs.koin.compose)
            implementation(libs.koin.compose.viewmodel)
            implementation(libs.lifecycle.viewmodel)
            implementation(libs.lifecycle.runtime.compose)
            implementation(libs.navigation3.runtime)
            implementation(libs.navigation3.ui)
            implementation(libs.serialization.core)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
        }
        androidMain.dependencies {
            implementation(libs.androidx.activityCompose)
            implementation(libs.msal)
            implementation(libs.google.auth)
            implementation(libs.kxml)
            implementation(libs.android.mail)
            implementation(libs.android.activation)
            implementation(libs.okhttp)
            implementation(libs.jackson.core)
            implementation(libs.jsoup)
            implementation(libs.compose.webview)
            implementation(libs.sqldelight.android.driver)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.json)
            implementation(libs.sqldelight.sqlite.driver)
            implementation(libs.okhttp.mockwebserver)
            // Android Mail and Activation already contain these classes.
            implementation(libs.greenmail.get().toString()) {
                exclude(group = "com.sun.mail")
                exclude(group = "com.sun.activation")
            }
        }
    }
}

tasks.matching { it.name.startsWith("compile") }.configureEach {
    dependsOn(tasks.named("generateSymbolCraftIcons"))
}

compose.resources { packageOfResClass = "it.maicol07.mmail.resources" }

sqldelight {
    databases {
        create("MailDatabase") {
            packageName = "it.maicol07.mmail.db"
            // Committed schema snapshots let verifySqlDelightMigration check every future .sqm file.
            schemaOutputDirectory = file("src/commonMain/sqldelight/databases")
            verifyMigrations = true
        }
    }
}

symbolCraft {
    outputDirectory = "build/generated/source/symbolcraft/commonMain/kotlin"
    cacheEnabled = true
    generatePreview = false
    materialSymbols(
        "mail", "inbox", "star", "send", "draft", "archive", "delete", "edit", "search",
        "close", "arrow_back", "reply", "reply_all", "forward", "menu", "filter_list", "attach_file", "settings", "folder", "report", "add", "expand_more", "person", "image", "security", "chevron_right", "more_vert",
        "check", "shield", "description", "tune", "download", "share", "dns", "arrow_forward", "error",
        "notifications", "bolt", "sync", "cloud_off", "battery_saver",
        "swipe", "mark_email_read", "mark_email_unread",
        "format_bold", "format_italic", "format_underlined", "format_list_bulleted", "format_list_numbered", "format_clear", "link",
    ) { bothFills(500, SymbolVariant.ROUNDED) }
}
