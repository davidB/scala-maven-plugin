/*
 * This is free and unencumbered software released into the public domain.
 * See UNLICENSE.
 */
package scala_maven;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.model.Dependency;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.codehaus.plexus.util.StringUtils;
import scala_maven_dependency.Context;
import scala_maven_executions.JavaMainCaller;
import util.FileUtils;
import util.JavaLocator;

/** Run the Scala console with all the classes of the projects (dependencies and built) */
@Mojo(
    name = "console",
    requiresDependencyResolution = ResolutionScope.TEST,
    inheritByDefault = false,
    requiresDirectInvocation = true)
public class ScalaConsoleMojo extends ScalaMojoSupport {

  // Private Static Values //

  /**
   * Constant {@link String} for "jline". Used for the artifact id, and usually the group id, for
   * the JLine library needed by the Scala Console.
   */
  private static final String JLINE = "jline";

  /**
   * Constant {@link String} for "org.scala-lang". In this class it is used for the forked JLine
   * group id.
   */
  private static final String SCALA_ORG_GROUP = "org.scala-lang";

  /** Constant {@link String} for "org.jline", the group id for JLine 3/4 used by Scala 3. */
  private static final String ORG_JLINE_GROUP = "org.jline";

  // Instance Members //

  /**
   * The console to run. When unset, defaults to {@code scala.tools.nsc.MainGenericRunner} for Scala
   * 2 and {@code dotty.tools.repl.Main} for Scala 3.
   */
  @Parameter(property = "mainConsole")
  private String mainConsole;

  /**
   * Optional JLine version override for Scala 3 console execution. When unset, any {@code
   * org.jline} dependency declared in the project POM (or its dependencyManagement) is preferred,
   * falling back to the JLine version resolved transitively by the Scala 3 compiler/REPL.
   */
  @Parameter(property = "console.jlineVersion")
  private String jlineVersion;

  /** Add the test classpath (include classes from test directory), to the console's classpath ? */
  @Parameter(
      property = "maven.scala.console.useTestClasspath",
      defaultValue = "true",
      required = true)
  private boolean useTestClasspath;

  /** Add the runtime classpath, to the console's classpath ? */
  @Parameter(
      property = "maven.scala.console.useRuntimeClasspath",
      defaultValue = "true",
      required = true)
  private boolean useRuntimeClasspath;

  /**
   * Path of the javaRebel jar. If this option is set then the console run with <a
   * href="http://www.zeroturnaround.com/javarebel/">javarebel</a> enabled.
   */
  @Parameter(property = "javarebel.jar.path")
  private File javaRebelPath;

  @Override
  protected void doExecute() throws Exception {
    Context sc = findScalaContext();
    final VersionNumber scalaVersion = sc.version();
    if (scalaVersion.major == 3 && super.fork) {
      runScala3ConsoleForked(sc, scalaVersion);
      return;
    }

    // Force no forking (retained for Scala 2 and explicit fork=false)
    final JavaMainCaller jcmd = super.getScalaCommand(false, sc.consoleMainClassName(mainConsole));
    final Set<File> classpath = this.setupClassPathForConsole(scalaVersion);

    // Log if we are violating the user settings.
    if (super.fork) {
      super.getLog().info("Ignoring fork for console execution.");
    }

    // Setup the classpath

    // Build the classpath string.
    final String classpathStr = FileUtils.toMultiPath(classpath);

    // Setup the JavaMainCaller
    if (scalaVersion.major == 3) {
      // getScalaCommand already populated args and compiler plugins via populateArgs
      jcmd.addOption("-cp", classpathStr);
    } else {
      jcmd.addArgs(super.args);
      jcmd.addOption("-cp", classpathStr);
      super.addCompilerPluginOptions(jcmd);
    }

    // Check for Java Rebel
    this.handleJavaRebel(jcmd);

    // Run
    jcmd.run(super.displayCmd);
  }

  /**
   * Launches the Scala 3 console in a forked JVM with inherited standard I/O so the child process
   * owns the terminal and handles its own {@code :quit}/exit lifecycle.
   */
  private void runScala3ConsoleForked(final Context sc, final VersionNumber scalaVersion)
      throws Exception {
    List<String> cmd = buildScala3ForkedCommand(sc, scalaVersion);
    if (super.displayCmd) {
      getLog().info("cmd: " + String.join(" ", cmd));
    } else if (getLog().isDebugEnabled()) {
      getLog().debug("cmd: " + String.join(" ", cmd));
    }
    Process process = new ProcessBuilder(cmd).inheritIO().start();
    int exitCode = process.waitFor();
    if (exitCode != 0) {
      throw new MojoFailureException("command line returned non-zero value:" + exitCode);
    }
  }

