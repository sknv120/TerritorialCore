plugins {
    java
    id("com.gradleup.shadow") version "8.3.6"
}

group = "dev.territorialcore"
version = "1.0.0"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.extendedclip.com/releases/")
    maven("https://repo.rosewooddev.io/repository/public/")
    maven("https://repo.momirealms.net/releases/")
    maven("https://jitpack.io")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")

    // 领地插件软依赖
    compileOnly("cn.lunadeer:DominionAPI:4.9.7")
    compileOnly("com.github.Zrips:Residence:6.0.2.3") {
        isTransitive = false
    }

    // 经济与变量软依赖
    compileOnly("com.github.MilkBowl:VaultAPI:1.7") {
        exclude(group = "org.bukkit", module = "bukkit")
    }
    compileOnly("org.black_ixx:playerpoints:3.3.2")
    compileOnly("me.clip:placeholderapi:2.11.6")

    // 全息软依赖
    compileOnly("com.github.decentsoftware-eu:decentholograms:2.8.13")

    // 自定义物品/方块软依赖
    compileOnly("com.github.LoneDev6:api-itemsadder:3.6.3-beta-14")
    compileOnly("net.momirealms:craft-engine-core:26.11")
    compileOnly("net.momirealms:craft-engine-bukkit:26.11")

    // SQLite 驱动 (Paper 自带 sqlite-jdbc，但这里也引入测试/编译依赖)
    compileOnly("org.xerial:sqlite-jdbc:3.47.1.0")

    // 单元测试
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.xerial:sqlite-jdbc:3.47.1.0")
    testImplementation("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
}

tasks {
    withType<JavaCompile> {
        options.encoding = "UTF-8"
        options.release.set(21)
    }

    processResources {
        val props = mapOf("version" to project.version.toString())
        inputs.properties(props)
        filteringCharset = "UTF-8"
        filesMatching("plugin.yml") {
            expand(props)
        }
    }

    shadowJar {
        archiveBaseName.set("TerritorialCore")
        archiveClassifier.set("")
        archiveVersion.set(project.version.toString())
        minimize()
    }

    build {
        dependsOn(shadowJar)
    }

    test {
        useJUnitPlatform()
    }
}
