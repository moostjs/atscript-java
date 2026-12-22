package dev.atscript;

/** JavaScript's {@code undefined}: a missing property, as opposed to {@code null}. */
public final class Undefined {
  public static final Undefined INSTANCE = new Undefined();

  private Undefined() {}

  @Override
  public String toString() {
    return "undefined";
  }
}
