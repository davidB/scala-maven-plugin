/*
 * This is free and unencumbered software released into the public domain.
 * See UNLICENSE.
 */
package scala_maven;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.DependencyManagement;
import org.apache.maven.project.MavenProject;
import org.apache.maven.toolchain.Toolchain;
import org.junit.Test;
import scala_maven_dependency.ArtifactIds;
import scala_maven_dependency.ArtifactIds4Scala2;
import scala_maven_dependency.ArtifactIds4Scala3;
import scala_maven_dependency.Context;

public class ScalaConsoleMojoTest {

  private static Artifact artifact(String groupId, String artifactId, String version) {
    DefaultArtifact a =
        new DefaultArtifact(
            groupId, artifactId, version, "compile", "jar", "", new DefaultArtifactHandler("jar"));
    a.setFile(new File("/repo/" + groupId + "/" + artifactId + "-" + version + ".jar"));
    return a;
  }

  private static Dependency dependency(String groupId, String artifactId, String version) {
    Dependency dep = new Dependency();
    dep.setGroupId(groupId);
    dep.setArtifactId(artifactId);
    dep.setVersion(version);
    return dep;
  }

  private static void setField(Object target, String name, Object value) throws Exception {
    Field f = ScalaConsoleMojo.class.getDeclaredField(name);
    f.setAccessible(true);
    f.set(target, value);
  }

  private static final class StubContext implements Context {
    private final VersionNumber version;
    private final ArtifactIds aids;
    private final Set<Artifact> library;
    private final Set<Artifact> compiler;
    private final Set<Artifact> repl;

    StubContext(
        String version,
        ArtifactIds aids,
        Set<Artifact> library,
        Set<Artifact> compiler,
        Set<Artifact> repl) {
      this.version = new VersionNumber(version);
      this.aids = aids;
      this.library = library;
      this.compiler = compiler;
      this.repl = repl;
    }

    @Override
    public boolean hasInDistro(Artifact artifact) {
      return false;
    }

    @Override
    public VersionNumber version() {
      return version;
    }

    @Override
    public VersionNumber versionCompat() {
      return version;
    }

    @Override
    public Set<Artifact> findLibraryAndDependencies() {
      return library;
    }

    @Override
    public Set<Artifact> findCompilerAndDependencies() {
      return compiler;
    }

    @Override
    public Set<Artifact> findScalaDocAndDependencies() {
      return Collections.emptySet();
    }

    @Override
    public Set<Artifact> findReplAndDependencies() {
      return repl;
    }

    @Override
    public String compilerMainClassName(String override, boolean useFsc) throws Exception {
      return override == null || override.isEmpty() ? aids.compilerMainClassName(useFsc) : override;
    }

    @Override
    public String compilerDriverClassName() throws Exception {
      return aids.compilerDriverClassName();
    }

    @Override
    public String consoleMainClassName(String override) throws Exception {
      return override == null || override.isEmpty() ? aids.consoleMainClassName() : override;
    }

    @Override
    public String apidocMainClassName(String override) throws Exception {
      return override == null || override.isEmpty() ? aids.apidocMainClassName() : override;
    }
  }

  private static final class TestableScalaConsoleMojo extends ScalaConsoleMojo {
    final List<String> addedArtifacts = new ArrayList<>();

    void setContext(Context context) {
      this.scalaContext = context;
    }

    void setProject(MavenProject project) {
      this.project = project;
    }

    @Override
    protected Toolchain getToolchain() {
      return null;
    }

    @Override
    protected void addToClasspath(
        String groupId,
        String artifactId,
        String version,
        String classifier,
        Set<File> classpath,
        boolean addDependencies) {
      String coords = groupId + ":" + artifactId + ":" + version;
      addedArtifacts.add(coords);
      classpath.add(new File("/repo/" + groupId + "/" + artifactId + "-" + version + ".jar"));
    }
  }

  @Test
  public void scala3_default_main_class_is_dotty_repl_main() throws Exception {
    ScalaConsoleMojo mojo = new ScalaConsoleMojo();
    Field mainConsoleField = ScalaConsoleMojo.class.getDeclaredField("mainConsole");
    mainConsoleField.setAccessible(true);
    String defaultMainConsole = (String) mainConsoleField.get(mojo);
    assertNull("mainConsole must not hardcode Scala 2 MainGenericRunner", defaultMainConsole);

    for (String v : Arrays.asList("3.5.0", "3.9.0", "3.10.1")) {
      ArtifactIds aids = new ArtifactIds4Scala3(new VersionNumber(v));
      Context ctx =
          new StubContext(
              v, aids, Collections.emptySet(), Collections.emptySet(), Collections.emptySet());
      assertEquals("dotty.tools.repl.Main", ctx.consoleMainClassName(defaultMainConsole));
    }

    // Scala 2 continues to default to MainGenericRunner
    Context scala2Ctx =
        new StubContext(
            "2.13.16",
            new ArtifactIds4Scala2(),
            Collections.emptySet(),
            Collections.emptySet(),
            Collections.emptySet());
    assertEquals(
        "scala.tools.nsc.MainGenericRunner", scala2Ctx.consoleMainClassName(defaultMainConsole));
  }

