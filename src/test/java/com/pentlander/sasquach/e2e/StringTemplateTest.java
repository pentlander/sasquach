package com.pentlander.sasquach.e2e;

import static com.pentlander.sasquach.TestUtils.invokeMain;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.pentlander.sasquach.BaseTest;
import com.pentlander.sasquach.CompilationException;
import org.junit.jupiter.api.Test;

public class StringTemplateTest extends BaseTest {

  @Test
  void simpleInterpolation() throws Exception {
    var clazz = compile("""
        Main {
          main = fn(): String -> {
            let name = "world"
            "hello ${name}"
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("hello world");
  }

  @Test
  void multipleInterpolations() throws Exception {
    var clazz = compile("""
        Main {
          main = fn(): String -> {
            let a = "foo"
            let b = "bar"
            "${a} and ${b}"
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("foo and bar");
  }

  @Test
  void adjacentInterpolations() throws Exception {
    var clazz = compile("""
        Main {
          main = fn(): String -> {
            let a = "hello"
            let b = "world"
            "${a}${b}"
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("helloworld");
  }

  @Test
  void interpolationAtEnd() throws Exception {
    var clazz = compile("""
        Main {
          main = fn(): String -> {
            let x = "end"
            "at the ${x}"
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("at the end");
  }

  @Test
  void interpolationAtStart() throws Exception {
    var clazz = compile("""
        Main {
          main = fn(): String -> {
            let x = "start"
            "${x} here"
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("start here");
  }

  @Test
  void expressionInInterpolation() throws Exception {
    var clazz = compileWithStd("""
        Main {
          use std/String,
          main = fn(): String -> {
            let a = "hello"
            let b = " world"
            "greeting: ${String.concat(a, b)}"
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("greeting: hello world");
  }

  @Test
  void nestedBlockInInterpolation() throws Exception {
    var clazz = compile("""
        Main {
          main = fn(): String -> {
            let x = { "inner" }
            "value: ${x}"
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("value: inner");
  }

  @Test
  void nestedIfInInterpolation() throws Exception {
    var clazz = compile("""
        Main {
          helper = fn(cond: Boolean): String -> if cond { "yes" } else { "no" },
          main = fn(): String -> "value: ${helper(true)}"
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("value: yes");
  }

  @Test
  void nestedIfWithStringsInInterpolation() throws Exception {
    var clazz = compile("""
        Main {
          pick = fn(cond: Boolean): String -> if cond { "yes" } else { "no" },
          main = fn(): String -> "value: ${pick(true)}"
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("value: yes");
  }

  @Test
  void inlineIfInInterpolation() throws Exception {
    var clazz = compile("""
        Main {
          main = fn(): String -> {
            let cond = true
            "value: ${if cond { "yes" } else { "no" }}"
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("value: yes");
  }

  @Test
  void plainStringStillWorks() throws Exception {
    var clazz = compile("""
        Main {
          main = fn(): String -> "hello world"
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("hello world");
  }

  @Test
  void emptyStringStillWorks() throws Exception {
    var clazz = compile("""
        Main {
          main = fn(): String -> ""
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("");
  }

  @Test
  void error_nonStringInterpolation() {
    var ex = assertThrows(CompilationException.class, () ->
        compile("""
            Main {
              main = fn(): String -> {
                let x = 42
                "value: ${x}"
              }
            }
            """));
    assertThat(ex).hasMessageContaining("Int");
  }

  @Test
  void interpolationWithFunctionCall() throws Exception {
    var clazz = compile("""
        Main {
          greet = fn(name: String): String -> "hello ${name}",
          main = fn(): String -> greet("world")
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("hello world");
  }

  @Test
  void threeInterpolations() throws Exception {
    var clazz = compile("""
        Main {
          main = fn(): String -> {
            let a = "one"
            let b = "two"
            let c = "three"
            "${a}, ${b}, ${c}"
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("one, two, three");
  }
}
