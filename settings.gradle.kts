pluginManagement {
    repositories {
        maven("https://maven.fabricmc.net/")
        maven("https://maven.architectury.dev/")
        maven("https://maven.neoforged.net/releases/")
        gradlePluginPortal()
    }
}

rootProject.name = "agent"

include("core:protocol", "core:protect", "core:agent", "core:command", "core:adventure", "core:voicechat")
include("paper")
include("standalone")
include("proxy:common", "proxy:velocity", "proxy:bungeecord")
include("modded:core", "modded:ui", "modded:panel")

include("modded:1.21.11:common", "modded:1.21.11:fabric", "modded:1.21.11:neoforge")
include("modded:26.1:common", "modded:26.1:fabric", "modded:26.1:neoforge")
include("modded:26.2:common", "modded:26.2:fabric", "modded:26.2:neoforge")
include("modded:26.3:common", "modded:26.3:fabric", "modded:26.3:neoforge")
include("modded:26.4:common", "modded:26.4:fabric")