  @Test
  public void scala3_8_and_later_requires_scala3_repl_artifact() throws Exception {
    assertNull(new ArtifactIds4Scala2().scalaReplArtifactId());
    assertNull(new ArtifactIds4Scala3(new VersionNumber("3.5.0")).scalaReplArtifactId());
    assertNull(new ArtifactIds4Scala3(new VersionNumber("3.7.4")).scalaReplArtifactId());
    assertEquals(
        "scala3-repl_3",
        new ArtifactIds4Scala3(new VersionNumber("3.8.0-RC1")).scalaReplArtifactId());
    assertEquals(
        "scala3-repl_3", new ArtifactIds4Scala3(new VersionNumber("3.8.0")).scalaReplArtifactId());
    assertEquals(
        "scala3-repl_3", new ArtifactIds4Scala3(new VersionNumber("3.9.0")).scalaReplArtifactId());
    assertEquals(
        "scala3-repl_3", new ArtifactIds4Scala3(new VersionNumber("3.10.1")).scalaReplArtifactId());
  }

  @Test
  public void scala3_uses_transitive_jline_without_falling_back_to_3_19_0() throws Exception {
    Set<Artifact> lib =
        Collections.singleton(artifact("org.scala-lang", "scala3-library_3", "3.10.1"));
    Set<Artifact> compiler =
        Collections.singleton(artifact("org.scala-lang", "scala3-compiler_3", "3.10.1"));
    Set<Artifact> repl =
        new LinkedHashSet<>(
            Arrays.asList(
                artifact("org.scala-lang", "scala3-repl_3", "3.10.1"),
                artifact("org.jline", "jline-reader", "4.4.8"),
                artifact("org.jline", "jline-terminal", "4.4.8"),
                artifact("org.jline", "jline-terminal-jni", "4.4.8")));

    Context ctx =
        new StubContext(
            "3.10.1", new ArtifactIds4Scala3(new VersionNumber("3.10.1")), lib, compiler, repl);
    TestableScalaConsoleMojo mojo = new TestableScalaConsoleMojo();
    mojo.setContext(ctx);
    mojo.setProject(new MavenProject());

    Set<File> toolClasspath = mojo.getToolClasspathFiles();

    assertTrue("must not fall back to org.jline:jline:3.19.0", mojo.addedArtifacts.isEmpty());
    assertTrue(toolClasspath.contains(new File("/repo/org.scala-lang/scala3-repl_3-3.10.1.jar")));
    assertTrue(toolClasspath.contains(new File("/repo/org.jline/jline-reader-4.4.8.jar")));
    assertTrue(toolClasspath.contains(new File("/repo/org.jline/jline-terminal-4.4.8.jar")));
    assertTrue(toolClasspath.contains(new File("/repo/org.jline/jline-terminal-jni-4.4.8.jar")));
  }

  @Test
  public void scala3_picks_jline_version_from_pom_dependencies_and_replaces_transitive()
      throws Exception {
    Set<Artifact> lib =
        Collections.singleton(artifact("org.scala-lang", "scala3-library_3", "3.9.0"));
    Set<Artifact> compiler =
        Collections.singleton(artifact("org.scala-lang", "scala3-compiler_3", "3.9.0"));
    Set<Artifact> repl =
        new LinkedHashSet<>(
            Arrays.asList(
                artifact("org.scala-lang", "scala3-repl_3", "3.9.0"),
                artifact("org.jline", "jline-reader", "4.0.14"),
                artifact("org.jline", "jline-terminal", "4.0.14"),
                artifact("org.jline", "jline-terminal-jni", "4.0.14")));

    MavenProject project = new MavenProject();
    DependencyManagement dm = new DependencyManagement();
    dm.addDependency(dependency("org.jline", "jline-reader", "4.4.8"));
    project.getModel().setDependencyManagement(dm);

    Context ctx =
        new StubContext(
            "3.9.0", new ArtifactIds4Scala3(new VersionNumber("3.9.0")), lib, compiler, repl);
    TestableScalaConsoleMojo mojo = new TestableScalaConsoleMojo();
    mojo.setContext(ctx);
    mojo.setProject(project);

    Set<File> toolClasspath = mojo.getToolClasspathFiles();

    assertFalse(
        "transitive jline 4.0.14 must be excluded when overridden by POM",
        toolClasspath.contains(new File("/repo/org.jline/jline-reader-4.0.14.jar")));
    assertFalse(toolClasspath.contains(new File("/repo/org.jline/jline-terminal-4.0.14.jar")));
    assertEquals(
        Arrays.asList(
            "org.jline:jline-reader:4.4.8",
            "org.jline:jline-terminal:4.4.8",
            "org.jline:jline-terminal-jni:4.4.8"),
        mojo.addedArtifacts);
    assertTrue(toolClasspath.contains(new File("/repo/org.jline/jline-reader-4.4.8.jar")));
    assertTrue(toolClasspath.contains(new File("/repo/org.jline/jline-terminal-4.4.8.jar")));
    assertTrue(toolClasspath.contains(new File("/repo/org.jline/jline-terminal-jni-4.4.8.jar")));
  }

