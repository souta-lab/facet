import java.util.Properties
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult

plugins { base }

// The shared sources stay in their upstream directories. This build needs neither
// the modern-version preprocessor nor upstream's publication/versioning plugins.
val inheritedProperties = Properties().apply {
    rootProject.file("../gradle.properties").inputStream().use { load(it) }
}
allprojects {
    inheritedProperties.forEach { key, value ->
        if (!hasProperty(key.toString())) extensions.extraProperties[key.toString()] = value
    }
}
// Explicit release builds keep the development version unchanged for running validation sessions.
// The development version is Facet's own now. It used to be "2.5.12-facet.0.1.0-dev.1", which carried
// Celeritas's upstream version as its prefix and left this fork looking like a patch of someone else's release -
// that prefix is part of the rebrand, so it is gone. The scheme is now the project's own: the development
// version tracks the release it is working towards, and an explicit release build still passes
// -Pfacet_release_version, exactly as 0.0.1-alpha did.
version = providers.gradleProperty("facet_release_version")
    .orElse("0.2.2").get()
extra["facet_repository_root"] = rootProject.file("..").canonicalFile

// Evidence ties a validation run to an exact artifact. Without this, every rebuild embeds a new timestamp and
// the same sources produce a different hash, which makes "this jar was tested" impossible to check.
allprojects {
    tasks.withType<AbstractArchiveTask>().configureEach {
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }
}

// CI must be able to say how many tests it executed, per module. Gradle's console output otherwise carries
// only task success lines: the recount in TESTCOUNT-RECOUNT-2026-12-01 found no per-module counts in any job
// log, no JUnit XML artifact and null check-run summaries, so the last executed total anyone could cite
// stayed 3,480 at f6dd0db92 while the suites kept growing. Every Test task in this build therefore prints
// one summary line when its root suite finishes:
//   FACET TEST SUMMARY project=<name> task=<name> tests=<n> passed=<n> failed=<n> skipped=<n> result=<type>
// tests is the whole suite (passed + failed + skipped), the same basis as the tests attributes summed over
// the JUnit XML reports, which the minecraft-1122 job uploads as an artifact. A task restored FROM-CACHE
// executes nothing and prints nothing; its counts are in that artifact instead, which is why both exist.
// The facet-remapper plugin is a separate build and carries the same block in its own build file.
allprojects {
    tasks.withType<Test>().configureEach {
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
}

// census-java25-lint (2026-12-02): one-off measurement branch for the Java 25 deprecation
// census. Adds deprecation/removal lint to every JavaCompile task in this build and lifts
// javac's default 100-warning cap so the CI log carries the full warning population.
// This branch is never landed; it exists only to produce the census numbers.
allprojects {
    tasks.withType<JavaCompile>().configureEach {
        // RFG's patched-Minecraft compile (compilePatchedMcJava) runs on a JDK 8 compiler,
        // which rejects -Xlint:removal (the category exists since JDK 9). Those sources are
        // Minecraft's own, not Facet code, so they are outside the census scope anyway.
        // The compiler version is read at execution time (doFirst): reading javaCompiler
        // during configuration finalizes the property and breaks RFG's own configuration.
        val compileTask = this
        doFirst {
            val compilerMajor = runCatching { compileTask.javaCompiler.get().metadata.languageVersion.asInt() }.getOrElse { 25 }
            if (compilerMajor >= 9) {
                compileTask.options.compilerArgs.addAll(listOf("-Xlint:deprecation", "-Xlint:removal", "-Xmaxwarns", "100000"))
            }
        }
    }
}
