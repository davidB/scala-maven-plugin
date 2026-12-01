/*
 * This is free and unencumbered software released into the public domain.
 * See UNLICENSE.
 */
package scala_maven;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.apache.maven.model.Plugin;
import org.apache.maven.model.PluginExecution;
import org.codehaus.plexus.util.StringUtils;
import org.codehaus.plexus.util.xml.Xpp3Dom;

/**
 * The Java release / source / target versions used to compile a module, and how to read them from
 * the maven-compiler-plugin configuration.
 *
 * <p>In a mixed Java/Scala module, the incremental compiler compiles the Java sources, and
 * maven-compiler-plugin then finds them up to date, at least on incremental rebuilds. Options set
 * in the maven-compiler-plugin configuration (rather than with the {@code maven.compiler.*}
 * properties) would otherwise be silently ignored for those Java sources, and for the Scala ones
 * (issue #823).
 */
final class JavaVersionOptions {

  static final String MAVEN_COMPILER_PLUGIN_KEY = "org.apache.maven.plugins:maven-compiler-plugin";

  static final String PROPERTY_PREFIX = "maven.compiler.";

  static final JavaVersionOptions EMPTY = new JavaVersionOptions(null, null, null);

  final String release;
  final String source;
  final String target;

  JavaVersionOptions(String release, String source, String target) {
    this.release = StringUtils.isEmpty(release) ? null : release.trim();
    this.source = StringUtils.isEmpty(source) ? null : source.trim();
    this.target = StringUtils.isEmpty(target) ? null : target.trim();
  }

  boolean isEmpty() {
    return release == null && source == null && target == null;
  }

  /** Values of this, completed with the ones of {@code fallback} for those not set. */
  JavaVersionOptions orElse(JavaVersionOptions fallback) {
    return new JavaVersionOptions(
        release != null ? release : fallback.release,
        source != null ? source : fallback.source,
        target != null ? target : fallback.target);
  }

  /**
   * Describes the options that are set in both this (scala-maven-plugin's) and {@code other}
   * (maven-compiler-plugin's) but differ, e.g. {@code release 11 vs 17}, or an empty list if they
   * agree.
   */
  List<String> conflictsWith(JavaVersionOptions other) {
    List<String> conflicts = new ArrayList<>();
    addConflict(conflicts, "release", release, other.release);
    addConflict(conflicts, "source", source, other.source);
    addConflict(conflicts, "target", target, other.target);
    return conflicts;
  }

  private static void addConflict(List<String> conflicts, String name, String mine, String theirs) {
    if (mine != null
        && theirs != null
        && !Objects.equals(normalizeVersion(mine), normalizeVersion(theirs))) {
      conflicts.add(name + " " + mine + " vs " + theirs);
    }
  }

  /** {@code 1.8} and {@code 8} are the same version for javac. */
  private static String normalizeVersion(String version) {
    return version.startsWith("1.") ? version.substring(2) : version;
  }

  /**
   * The release / source / target that maven-compiler-plugin's {@code goal} (compile or
   * testCompile) uses: its configuration, from the executions running that goal first, then from
   * the plugin level, else the {@code maven.compiler.*} properties. For testCompile, {@code
   * testRelease} / {@code testSource} / {@code testTarget} take precedence, as they do in
   * maven-compiler-plugin.
   *
   * @param plugin maven-compiler-plugin as declared in the project's build, or null
   * @param properties resolves a property the way Maven does for plugin parameters
   */
  static JavaVersionOptions usedByMavenCompilerPlugin(
      Plugin plugin, String goal, Function<String, String> properties) {
    List<Xpp3Dom> configurations = new ArrayList<>();
    if (plugin != null) {
      for (PluginExecution execution : plugin.getExecutions()) {
        if (execution.getGoals().contains(goal)
            && execution.getConfiguration() instanceof Xpp3Dom) {
          configurations.add((Xpp3Dom) execution.getConfiguration());
        }
      }
      if (plugin.getConfiguration() instanceof Xpp3Dom) {
        configurations.add((Xpp3Dom) plugin.getConfiguration());
      }
    }

    JavaVersionOptions options = EMPTY;
    if ("testCompile".equals(goal)) {
      options = read(configurations, properties, "testRelease", "testSource", "testTarget");
    }
    return options.orElse(read(configurations, properties, "release", "source", "target"));
  }

  private static JavaVersionOptions read(
      List<Xpp3Dom> configurations,
      Function<String, String> properties,
      String release,
      String source,
      String target) {
    JavaVersionOptions options = EMPTY;
    for (Xpp3Dom configuration : configurations) {
      options = options.orElse(read(configuration, release, source, target));
    }
    return options.orElse(
        new JavaVersionOptions(
            properties.apply(PROPERTY_PREFIX + release),
            properties.apply(PROPERTY_PREFIX + source),
            properties.apply(PROPERTY_PREFIX + target)));
  }

  private static JavaVersionOptions read(
      Xpp3Dom configuration, String release, String source, String target) {
    return new JavaVersionOptions(
        value(configuration, release), value(configuration, source), value(configuration, target));
  }

  private static String value(Xpp3Dom configuration, String name) {
    Xpp3Dom child = configuration.getChild(name);
    if (child == null) {
      return null;
    }
    String value = child.getValue();
    // a value that is still an expression references a property that is not defined
    return value == null || value.contains("${") ? null : value;
  }

  @Override
  public String toString() {
    return "release=" + release + ", source=" + source + ", target=" + target;
  }
}