  // visible for tests
  List<String> buildScala3ForkedCommand(final Context sc, final VersionNumber scalaVersion)
      throws Exception {
    List<String> cmd = new ArrayList<>();
    cmd.add(JavaLocator.findExecutableFromToolchain(getToolchain()).getPath());
    if (jvmArgs != null) {
      for (String jvmArg : jvmArgs) {
        if (StringUtils.isNotEmpty(jvmArg)) {
          cmd.add(jvmArg);
        }
      }
    }
    if (this.javaRebelPath != null) {
      final String canonicalJavaRebelPath = this.javaRebelPath.getCanonicalPath();
      if (this.javaRebelPath.exists()) {
        cmd.add("-noverify");
        cmd.add(String.format("-javaagent:%s", canonicalJavaRebelPath));
      } else {
        super.getLog().warn(String.format("javaRevelPath '%s' not found", canonicalJavaRebelPath));
      }
    }
    cmd.add("-classpath");
    cmd.add(FileUtils.toMultiPath(getToolClasspathFiles()));
    cmd.add(sc.consoleMainClassName(mainConsole));
    cmd.addAll(getScalacOptions());
    cmd.add("-cp");
    cmd.add(FileUtils.toMultiPath(setupClassPathForConsole(scalaVersion)));
    return cmd;
  }

  @Override
  protected Set<File> getToolClasspathFiles() throws Exception {
    Context sc = findScalaContext();
    if (sc.version().major < 3) {
      return super.getToolClasspathFiles();
    }
    Set<File> classpath = resolveScala3ToolClasspath(sc);
    if (dependencies != null) {
      for (BasicArtifact artifact : dependencies) {
        addToClasspath(
            artifact.groupId, artifact.artifactId, artifact.version, "", classpath, true);
      }
    }
    return classpath;
  }

  // Private Methods //

  /**
   * If {@link #javaRebelPath} is defined, then attempt to resolve it on the filesystem and setup
   * the Scala console to use it.
   *
   * <p>If we are unable to find it or {@link #javaRebelPath} is {@code null}, then nothing is done
   * to the given {@link JavaMainCaller}.
   *
   * @param jcmd the {@link JavaMainCaller} to which to add the JRebel settings.
   */
  private void handleJavaRebel(final JavaMainCaller jcmd) throws IOException {
    if (this.javaRebelPath != null) {
      final String canonicalJavaRebelPath = this.javaRebelPath.getCanonicalPath();
      if (this.javaRebelPath.exists()) {
        jcmd.addJvmArgs("-noverify", String.format("-javaagent:%s", canonicalJavaRebelPath));
      } else {
        super.getLog().warn(String.format("javaRevelPath '%s' not found", canonicalJavaRebelPath));
      }
    }
  }

  /**
   * Construct the appropriate Classpath for the Scala console.
   *
   * @param scalaVersion the {@link VersionNumber} for the Scala Compiler/Library we are using.
   * @return A {@link Set} of {@link String} defining classpath values to provide to the Scala
   *     console.
   * @throws {@link Exception} for many reasons, mostly relating to ad-hoc dependency resolution.
   */
  private Set<File> setupClassPathForConsole(final VersionNumber scalaVersion) throws Exception {
    final Set<File> classpath = new TreeSet<File>();

    if (scalaVersion.major == 3) {
      classpath.addAll(this.resolveScala3ToolClasspath(findScalaContext()));
      this.addProjectOutputClasspaths(classpath);
      return classpath;
    }

    classpath.addAll(this.setupProjectClasspaths());
    classpath.addAll(this.setupConsoleClasspaths(scalaVersion));

    return classpath;
  }

  private void addProjectOutputClasspaths(final Set<File> classpath) throws Exception {
    if (this.useTestClasspath) {
      for (String s : super.project.getTestClasspathElements()) {
        classpath.add(new File(s));
      }
    }

    if (this.useRuntimeClasspath) {
      for (String s : super.project.getRuntimeClasspathElements()) {
        classpath.add(new File(s));
      }
    }
  }

