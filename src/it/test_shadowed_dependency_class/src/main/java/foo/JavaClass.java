package foo;

import javax.inject.Provider;

public class JavaClass {
  public int value() {
    return new Provider().onlyInProject();
  }
}
