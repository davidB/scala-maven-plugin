/*
 * This is free and unencumbered software released into the public domain.
 * See UNLICENSE.
 */
package sbt_inc;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.apache.commons.exec.ExecuteException;
import org.apache.commons.exec.LogOutputStream;
import org.apache.maven.plugin.logging.Log;
import sbt.internal.inc.*;
import sbt.internal.inc.FileAnalysisStore;
import sbt.internal.inc.ScalaInstance;
import sbt.internal.inc.classpath.ClassLoaderCache;
import sbt.util.Logger;
import scala.Option;
import scala.jdk.FunctionWrappers;
import scala_maven.MavenArtifactResolver;
import scala_maven.VersionNumber;
import scala_maven_executions.Fork;
import scala_maven_executions.ForkLogger;
import xsbti.PathBasedFile;
import xsbti.T2;
import xsbti.VirtualFile;
import xsbti.compile.*;
import xsbti.compile.analysis.ReadStamps;

public final class SbtIncrementalCompilers {

  // Cache the (compiler bridge jar, Compilers) pair by Scala version/classpath so that building
  // it - the expensive "cold start" step (resolving/compiling the compiler bridge) - happens once
  // per reactor instead of once per module. Safe to share across concurrent (-T) builds: Compilers
  // is stateless compiler wiring, while all per-module state (AnalysisStore, Setup, cacheFile) is
  // still built fresh for every module in makeInProcess/makeForkedProcess.
  private static final Map<String, CompilerBridge> COMPILER_BRIDGE_CACHE =
      new ConcurrentHashMap<>();

  // Library stamps, shared by all compilations of the reactor. Zinc hashes the content of every
  // classpath entry, and its default stamper only lives for a single compilation, so each module
  // would hash the same jars again. Stamps are recomputed when the last modified time changes. This
  // is what sbt does, see sbt Defaults.timeWrappedStamper.
  static final ReadStamps SHARED_STAMPER =
      Stamps.timeWrapBinaryStamps(PlainVirtualFileConverter.converter());

  private static final class CompilerBridge {
    final File compilerBridgeJar;
    final Compilers compilers;

    CompilerBridge(File compilerBridgeJar, Compilers compilers) {
      this.compilerBridgeJar = compilerBridgeJar;
      this.compilers = compilers;
    }
  }

  public static SbtIncrementalCompiler make(
      File javaHome,
      MavenArtifactResolver resolver,
      File secondaryCacheDir,
      Log mavenLogger,
      File cacheFile,
      CompileOrder compileOrder,
      VersionNumber scalaVersion,
      Collection<File> compilerAndDependencies,
      Collection<File> libraryAndDependencies,
      String[] jvmArgs,
      File javaExec,
      List<File> forkBootClasspath,
      boolean reuseCompilerBridge)
      throws Exception {

    CompilerBridge bridge =
        reuseCompilerBridge
            ? getOrBuildCompilerBridge(
                javaHome,
                resolver,
                secondaryCacheDir,
                mavenLogger,
                scalaVersion,
                compilerAndDependencies,
                libraryAndDependencies)
            : buildCompilerBridge(
                javaHome,
                resolver,
                secondaryCacheDir,
                mavenLogger,
                scalaVersion,
                compilerAndDependencies,
                libraryAndDependencies);

    if (jvmArgs == null || jvmArgs.length == 0) {
      return makeInProcess(
          cacheFile, compileOrder, bridge.compilers, new MavenLoggerSbtAdapter(mavenLogger));
    } else {
      return makeForkedProcess(
          javaHome,
          cacheFile,
          compileOrder,
          bridge.compilerBridgeJar,
          scalaVersion,
          compilerAndDependencies,
          libraryAndDependencies,
          mavenLogger,
          jvmArgs,
          javaExec,
          forkBootClasspath);
    }
  }

  private static CompilerBridge getOrBuildCompilerBridge(
      File javaHome,
      MavenArtifactResolver resolver,
      File secondaryCacheDir,
      Log mavenLogger,
      VersionNumber scalaVersion,
      Collection<File> compilerAndDependencies,
      Collection<File> libraryAndDependencies) {
    String key = cacheKey(javaHome, scalaVersion, compilerAndDependencies, libraryAndDependencies);
    boolean[] wasCached = {true};
    CompilerBridge bridge =
        COMPILER_BRIDGE_CACHE.computeIfAbsent(
            key,
            k -> {
              wasCached[0] = false;
              return buildCompilerBridge(
                  javaHome,
                  resolver,
                  secondaryCacheDir,
                  mavenLogger,
                  scalaVersion,
                  compilerAndDependencies,
                  libraryAndDependencies);
            });
    if (mavenLogger.isInfoEnabled()) {
      mavenLogger.info(
          wasCached[0]
              ? "Reusing cached Scala " + scalaVersion + " compiler bridge"
              : "Built Scala "
                  + scalaVersion
                  + " compiler bridge: "
                  + bridge.compilerBridgeJar.getAbsolutePath());
    }
    return bridge;
  }