  /**
   * Builds the Scala 3 tool classpath (library + compiler + scala3-repl for 3.8+), applying any
   * explicit {@code jlineVersion} or POM {@code org.jline} override cleanly without leaving
   * conflicting transitive JLine jars on the classpath.
   */
  // visible for tests
  Set<File> resolveScala3ToolClasspath(final Context sc) throws Exception {
    Set<Artifact> scalaArtifacts = new LinkedHashSet<>();
    scalaArtifacts.addAll(sc.findLibraryAndDependencies());
    scalaArtifacts.addAll(sc.findCompilerAndDependencies());
    scalaArtifacts.addAll(sc.findReplAndDependencies());

    List<Dependency> pomJLineDeps = findJLineDependenciesFromPom();
    List<BasicArtifact> jLineOverrides =
        computeScala3JLineOverrides(scalaArtifacts, jlineVersion, pomJLineDeps);

    Set<File> classpath = new TreeSet<>();
    boolean replaceTransitiveJLine = !jLineOverrides.isEmpty();
    boolean hasTransitiveJLine = false;
    for (Artifact artifact : scalaArtifacts) {
      if (isModernJLineArtifact(artifact)) {
        hasTransitiveJLine = true;
        if (replaceTransitiveJLine) {
          continue;
        }
      }
      classpath.add(artifact.getFile());
    }

    if (replaceTransitiveJLine) {
      for (BasicArtifact jLine : jLineOverrides) {
        addToClasspath(jLine.groupId, jLine.artifactId, jLine.version, "", classpath, true);
      }
    } else if (!hasTransitiveJLine) {
      Artifact fallback = fallbackJLine(sc.version());
      addToClasspath(
          fallback.getGroupId(),
          fallback.getArtifactId(),
          fallback.getVersion(),
          fallback.getClassifier(),
          classpath,
          true);
    }

    return classpath;
  }

  // visible for tests
  static boolean isModernJLineArtifact(final Artifact artifact) {
    return artifact != null && ORG_JLINE_GROUP.equals(artifact.getGroupId());
  }

  /**
   * Finds {@code org.jline} dependencies declared in the project POM ({@code <dependencies>} first,
   * then {@code <dependencyManagement>}).
   */
  // visible for tests
  List<Dependency> findJLineDependenciesFromPom() {
    Map<String, Dependency> byArtifactId = new LinkedHashMap<>();
    if (project != null) {
      collectJLineDependenciesFromPom(project.getDependencies(), byArtifactId);
      if (project.getDependencyManagement() != null) {
        collectJLineDependenciesFromPom(
            project.getDependencyManagement().getDependencies(), byArtifactId);
      }
    }
    return new ArrayList<>(byArtifactId.values());
  }

  private static void collectJLineDependenciesFromPom(
      List<Dependency> deps, Map<String, Dependency> byArtifactId) {
    if (deps == null) {
      return;
    }
    for (Dependency dep : deps) {
      if (ORG_JLINE_GROUP.equals(dep.getGroupId())
          && StringUtils.isNotEmpty(dep.getArtifactId())
          && StringUtils.isNotEmpty(dep.getVersion())) {
        byArtifactId.putIfAbsent(dep.getArtifactId(), dep);
      }
    }
  }

