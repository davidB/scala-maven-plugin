try {

assert new File(basedir, 'target/classes/javax/inject/Provider.class').exists()
assert new File(basedir, 'target/classes/foo/JavaClass.class').exists()
assert new File(basedir, 'target/classes-forked/javax/inject/Provider.class').exists()
assert new File(basedir, 'target/classes-forked/foo/JavaClass.class').exists()

return true

} catch(Throwable e) {
  e.printStackTrace()
  return false
}
