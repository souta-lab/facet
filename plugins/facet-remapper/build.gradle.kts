import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult

plugins {
    `java-library`
    id("java-gradle-plugin") // so we can assign and ID to our plugin
}

dependencies {
    implementation("net.fabricmc:tiny-remapper:0.11.0")
    // ASM core at 9.10.1: tiny-remapper's own 9.7.1 cannot read Java 25 class files (the multi-release
    // module-info in the LWJGL 3.4.1 jar on the remap classpath). The retired buildSrc used to carry this
    // version on the build classpath and silently upgraded the plugin's copy; now the plugin carries it.
    implementation("org.ow2.asm:asm:9.10.1")
    implementation("net.fabricmc:mapping-io:0.7.1")
    implementation("net.fabricmc:mapping-io-extras:0.7.1")

    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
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
// census-java25-lint (2026-12-02): same one-off lint addition as build-1122 (separate build,
// so that build's allprojects block never reaches this one). Never landed.
tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.addAll(listOf("-Xlint:deprecation", "-Xlint:removal", "-Xmaxwarns", "100000"))
}