  @Test
  public void scala3_explicit_jline_version_overrides_pom_and_transitive() throws Exception {
    Set<Artifact> lib =
        Collections.singleton(artifact("org.scala-lang", "scala3-library_3", "3.5.0"));
    Set<Artifact> compiler =
        new LinkedHashSet<>(
            Arrays.asList(
                artifact("org.scala-lang", "scala3-compiler_3", "3.5.0"),
                artifact("org.jline", "jline-reader", "3.25.1"),
                artifact("org.jline", "jline-terminal", "3.25.1")));

    MavenProject project = new MavenProject();
    project.getModel().addDependency(dependency("org.jline", "jline-reader", "3.27.1"));

    Context ctx =
        new StubContext(
            "3.5.0",
            new ArtifactIds4Scala3(new VersionNumber("3.5.0")),
            lib,
            compiler,
            Collections.emptySet());
    TestableScalaConsoleMojo mojo = new TestableScalaConsoleMojo();
    mojo.setContext(ctx);
    mojo.setProject(project);
    setField(mojo, "jlineVersion", "3.29.0");

    Set<File> toolClasspath = mojo.getToolClasspathFiles();

    assertFalse(toolClasspath.contains(new File("/repo/org.jline/jline-reader-3.25.1.jar")));
    assertEquals(
        Arrays.asList("org.jline:jline-reader:3.29.0", "org.jline:jline-terminal:3.29.0"),
        mojo.addedArtifacts);
    assertTrue(toolClasspath.contains(new File("/repo/org.jline/jline-reader-3.29.0.jar")));
    assertTrue(toolClasspath.contains(new File("/repo/org.jline/jline-terminal-3.29.0.jar")));
  }

  @Test
  public void scala2_tool_classpath_delegates_unchanged() throws Exception {
    Set<Artifact> lib =
        Collections.singleton(artifact("org.scala-lang", "scala-library", "2.13.16"));
    Set<Artifact> compiler =
        new LinkedHashSet<>(
            Arrays.asList(
                artifact("org.scala-lang", "scala-compiler", "2.13.16"),
                artifact("org.jline", "jline", "3.27.1")));

    Context ctx =
        new StubContext("2.13.16", new ArtifactIds4Scala2(), lib, compiler, Collections.emptySet());
    TestableScalaConsoleMojo mojo = new TestableScalaConsoleMojo();
    mojo.setContext(ctx);
    mojo.setProject(new MavenProject());
    setField(mojo, "jlineVersion", "4.4.8");

    Set<File> toolClasspath = mojo.getToolClasspathFiles();

    assertTrue(
        "Scala 2 flow must not apply Scala 3 jlineVersion override", mojo.addedArtifacts.isEmpty());
    assertTrue(toolClasspath.contains(new File("/repo/org.jline/jline-3.27.1.jar")));
  }

  @Test
  public void scala3_console_builds_forked_jvm_command_when_fork_enabled() throws Exception {
    Set<Artifact> lib =
        Collections.singleton(artifact("org.scala-lang", "scala3-library_3", "3.10.1"));
    Set<Artifact> compiler =
        Collections.singleton(artifact("org.scala-lang", "scala3-compiler_3", "3.10.1"));
    Set<Artifact> repl =
        new LinkedHashSet<>(
            Arrays.asList(
                artifact("org.scala-lang", "scala3-repl_3", "3.10.1"),
                artifact("org.jline", "jline-reader", "4.4.8")));

    VersionNumber v3 = new VersionNumber("3.10.1");
    Context ctx = new StubContext("3.10.1", new ArtifactIds4Scala3(v3), lib, compiler, repl);
    TestableScalaConsoleMojo mojo = new TestableScalaConsoleMojo();
    mojo.setContext(ctx);
    mojo.setProject(new MavenProject());
    mojo.scalaVersion = "3.10.1";
    mojo.jvmArgs = new String[] {"-Xmx512m"};

    assertTrue("fork should default to true", mojo.fork);
    List<String> cmd = mojo.buildScala3ForkedCommand(ctx, v3);

    assertTrue(cmd.contains("-Xmx512m"));
    assertTrue(cmd.contains("-classpath"));
    int cpIdx = cmd.indexOf("-classpath");
    assertTrue(cmd.get(cpIdx + 1).contains("scala3-repl_3-3.10.1.jar"));
    assertTrue(cmd.get(cpIdx + 1).contains("jline-reader-4.4.8.jar"));
    assertTrue(cmd.contains("dotty.tools.repl.Main"));
    assertTrue(cmd.contains("-cp"));
  }
}
