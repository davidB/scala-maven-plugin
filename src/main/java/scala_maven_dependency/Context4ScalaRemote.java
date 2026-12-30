/*
 * This is free and unencumbered software released into the public domain.
 * See UNLICENSE.
 */
package scala_maven_dependency;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.versioning.ComparableVersion;
import scala_maven.MavenArtifactResolver;
import scala_maven.VersionNumber;

public class Context4ScalaRemote extends ContextBase implements Context {
  private final String scalaOrganization;
  private final MavenArtifactResolver mavenArtifactResolver;

  public Context4ScalaRemote(
      VersionNumber scalaVersion,
      VersionNumber scalaCompatVersion,
      ArtifactIds aids,
      String scalaOrganization,
      MavenArtifactResolver mavenArtifactResolver) {
    super(scalaVersion, scalaCompatVersion, aids);
    this.scalaOrganization = scalaOrganization;
    this.mavenArtifactResolver = mavenArtifactResolver;
  }

  @Override
  public boolean hasInDistro(Artifact artifact) throws Exception {
    return scalaOrganization.equalsIgnoreCase(artifact.getGroupId())
        && aids.scalaDistroArtifactIds().contains(artifact.getArtifactId());
  }

  @Override
  public Set<Artifact> findLibraryAndDependencies() throws Exception {
    return mavenArtifactResolver.getJarAndDependencies(
        scalaOrganization, aids.scalaLibraryArtifactId(), scalaVersion.toString(), null);
  }

  @Override
  public Set<Artifact> findCompilerAndDependencies() throws Exception {
    return mavenArtifactResolver.getJarAndDependencies(
        scalaOrganization, aids.scalaCompilerArtifactId(), scalaVersion.toString(), null);
  }

  @Override
  public Set<Artifact> findScalaDocAndDependencies() throws Exception {
    Set<Artifact> scaladocAndDependencies = Collections.emptySet();
    if (aids.scalaDocArtifactId() != null) {
      scaladocAndDependencies =
          fixJacksonAnnotationsVersion(
              mavenArtifactResolver.getJarAndDependencies(
                  scalaOrganization, aids.scalaDocArtifactId(), scalaVersion.toString(), null));
    }

    return scaladocAndDependencies;
  }

  @Override
  public Set<Artifact> findReplAndDependencies() throws Exception {
    if (aids.scalaReplArtifactId() != null) {
      return mavenArtifactResolver.getJarAndDependencies(
          scalaOrganization, aids.scalaReplArtifactId(), scalaVersion.toString(), null);
    }
    return Collections.emptySet();
  }

  private static final String JACKSON3_GROUP_ID = "tools.jackson.core";
  private static final String JACKSON_DATABIND_ARTIFACT_ID = "jackson-databind";
  private static final String JACKSON_ANNOTATIONS_GROUP_ID = "com.fasterxml.jackson.core";
  private static final String JACKSON_ANNOTATIONS_ARTIFACT_ID = "jackson-annotations";

  /**
   * Workaround for https://github.com/scala/scala3/issues/27222: from Scala 3.8.4, the published
   * scaladoc_3 POM depends on Jackson 3, but Maven's nearest-wins conflict resolution picks the
   * older jackson-annotations declared by liqp, and scaladoc crashes with NoClassDefFoundError. If
   * Jackson 3 is on the classpath, make sure jackson-annotations is at least the version it
   * requires. This is a no-op once the versions are consistent.
   */
  private Set<Artifact> fixJacksonAnnotationsVersion(Set<Artifact> artifacts) {
    Optional<Artifact> jackson3Databind =
        find(artifacts, JACKSON3_GROUP_ID, JACKSON_DATABIND_ARTIFACT_ID);
    Optional<Artifact> annotations =
        find(artifacts, JACKSON_ANNOTATIONS_GROUP_ID, JACKSON_ANNOTATIONS_ARTIFACT_ID);
    if (!jackson3Databind.isPresent() || !annotations.isPresent()) {
      return artifacts;
    }

    Optional<Artifact> requiredAnnotations =
        find(
            mavenArtifactResolver.getJarAndDependencies(
                JACKSON3_GROUP_ID,
                JACKSON_DATABIND_ARTIFACT_ID,
                jackson3Databind.get().getVersion(),
                null),
            JACKSON_ANNOTATIONS_GROUP_ID,
            JACKSON_ANNOTATIONS_ARTIFACT_ID);
    if (!requiredAnnotations.isPresent()
        || new ComparableVersion(annotations.get().getVersion())
                .compareTo(new ComparableVersion(requiredAnnotations.get().getVersion()))
            >= 0) {
      return artifacts;
    }

    Set<Artifact> fixed = new LinkedHashSet<>(artifacts);
    fixed.remove(annotations.get());
    fixed.add(requiredAnnotations.get());
    return fixed;
  }

  private static Optional<Artifact> find(
      Set<Artifact> artifacts, String groupId, String artifactId) {
    return artifacts.stream()
        .filter(a -> groupId.equals(a.getGroupId()) && artifactId.equals(a.getArtifactId()))
        .findFirst();
  }
}
