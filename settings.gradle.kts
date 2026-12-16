pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        if (System.getenv("CI") != "true") {
            maven {
                url = uri("https://mirrors.huaweicloud.com/repository/maven/")
            }
        }
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        if (System.getenv("CI") != "true") {
            maven {
                url = uri("https://mirrors.huaweicloud.com/repository/maven/")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "HowMuch"
include(":app")
