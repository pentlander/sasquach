package com.pentlander.sasquach.e2e;

import static com.pentlander.sasquach.TestUtils.invokeMain;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.pentlander.sasquach.BaseTest;
import com.pentlander.sasquach.CompilationException;
import org.junit.jupiter.api.Test;

/**
 * Tests for SAM (Single Abstract Method) conversion — passing anonymous closures to Java methods
 * that expect a functional interface.
 */
public class SamConversionTest extends BaseTest {

  @Test
  void runnable_zeroArgVoidSam() throws Exception {
    var clazz = compile("""
        Main {
          use foreign java/lang/Thread,
          main = fn(): Boolean -> {
            let t = Thread#new(fn() -> { print "hello" })
            true
          }
        }
        """);
    boolean result = invokeMain(clazz);
    assertThat(result).isTrue();
  }

  @Test
  void callable_zeroArgReturningValue() throws Exception {
    var clazz = compile("""
        Main {
          use foreign java/util/concurrent/Callable,
          use foreign java/util/concurrent/FutureTask,
          main = fn(): String -> {
            let task = FutureTask#new(fn() -> "result")
            FutureTask#run(task)
            FutureTask#get(task)
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("result");
  }

  @Test
  void supplier_passClosureToOrElseGet() throws Exception {
    var clazz = compile("""
        Main {
          use foreign java/util/Optional,
          main = fn(): String -> {
            let opt = Optional#empty()
            Optional#orElseGet(opt, fn() -> "default")
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("default");
  }

  @Test
  void function_singleArgSam() throws Exception {
    // Test single-arg SAM using a custom interface to avoid wildcard complications
    cl.linkClass(StringTransform.class);
    var clazz = compile("""
        Main {
          use foreign com/pentlander/sasquach/e2e/SamConversionTest$StringTransform,
          main = fn(): String -> {
            StringTransform#apply(fn(s) -> {
              let prefix = "hello "
              prefix
            })
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("hello ");
  }

  /** Helper interface for testing single-arg SAM conversion without wildcard complications. */
  @FunctionalInterface
  public interface StringTransform {
    String transform(String input);

    static String apply(StringTransform t) {
      return t.transform("test");
    }
  }

  @Test
  void closureWithCaptures() throws Exception {
    var clazz = compile("""
        Main {
          use foreign java/util/concurrent/Callable,
          use foreign java/util/concurrent/FutureTask,
          main = fn(): String -> {
            let x = "captured"
            let task = FutureTask#new(fn() -> x)
            FutureTask#run(task)
            FutureTask#get(task)
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("captured");
  }

  @Test
  void error_arityMismatch() {
    var ex = assertThrows(CompilationException.class, () ->
        compile("""
            Main {
              use foreign java/util/Optional,
              main = fn(): String -> {
                let opt = Optional#empty()
                Optional#orElseGet(opt, fn(a, b) -> "default")
              }
            }
            """));
    assertThat(ex).hasMessageContaining("No method");
  }

  @Test
  void error_nonSamInterface() {
    // NonSamInterface has multiple abstract methods — not a SAM.
    // Passing a closure where it's expected should fail.
    cl.linkClass(NonSamInterface.class);
    cl.linkClass(NonSamHelper.class);
    var ex = assertThrows(CompilationException.class, () ->
        compile("""
            Main {
              use foreign com/pentlander/sasquach/e2e/SamConversionTest$NonSamHelper,
              main = fn(): Boolean -> {
                NonSamHelper#accept(fn() -> "v")
                true
              }
            }
            """));
    assertThat(ex).hasMessageContaining("No method");
  }

  @Test
  void tryCall_success() throws Exception {
    var clazz = compile("""
        Main {
          use foreign com/pentlander/sasquach/runtime/Stdlib,
          use foreign com/pentlander/sasquach/runtime/Stdlib$TryResult,
          use foreign java/util/Objects,
          main = fn(): String -> {
            let result = Stdlib#tryCall(fn() -> "hello")
            if Objects#isNull(TryResult#exception(result)) {
              TryResult#item(result)
            } else {
              "error"
            }
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("hello");
  }

  @Test
  void tryCall_exception() throws Exception {
    cl.linkClass(ThrowingHelper.class);
    var clazz = compile("""
        Main {
          use foreign com/pentlander/sasquach/runtime/Stdlib,
          use foreign com/pentlander/sasquach/runtime/Stdlib$TryResult,
          use foreign com/pentlander/sasquach/e2e/SamConversionTest$ThrowingHelper,
          use foreign java/util/Objects,
          use foreign java/lang/Exception,
          main = fn(): String -> {
            let result = Stdlib#tryCall(fn() -> ThrowingHelper#boom())
            if Objects#isNull(TryResult#exception(result)) {
              "unexpected success"
            } else {
              Exception#getMessage(TryResult#exception(result))
            }
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("kaboom");
  }

  /** Helper that always throws, for testing tryCall exception path. */
  public static class ThrowingHelper {
    public static String boom() {
      throw new RuntimeException("kaboom");
    }
  }

  /** A non-SAM interface — has multiple abstract methods. */
  public interface NonSamInterface {
    String first();
    String second();
  }

  /** Helper so we have a foreign method that accepts NonSamInterface. */
  public static class NonSamHelper {
    public static void accept(NonSamInterface iface) {}
  }
}
