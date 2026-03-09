package com.pentlander.sasquach.runtime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.Callable;

public class Stdlib {
  public static <T> ArrayList<T> map(ArrayList<T> list) {
    return new ArrayList<>(list);
  }

  public static <T> T throwIllegalStateException(String msg) {
    throw new IllegalStateException(msg);
  }

  public static <T> ArrayList<T> listFromArray(T[] arr) {
    return new ArrayList<>(Arrays.asList(arr));
  }

  public static <T> boolean equals(T obj, T otherObj) {
    return Objects.equals(obj, otherObj);
  }

  /**
   * Result of a {@link #tryCall} invocation. Exactly one of {@code item} or {@code exception}
   * is non-null.
   */
  public record TryResult<T>(T item, Exception exception) {}

  /**
   * Call the given callable, catching any exception. Returns a {@link TryResult} with either the
   * successful value or the caught exception. Works with SAM conversion so Sasquach closures
   * can be passed directly, e.g. {@code Stdlib#tryCall(fn() -> riskyOperation())}.
   */
  public static <T> TryResult<T> tryCall(Callable<T> callable) {
    try {
      return new TryResult<>(callable.call(), null);
    } catch (Exception e) {
      return new TryResult<>(null, e);
    }
  }

  /**
   * Placeholder for compiler-provided function bodies (e.g., derive functions).
   * The compiler should replace calls to this at codegen time. If this is ever
   * actually called at runtime, it indicates a compiler bug.
   */
  public static <T> T stub() {
    throw new AssertionError(
        "Builtin.stub() should not be called at runtime — compiler should have replaced this");
  }
}