  /**
   * Computes JLine artifact overrides for Scala 3 when {@code jlineVersion} or POM {@code
   * org.jline} dependencies are specified. Returns an empty list when transitive JLine artifacts
   * from the Scala 3 compiler/REPL should be used as-is.
   */
  // visible for tests
  static List<BasicArtifact> computeScala3JLineOverrides(
      final Set<Artifact> transitiveArtifacts,
      final String explicitJLineVersion,
      final List<Dependency> pomJLineDeps) {
    List<BasicArtifact> overrides = new ArrayList<>();
    String trimmedExplicit =
        StringUtils.isNotEmpty(explicitJLineVersion) ? explicitJLineVersion.trim() : null;

    List<String> transitiveJLineArtifactIds = new ArrayList<>();
    for (Artifact artifact : transitiveArtifacts) {
      if (isModernJLineArtifact(artifact)
          && !transitiveJLineArtifactIds.contains(artifact.getArtifactId())) {
        transitiveJLineArtifactIds.add(artifact.getArtifactId());
      }
    }

    if (trimmedExplicit != null) {
      if (transitiveJLineArtifactIds.isEmpty()) {
        overrides.add(basicArtifact(ORG_JLINE_GROUP, JLINE, trimmedExplicit));
      } else {
        for (String artifactId : transitiveJLineArtifactIds) {
          overrides.add(basicArtifact(ORG_JLINE_GROUP, artifactId, trimmedExplicit));
        }
      }
      return overrides;
    }

    if (pomJLineDeps == null || pomJLineDeps.isEmpty()) {
      return overrides;
    }

    Map<String, String> pomVersionsByArtifactId = new LinkedHashMap<>();
    String defaultPomVersion = null;
    for (Dependency dep : pomJLineDeps) {
      pomVersionsByArtifactId.putIfAbsent(dep.getArtifactId(), dep.getVersion());
      if (defaultPomVersion == null) {
        defaultPomVersion = dep.getVersion();
      }
    }

    if (pomVersionsByArtifactId.containsKey(JLINE)) {
      overrides.add(basicArtifact(ORG_JLINE_GROUP, JLINE, pomVersionsByArtifactId.get(JLINE)));
      return overrides;
    }

    Set<String> resolvedArtifactIds = new LinkedHashSet<>();
    for (String artifactId : transitiveJLineArtifactIds) {
      String version = pomVersionsByArtifactId.getOrDefault(artifactId, defaultPomVersion);
      overrides.add(basicArtifact(ORG_JLINE_GROUP, artifactId, version));
      resolvedArtifactIds.add(artifactId);
    }
    for (Map.Entry<String, String> entry : pomVersionsByArtifactId.entrySet()) {
      if (resolvedArtifactIds.add(entry.getKey())) {
        overrides.add(basicArtifact(ORG_JLINE_GROUP, entry.getKey(), entry.getValue()));
      }
    }
    return overrides;
  }

  private static BasicArtifact basicArtifact(String groupId, String artifactId, String version) {
    BasicArtifact artifact = new BasicArtifact();
    artifact.groupId = groupId;
    artifact.artifactId = artifactId;
    artifact.version = version;
    return artifact;
  }

  /**
   * Construct the Classpath defined by the project and plugin settings.
   *
   * <p>This should include the following entities.
   *
   * <ul>
   *   <li>Scala Compiler, as defined by {@link ScalaMojoSupport#addCompilerToClasspath}.
   *   <li>Library Classpath, as defined by {@link ScalaMojoSupport#addLibraryToClasspath}.
   *   <li>Test Classpath, if {@link #useTestClasspath} is {@code true}.
   *   <li>Runtime Classpath, if {@link #useRuntimeClasspath} is {@code true}.
   * </ul>
   *
   * @return A {@link Set} of {@link String} defining the classpath for the project and plugin
   *     settings.
   * @throws {@link Exception} for many reasons, mostly relating to ad-hoc dependency resolution.
   */
  private Set<File> setupProjectClasspaths() throws Exception {
    final Set<File> classpath = new TreeSet<>();

    super.addCompilerToClasspath(classpath);
    super.addLibraryToClasspath(classpath);

    if (this.useTestClasspath) {
      for (String s : super.project.getTestClasspathElements()) {
        classpath.add(new File(s));
      }
    }

    if (this.useRuntimeClasspath) {
      for (String s : super.project.getRuntimeClasspathElements()) {
        classpath.add(new File(s));
      }
    }

    return classpath;
  }

  /**
   * Construct the Classpath for any additional dependencies that are needed to run the Scala
   * console.
   *
   * <p>This should include the following entities.
   *
   * <ul>
   *   <li>Jline, used for readline like features in the REPL.
   * </ul>
   *
   * @param scalaVersion the version of the Scala Compiler/Library we are using for this execution.
   * @return A {@link Set} of {@link String} of the classpath as defined by
   * @throws {@link Exception} for many reasons, mostly relating to ad-hoc dependency resolution.
   */
  private Set<File> setupConsoleClasspaths(final VersionNumber scalaVersion) throws Exception {
    final Set<File> classpath = new TreeSet<File>();
    Artifact a = this.resolveJLine(this.fallbackJLine(scalaVersion));
    addToClasspath(
        a.getGroupId(), a.getArtifactId(), a.getVersion(), a.getClassifier(), classpath, true);

    return classpath;
  }

