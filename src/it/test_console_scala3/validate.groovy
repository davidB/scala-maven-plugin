try {
  def isWindows = System.getProperty('os.name').toLowerCase().contains('win')
  def mvnCmd = isWindows ? 'mvn.cmd' : 'mvn'

  def runConsole = { List<String> extraArgs, String expectedVersion ->
    def cmd = [mvnCmd, '--batch-mode', 'scala:console', '-DdisplayCmd=true', '-e'] + extraArgs
    def pb = new ProcessBuilder(cmd)
    pb.directory(basedir)
    pb.redirectErrorStream(true)
    def proc = pb.start()
    proc.outputStream.withWriter('UTF-8') { w ->
      w.write('1 + 1\n:quit\n')
      w.flush()
    }
    def output = proc.inputStream.getText('UTF-8')
    def cleanOutput = output.replaceAll(/\u001B\[[;?\d]*[ -\/]*[@-~]/, '')
    def exitCode = proc.waitFor()
    assert exitCode == 0 : "scala:console failed for ${expectedVersion} (exit ${exitCode}):\n${cleanOutput}"
    assert cleanOutput.contains('dotty.tools.repl.Main') : "expected dotty.tools.repl.Main for ${expectedVersion}:\n${cleanOutput}"
    assert cleanOutput.contains("Welcome to Scala ${expectedVersion}") : "expected Welcome to Scala ${expectedVersion}:\n${cleanOutput}"
    assert cleanOutput.contains('val res0: Int = 2') : "expected REPL evaluation result for ${expectedVersion}:\n${cleanOutput}"
    assert !cleanOutput.contains('Unable to determine the required Jline dependency') : "must not fall back to guessed JLine:\n${cleanOutput}"
    assert !cleanOutput.contains('jline-3.19.0') : "must not inject jline 3.19.0:\n${cleanOutput}"
    assert !cleanOutput.contains('Ignoring fork for console execution') : "must fork for Scala 3 console:\n${cleanOutput}"
  }

  runConsole([], '3.9.0')
  runConsole(['-Dscala.version=3.10.1'], '3.10.1')
  return true
} catch (Throwable e) {
  e.printStackTrace()
  return false
}
