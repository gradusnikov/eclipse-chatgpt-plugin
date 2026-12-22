---
name: eclipse-test
description: Run JUnit tests in Eclipse projects — all tests, by package, by class, or individual test methods. Also build Maven projects.
argument-hint: "[project] [class or package]"
---

# Run Tests & Build in Eclipse

Execute JUnit tests and Maven builds using Eclipse's built-in infrastructure.

## Tools

Tools are named here without the prefix your client adds for the server it reached them on.

- On this server (`eclipse-ide`): `runJUnitTests`, `getOperationStatus`, `listTestRuns`, `getTestRunResults`, `findTestClasses`, `runMavenBuild`, `getConsoleOutput`, `getEffectivePom`, `listMavenProjects`, `getProjectDependencies`, `getCompilationErrors`
- On `eclipse-pde`: `runJUnitPluginTests`, `getOperationStatus`, `getActiveTarget`, `reloadTarget`

## Test Tools

- **runJUnitTests** — Run plain JUnit tests. The scope follows from the arguments: `projectName` alone runs every test in the project, `packageName` one package, `className` (fully qualified) one class, and `className` + `methodName` a single method. Optional `timeout` (seconds, default: 60), `withCoverage`, `launcherName` and `junitVersion`. If the run outlasts the timeout you get an `operationId`; poll it with `getOperationStatus`.
- **listTestRuns** — List the runs in Eclipse's JUnit view, including those the user or another client started.
- **getTestRunResults** — Results of one of those runs (`runId`), or of a JUnit XML file (`file`, absolute path), such as Maven Surefire writes. `showInJUnitView` also shows the file to the user.
- **findTestClasses** — Find and classify tests as plain JUnit or PDE harness tests. PDE tests must use the `*PDETest.java` naming convention; likely harness-dependent misnamed tests are reported as warnings.

## PDE Harness Tests

- **runJUnitPluginTests** — Run plug-in tests in the PDE harness. Use for the classes listed under `PDE harness tests (*PDETest)`. The scope follows from the arguments, as with `runJUnitTests`: `projectName` alone runs every plug-in test, `packageName` one package, `className` one fully qualified `*PDETest` class, and `className` + `methodName` a single method. `className` also takes a comma-separated list, which runs several classes in one PDE launch; prefer that after a change touches several harness tests because Eclipse workbench startup is paid only once.
- **getActiveTarget** / **reloadTarget** — Inspect or refresh the target platform when plug-in dependencies cannot resolve.
- Keep ordinary unit tests named `*Test.java`; any test using Eclipse workspace, JDT, UI, platform, or OSGi runtime services must be named `*PDETest.java` so discovery routes it to the PDE harness.

## Build Tools

- **runMavenBuild** — Run Maven the way Run As > Maven build does. Provide `projectName` and `goals` written exactly as after `mvn` (e.g., `clean install -DskipTests -pl module`); optional `profiles`, `properties`, `pomDirectory`, `offline`, `skipTests`, and `timeout` (seconds to wait before an operationId is returned). The result carries the exit code, every `[ERROR]` line and the tail of the log; the full log is in the console named `launchName`.
- **getEffectivePom** — Get the effective POM for a Maven project.
- **listMavenProjects** — List all Maven projects in the workspace.
- **getProjectDependencies** — Get Maven dependencies for a project.

## Typical Workflow

1. **Find test classes:**
   ```
   findTestClasses(projectName="myapp")
   ```

2. **Run specific test after code change:**
   ```
   runJUnitTests(projectName="myapp", className="com.example.MyServiceTest", timeout="60")
   ```

3. **Run all tests before committing:**
   ```
   runJUnitTests(projectName="myapp", timeout="120")
   ```

4. **Build with Maven:**
   ```
   runMavenBuild(projectName="myapp", goals="clean verify -DskipTests", timeout="300")
   ```

5. **Check build output:**
   ```
   getConsoleOutput()
   ```

## Notes

- Tests run using JUnit 5 by default
- Run plain tests with `runJUnitTests`; run `*PDETest` classes with `runJUnitPluginTests` on the `eclipse-pde` server
- Test results include pass/fail status, execution time, and failure traces
- Use `getCompilationErrors` first to ensure code compiles before running tests
- Maven build output goes to the Eclipse console — use `getConsoleOutput` to retrieve it