  private static String cacheKey(
      File javaHome,
      VersionNumber scalaVersion,
      Collection<File> compilerAndDependencies,
      Collection<File> libraryAndDependencies) {
    StringBuilder key = new StringBuilder();
    key.append(scalaVersion).append('|').append(javaHome.getAbsolutePath());
    appendSortedPaths(key, compilerAndDependencies);
    appendSortedPaths(key, libraryAndDependencies);
    return key.toString();
  }

  private static void appendSortedPaths(StringBuilder key, Collection<File> files) {
    key.append('|');
    files.stream().map(File::getAbsolutePath).sorted().forEach(p -> key.append(p).append(';'));
  }

  private static CompilerBridge buildCompilerBridge(
      File javaHome,
      MavenArtifactResolver resolver,
      File secondaryCacheDir,
      Log mavenLogger,
      VersionNumber scalaVersion,
      Collection<File> compilerAndDependencies,
      Collection<File> libraryAndDependencies) {
    try {
      ScalaInstance scalaInstance =
          ScalaInstances.makeScalaInstance(
              scalaVersion.toString(), compilerAndDependencies, libraryAndDependencies);

      File compilerBridgeJar =
          CompilerBridgeFactory.getCompiledBridgeJar(
              scalaVersion, scalaInstance, secondaryCacheDir, resolver, mavenLogger);

      Compilers compilers = makeCompilers(scalaInstance, javaHome, compilerBridgeJar);
      return new CompilerBridge(compilerBridgeJar, compilers);
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  static SbtIncrementalCompiler makeInProcess(
      File cacheFile, CompileOrder compileOrder, Compilers compilers, Logger sbtLogger) {

    AnalysisStore analysisStore = AnalysisStore.getCachedStore(FileAnalysisStore.binary(cacheFile));
    Setup setup = makeSetup(cacheFile, sbtLogger);
    IncrementalCompiler compiler = ZincUtil.defaultIncrementalCompiler();

    return new InProcessSbtIncrementalCompiler(
        compilers, analysisStore, setup, compiler, compileOrder, sbtLogger);
  }

  private static SbtIncrementalCompiler makeForkedProcess(
      File javaHome,
      File cacheFile,
      CompileOrder compileOrder,
      File compilerBridgeJar,
      VersionNumber scalaVersion,
      Collection<File> compilerAndDependencies,
      Collection<File> libraryAndDependencies,
      Log mavenLogger,
      String[] jvmArgs,
      File javaExec,
      List<File> pluginArtifacts) {

    List<String> forkClasspath =
        pluginArtifacts.stream().map(File::getPath).collect(Collectors.toList());

    return (classpathElements, sources, classesDirectory, scalacOptions, javacOptions) -> {
      try {
        String[] args =
            new ForkedSbtIncrementalCompilerMain.Args(
                    javaHome,
                    cacheFile,
                    compileOrder,
                    compilerBridgeJar,
                    scalaVersion.toString(),
                    compilerAndDependencies,
                    libraryAndDependencies,
                    classpathElements,
                    sources,
                    classesDirectory,
                    scalacOptions,
                    javacOptions,
                    mavenLogger.isDebugEnabled())
                .generateArgs();

        Fork fork =
            new Fork(
                ForkedSbtIncrementalCompilerMain.class.getName(),
                forkClasspath,
                jvmArgs,
                args,
                javaExec);

        ForkLogger forkLogger =
            new ForkLogger() {
              @Override
              public void onException(Exception t) {
                mavenLogger.error(t);
              }

              @Override
              public void onError(String content) {
                mavenLogger.error(content);
              }

              @Override
              public void onWarn(String content) {
                mavenLogger.warn(content);
              }

              @Override
              public void onInfo(String content) {
                mavenLogger.info(content);
              }

              @Override
              public void onDebug(String content) {
                mavenLogger.debug(content);
              }
            };

        try {
          fork.run(
              new LogOutputStream() {
                @Override
                protected void processLine(String line, int level) {
                  forkLogger.processLine(line);
                }
              });
        } finally {
          forkLogger.flush();
        }
      } catch (ExecuteException e) {
        if (e.getExitValue() == ForkedSbtIncrementalCompilerMain.COMPILE_FAILED_EXIT_CODE) {
          throw new ForkedCompileFailed(e);
        }
        throw new RuntimeException(e);
      } catch (Exception e) {
        throw new RuntimeException(e);
      }
    };
  }

  /**
   * Compilation failure in a forked JVM, whose errors have already been logged, so callers handle
   * it like an in-process one.
   */
  private static final class ForkedCompileFailed extends xsbti.CompileFailed {
    ForkedCompileFailed(Throwable cause) {
      super(cause);
    }

    @Override
    public String[] arguments() {
      return new String[0];
    }

    @Override
    public xsbti.Problem[] problems() {
      return new xsbti.Problem[0];
    }
  }

  static Compilers makeCompilers(
      ScalaInstance scalaInstance, File javaHome, File compilerBridgeJar) {
    // Without a cache, AnalyzingCompiler loads the bridge classes again for every compilation, so
    // they never get warmed up by the JIT.
    ClassLoaderCache classLoaderCache =
        new ClassLoaderCache(SbtIncrementalCompilers.class.getClassLoader());
    ScalaCompiler scalaCompiler =
        new AnalyzingCompiler(
            scalaInstance, // scalaInstance
            ZincCompilerUtil.constantBridgeProvider(scalaInstance, compilerBridgeJar), // provider
            ClasspathOptionsUtil.auto(), // classpathOptions
            new FunctionWrappers.FromJavaConsumer<>(noop -> {}), // onArgsHandler
            Option.apply(classLoaderCache) // classLoaderCache
            );

    return ZincUtil.compilers(
        scalaInstance, ClasspathOptionsUtil.boot(), Option.apply(javaHome.toPath()), scalaCompiler);
  }

  private static Setup makeSetup(File cacheFile, xsbti.Logger sbtLogger) {
    // One DefinesClass per classpath entry, captured by the anonymous lookup below.
    // Zinc's Locate.entry calls definesClass(entry) for every class name it looks up, and
    // IncrementalCommon.isLibraryModified runs those lookups in parallel (one worker per core).
    // Without this cache every lookup re-opens the jars and reads all their entries, and
    // concurrent first opens of the same jar each load its central directory (like sbt's
    // VirtualFileValueCache.definesClassCache, see sbt Defaults.classpathEntryDefinesClassVF).
    // The Setup (and so this cache) can outlive a single compile: the mojo reuses its compiler
    // across compile() calls, e.g. for every iteration of scala:cc. Entries are therefore
    // stamped with the file's last modified time and size, and recomputed when a classpath
    // entry is rebuilt in place (e.g. a reinstalled SNAPSHOT jar).
    final Map<Path, StampedDefinesClass> definesClassCache = new ConcurrentHashMap<>();
    PerClasspathEntryLookup lookup =
        new PerClasspathEntryLookup() {
          @Override
          public Optional<CompileAnalysis> analysis(VirtualFile classpathEntry) {
            Path path = ((PathBasedFile) classpathEntry).toPath();

            String analysisStoreFileName = null;
            if (Files.isDirectory(path)) {
              if (path.getFileName().toString().equals("classes")) {
                analysisStoreFileName = "compile";

              } else if (path.getFileName().toString().equals("test-classes")) {
                analysisStoreFileName = "test-compile";
              }
            }

            if (analysisStoreFileName != null) {
              File analysisStoreFile =
                  path.getParent().resolve("analysis").resolve(analysisStoreFileName).toFile();
              if (analysisStoreFile.exists()) {
                return AnalysisStore.getCachedStore(FileAnalysisStore.binary(analysisStoreFile))
                    .get()
                    .map(AnalysisContents::getAnalysis);
              }
            }
            return Optional.empty();
          }

          @Override
          public DefinesClass definesClass(VirtualFile classpathEntry) {
            if (classpathEntry.name().equals("rt.jar")) {
              return className -> false;
            }
            Path path = ((PathBasedFile) classpathEntry).toPath();
            long[] stamp = stamp(path);
            StampedDefinesClass cached = definesClassCache.get(path);
            if (cached != null && cached.matches(stamp)) {
              return cached.definesClass;
            }
            // re-check under the entry's lock so concurrent callers scan the jar only once
            return definesClassCache.compute(
                    path,
                    (p, current) ->
                        current != null && current.matches(stamp)
                            ? current
                            : new StampedDefinesClass(stamp, Locate.definesClass(classpathEntry)))
                .definesClass;
          }
        };

    return Setup.of(
        lookup, // lookup
        false, // skip
        cacheFile, // cacheFile
        CompilerCache.fresh(), // cache
        IncOptions.of(), // incOptions
        new LoggedReporter(100, sbtLogger, pos -> pos), // reporter
        Optional.empty(), // optionProgress
        new T2[] {});
  }

  /** Last modified time and size of a classpath entry, or {-1, -1} if it can't be read. */
  private static long[] stamp(Path path) {
    try {
      BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
      return new long[] {attrs.lastModifiedTime().toMillis(), attrs.size()};
    } catch (IOException e) {
      return new long[] {-1L, -1L};
    }
  }

  private static final class StampedDefinesClass {
    final long lastModified;
    final long size;
    final DefinesClass definesClass;

    StampedDefinesClass(long[] stamp, DefinesClass definesClass) {
      this.lastModified = stamp[0];
      this.size = stamp[1];
      this.definesClass = definesClass;
    }

    boolean matches(long[] stamp) {
      return lastModified == stamp[0] && size == stamp[1];
    }
  }
}
