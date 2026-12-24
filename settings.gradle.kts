pluginManagement {
    repositories {
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        maven { url = uri("https://repo.huaweicloud.com/repository/maven") }
        maven { url = uri("https://mirrors.cloud.tencent.com/nexus/repository/maven-public/") }
        // Public GitHub runners may not reach every domestic mirror reliably.
        // Keep upstream repositories as a last-resort fallback; local builds
        // still prefer the mirrors above and continue to support --offline.
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // Optional offline/dev mirror for the MuPDF AAR (see README).
        val localMupdfCandidates = listOf(
            java.io.File(rootDir, "offline-maven"),
            java.io.File(rootDir, ".toolchain/maven"),
        )
        for (candidate in localMupdfCandidates) {
            if (candidate.isDirectory) {
                maven { url = candidate.toURI() }
                break
            }
        }
        // Domestic mirrors first; no Google/Maven Central/Gradle Plugin Portal.
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        maven { url = uri("https://repo.huaweicloud.com/repository/maven") }
        maven { url = uri("https://mirrors.cloud.tencent.com/nexus/repository/maven-public/") }
        // MuPDF's prebuilt Android artifact (fitz AAR) is hosted by Artifex.
        // A local copy under .toolchain/maven avoids this slow host.
        maven { url = uri("https://maven.ghostscript.com") }
        // Fallback for GitHub-hosted CI; mirrors above remain first priority.
        google()
        mavenCentral()
    }
}

rootProject.name = "Repdf"
include(":app", ":core", ":layoutonnx")
