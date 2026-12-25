try {

assert new File(basedir, 'target/classes2/ScalaClass.class').exists()
assert new File(basedir, 'target/classes2/JavaClass.class').exists()

return true

} catch(Throwable e) {
  e.printStackTrace()
  return false
}
