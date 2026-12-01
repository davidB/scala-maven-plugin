/*
 * This is free and unencumbered software released into the public domain.
 * See UNLICENSE.
 */
package scala_maven;

import static java.util.Collections.emptyList;
import static java.util.Collections.singletonList;
import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.apache.maven.model.Plugin;
import org.apache.maven.model.PluginExecution;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.junit.Test;

public class JavaVersionOptionsTest {

  private static Xpp3Dom configuration(String... nameValues) {
    Xpp3Dom configuration = new Xpp3Dom("configuration");
    for (int i = 0; i < nameValues.length; i += 2) {
      Xpp3Dom child = new Xpp3Dom(nameValues[i]);
      child.setValue(nameValues[i + 1]);
      configuration.addChild(child);
    }
    return configuration;
  }

  private static PluginExecution execution(String goal, Xpp3Dom configuration) {
    PluginExecution execution = new PluginExecution();
    execution.setId("default-" + goal);
    execution.setGoals(singletonList(goal));
    execution.setConfiguration(configuration);
    return execution;
  }

  private static Plugin plugin(Xpp3Dom configuration, PluginExecution... executions) {
    Plugin plugin = new Plugin();
    plugin.setGroupId("org.apache.maven.plugins");
    plugin.setArtifactId("maven-compiler-plugin");
    plugin.setConfiguration(configuration);
    plugin.setExecutions(Arrays.asList(executions));
    return plugin;
  }

  private static JavaVersionOptions used(
      Plugin plugin, String goal, Map<String, String> properties) {
    return JavaVersionOptions.usedByMavenCompilerPlugin(plugin, goal, properties::get);
  }

  private static JavaVersionOptions used(Plugin plugin, String goal) {
    return used(plugin, goal, new HashMap<>());
  }

  @Test
  public void no_compiler_plugin_uses_properties() {
    Map<String, String> properties = new HashMap<>();
    properties.put("maven.compiler.release", "17");
    JavaVersionOptions options = used(null, "compile", properties);
    assertEquals("17", options.release);
    assertNull(options.source);
    assertNull(options.target);
  }

  @Test
  public void plugin_configuration_overrides_properties() {
    Map<String, String> properties = new HashMap<>();
    properties.put("maven.compiler.release", "11");
    properties.put("maven.compiler.target", "1.8");
    JavaVersionOptions options =
        used(plugin(configuration("release", "17")), "compile", properties);
    assertEquals("17", options.release);
    assertEquals("1.8", options.target);
  }

  @Test
  public void execution_configuration_overrides_plugin_configuration() {
    Plugin plugin =
        plugin(
            configuration("release", "11", "source", "11"),
            execution("compile", configuration("release", "17")),
            execution("testCompile", configuration("release", "21")));
    JavaVersionOptions options = used(plugin, "compile");
    assertEquals("17", options.release);
    assertEquals("11", options.source);
  }

  @Test
  public void test_options_take_precedence_for_testCompile() {
    Map<String, String> properties = new HashMap<>();
    properties.put("maven.compiler.testTarget", "21");
    Plugin plugin =
        plugin(
            configuration("release", "11", "testRelease", "17", "target", "11"),
            execution("testCompile", configuration("release", "8")));
    JavaVersionOptions test = used(plugin, "testCompile", properties);
    // plugin level testRelease beats execution level release, like in maven-compiler-plugin
    assertEquals("17", test.release);
    assertEquals("21", test.target);

    JavaVersionOptions main = used(plugin, "compile", properties);
    assertEquals("11", main.release);
    assertEquals("11", main.target);
  }

  @Test
  public void unresolved_expressions_are_ignored() {
    JavaVersionOptions options =
        used(plugin(configuration("release", "${undefined.property}")), "compile");
    assertTrue(options.isEmpty());
  }

  @Test
  public void explicit_options_win_and_are_completed() {
    JavaVersionOptions explicit = new JavaVersionOptions("11", null, null);
    JavaVersionOptions compilerPlugin = new JavaVersionOptions("17", "17", null);
    JavaVersionOptions options = explicit.orElse(compilerPlugin);
    assertEquals("11", options.release);
    assertEquals("17", options.source);
    assertEquals(singletonList("release 11 vs 17"), explicit.conflictsWith(compilerPlugin));
  }

  @Test
  public void equivalent_versions_do_not_conflict() {
    assertEquals(
        emptyList(),
        new JavaVersionOptions(null, "1.8", "8")
            .conflictsWith(new JavaVersionOptions("11", "8", "1.8")));
  }
}
