import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult

plugins {
    `java-library`
    id("java-gradle-plugin") // so we can assign and ID to our plugin
}

// Java 25 since the preS7 unification (S7 prep, final form 2026-12-02): the tree's
// language-level floor is 25, build and runtime alike, and this plugin declares it like
// every other module. It previously declared no level at all, so it compiled at whatever
// release the Gradle JVM happened to be (25 in CI, class file 69) - the declaration makes
// that explicit rather than accidental. The ASM version below is what reads the Java 25
// class files on the remap classpath; that reading is ASM's runtime behaviour, not this
// module's class level.
java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

dependencies {
    implementation("net.fabricmc:tiny-remapper:0.11.0")
    // ASM core at 9.10.1: tiny-remapper's own 9.7.1 cannot read Java 25 class files (the multi-release
    // module-info in the LWJGL 3.4.1 jar on the remap classpath). The retired buildSrc used to carry this
    // version on the build classpath and silently upgraded the plugin's copy; now the plugin carries it.
    implementation("org.ow2.asm:asm:9.11.1")
    implementation("net.fabricmc:mapping-io:0.9.2")
    implementation("net.fabricmc:mapping-io-extras:0.9.2")

    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    // The same CI-evidence summary line as the main build (build-1122/build.gradle.kts): this plugin is a
    // separate build, so that build's allprojects block never reaches it, and without this its executed
    // count exists nowhere in CI evidence either. Format:
    //   FACET TEST SUMMARY project=<name> task=<name> tests=<n> passed=<n> failed=<n> skipped=<n> result=<type>
    val summaryProject = project.name
    val summaryTask = name
    addTestListener(object : TestListener {
        override fun beforeSuite(suite: TestDescriptor) {}
        override fun afterSuite(suite: TestDescriptor, result: TestResult) {
            if (suite.parent == null) {
                println(
                    "FACET TEST SUMMARY project=$summaryProject task=$summaryTask" +
                        " tests=${result.testCount} passed=${result.successfulTestCount}" +
                        " failed=${result.failedTestCount} skipped=${result.skippedTestCount}" +
                        " result=${result.resultType}"
                )
            }
        }
        override fun beforeTest(testDescriptor: TestDescriptor) {}
        override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) {}
    })
}

repositories {
    mavenCentral()
    exclusiveContent {
        forRepository { maven("https://maven.fabricmc.net/") }
        filter {
            includeGroup("net.fabricmc")
        }
    }
}

gradlePlugin {
    plugins {
        register("facet-remapper") {
            id = "facet-remapper"
            implementationClass = "org.soutalab.facet.gradle.remapper.FacetRemapperPlugin"
        }
    }
}