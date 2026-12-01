try {

def resource = new File(basedir, 'target/classes/hello.txt')
assert resource.exists()

def file = new File(basedir, 'target/classes/MyClass.class')
assert file.exists()

return true

} catch(Throwable e) {
  e.printStackTrace()
  return false
}
