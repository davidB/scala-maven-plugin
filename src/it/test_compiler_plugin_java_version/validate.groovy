try {

def majorVersion = { String path ->
  def file = new File(basedir, path)
  assert file.exists() : "missing ${path}"
  def bytes = file.bytes
  return ((bytes[6] & 0xff) << 8) | (bytes[7] & 0xff)
}

// Scala 2.12's -release restricts the JDK API but always emits Java 8 bytecode
def scalaVersion = new File(basedir, 'target/classes/scala.version').text.trim()
if (!scalaVersion.startsWith('2.12.')) {
  // release 11 (major 55) from maven-compiler-plugin's <release>
  assert majorVersion('target/classes/p/MainScala.class') == 55
  // testRelease 17 (major 61) from maven-compiler-plugin's <testRelease>
  assert majorVersion('target/test-classes/p/TestScala.class') == 61
}

// Java sources are only compiled by scala-maven-plugin with the incremental compiler
if (new File(basedir, 'target/classes/p/MainJava.class').exists()) {
  assert majorVersion('target/classes/p/MainJava.class') == 55
  assert majorVersion('target/test-classes/p/TestJava.class') == 61
}

def log = new File(basedir, 'build.log').text
assert !log.contains('disagree on the Java version')

return true

} catch(Throwable e) {
  e.printStackTrace()
  return false
}