  /**
   * Attempt to resolve JLine against the Scala Compiler's dependency tree.
   *
   * <p>This allows us to not have to worry about manually keeping the JLine dependency synchronized
   * with the Scala REPL, which is likely to cause binary compatibility errors. If, for some reason,
   * we are unable to resolve this dependency using the Compiler's dependency tree, we fallback to a
   * set of hard-coded defaults that will <em>usually</em> work, but will not always work.
   *
   * <p>If the dynamic approach to finding the JLine dependency proves stable, we may drop the
   * fallback in the future.
   *
   * @param defaultFallback returned if we are unable to resolve JLine against the Scala Compiler's
   *     dependency tree.
   * @return an {@link Artifact} to provide to the runtime of the Scala console conforming the
   *     JLine.
   */
  private Artifact resolveJLine(final Artifact defaultFallback) throws Exception {
    final Set<Artifact> compilerDeps = findScalaContext().findCompilerAndDependencies();
    for (final Artifact a : compilerDeps) {
      if (filterForJline(a)) {
        return a;
      }
    }

    getLog()
        .warn(
            "Unable to determine the required Jline dependency from the POM. Falling back to hard-coded defaults.");
    getLog()
        .warn(
            "If you get an InvocationTargetException, then this probably means we guessed the wrong version for JLine");
    super.getLog().warn(String.format("Guessed JLine: %s", defaultFallback.toString()));

    return defaultFallback;
  }

  /**
   * Helper function to filter a collection of {@link Artifact} for JLine.
   *
   * <p>Since different versions of the Scala Compiler were using different artifacts for JLine,
   * things are a bit tricky here. Any {@link Artifact} to have an artifact id equal to {@code
   * "jline"} and a group id equal to <em>either</em> {@code "jline"} or {@code "org.scala-lang"}
   * will yield {@code true}. The latter group id corresponds to a fork of JLine that is not being
   * used anymore.
   *
   * @param artifact the {@link Artifact} to check to see if it is viable JLine candidate.
   */
  private boolean filterForJline(final Artifact artifact) {
    final String artifactId = artifact.getArtifactId();
    final String groupId = artifact.getGroupId();

    return artifactId.equals(ScalaConsoleMojo.JLINE) && groupId.equals(ScalaConsoleMojo.JLINE);
  }

  /**
   * Hard coded fallback values for JLine. This used to be the only way we resolve JLine, but
   * required manually upkeep to avoid binary comparability errors.
   *
   * <p>You should favor {@link #resolveJLine} only using this for a fallback default.
   *
   * <p>Current mapping is as follows.
   *
   * <ul>
   *   <li>Scala 2.12.0-M4 and after, jline:jline:2.14.1:jar
   *   <li>After Scala 2.11.0 through Scala 2.12.0-M3, jline:jline:2.12:jar
   *   <li>After Scala 2.9.0 before Scala 2.11.0, org.scala-lang:jline:SCALA-VERSION:jar
   *   <li>Before Scala 2.9.0, jline:jline:0.9.94:jar
   * </ul>
   *
   * @param scalaVersion the version of the Scala Compiler/Library we are using for this execution.
   * @return a fallback {@link Artifact} which we <em>hope</em> will work with the Scala REPL.
   */
  private Artifact fallbackJLine(final VersionNumber scalaVersion) {
    // https://github.com/scala/scala/blob/365ac035a863a666f86151371db77c6d401e88a2/versions.properties#L29
    final VersionNumber scala2_12_0M4 = new VersionNumber("2.12.0-M4");
    final VersionNumber scala2_11_0 = new VersionNumber("2.11.0");
    final VersionNumber scala2_9_0 = new VersionNumber("2.9.0");

    if (scalaVersion.major == 3) {
      return super.factory.createArtifact(
          "org.jline", ScalaConsoleMojo.JLINE, "3.19.0", "", MavenArtifactResolver.JAR);
    } else if (scala2_12_0M4.compareTo(scalaVersion) <= 0) {
      return super.factory.createArtifact(
          ScalaConsoleMojo.JLINE, ScalaConsoleMojo.JLINE, "2.14.1", "", MavenArtifactResolver.JAR);
    } else if (scala2_11_0.compareTo(scalaVersion) <= 0) {
      return super.factory.createArtifact(
          ScalaConsoleMojo.JLINE, ScalaConsoleMojo.JLINE, "2.12", "", MavenArtifactResolver.JAR);
    } else if (scala2_9_0.compareTo(scalaVersion) <= 0) {
      return super.factory.createArtifact(
          ScalaConsoleMojo.SCALA_ORG_GROUP,
          ScalaConsoleMojo.JLINE,
          scalaVersion.toString(),
          "",
          MavenArtifactResolver.JAR);
    } else {
      return super.factory.createArtifact(
          ScalaConsoleMojo.JLINE, ScalaConsoleMojo.JLINE, "0.9.94", "", MavenArtifactResolver.JAR);
    }
  }
}
