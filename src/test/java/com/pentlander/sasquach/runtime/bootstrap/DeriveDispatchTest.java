package com.pentlander.sasquach.runtime.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class DeriveDispatchTest {
  // Simple struct-like record for testing
  public record Point(int x, int y) {}
  public record Person(String name, int age) {}

  private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

  // --- Trait function handles that mirror what std modules provide ---

  private static boolean intEquals(Object a, Object b) {
    return a.equals(b);
  }

  private static String intToString(Object a) {
    return a.toString();
  }

  private static int intHashCode(Object a) {
    return a.hashCode();
  }

  private static boolean stringEquals(Object a, Object b) {
    return a.equals(b);
  }

  private static String stringToString(Object a) {
    return a.toString();
  }

  private static int stringHashCode(Object a) {
    return a.hashCode();
  }

  private static MethodHandle traitFunc(String name) throws Exception {
    var mt = switch (name) {
      case "intEquals", "stringEquals" ->
          MethodType.methodType(boolean.class, Object.class, Object.class);
      case "intToString", "stringToString" ->
          MethodType.methodType(String.class, Object.class);
      case "intHashCode", "stringHashCode" ->
          MethodType.methodType(int.class, Object.class);
      default -> throw new IllegalArgumentException(name);
    };
    return LOOKUP.findStatic(DeriveDispatchTest.class, name, mt);
  }

  private static MethodHandle[] pointFieldGetters() throws Exception {
    return new MethodHandle[]{
        LOOKUP.findGetter(Point.class, "x", int.class)
            .asType(MethodType.methodType(Object.class, Object.class)),
        LOOKUP.findGetter(Point.class, "y", int.class)
            .asType(MethodType.methodType(Object.class, Object.class)),
    };
  }

  private static MethodHandle[] personFieldGetters() throws Exception {
    return new MethodHandle[]{
        LOOKUP.findGetter(Person.class, "name", String.class)
            .asType(MethodType.methodType(Object.class, Object.class)),
        LOOKUP.findGetter(Person.class, "age", int.class)
            .asType(MethodType.methodType(Object.class, Object.class)),
    };
  }

  @Nested
  class EqualsImpl {
    @Test
    void equalPoints() throws Throwable {
      var getters = pointFieldGetters();
      var traits = new MethodHandle[]{traitFunc("intEquals"), traitFunc("intEquals")};

      assertThat(DeriveDispatch.equalsImpl(getters, traits,
          new Point(1, 2), new Point(1, 2))).isTrue();
    }

    @Test
    void differentPoints() throws Throwable {
      var getters = pointFieldGetters();
      var traits = new MethodHandle[]{traitFunc("intEquals"), traitFunc("intEquals")};

      assertThat(DeriveDispatch.equalsImpl(getters, traits,
          new Point(1, 2), new Point(3, 4))).isFalse();
    }

    @Test
    void sameReference() throws Throwable {
      var getters = pointFieldGetters();
      var traits = new MethodHandle[]{traitFunc("intEquals"), traitFunc("intEquals")};
      var p = new Point(1, 2);

      assertThat(DeriveDispatch.equalsImpl(getters, traits, p, p)).isTrue();
    }

    @Test
    void nullHandling() throws Throwable {
      var getters = pointFieldGetters();
      var traits = new MethodHandle[]{traitFunc("intEquals"), traitFunc("intEquals")};

      assertThat(DeriveDispatch.equalsImpl(getters, traits, new Point(1, 2), null)).isFalse();
      assertThat(DeriveDispatch.equalsImpl(getters, traits, null, new Point(1, 2))).isFalse();
      // null == null via reference equality short-circuit
      assertThat(DeriveDispatch.equalsImpl(getters, traits, null, null)).isTrue();
    }

    @Test
    void mixedFieldTypes() throws Throwable {
      var getters = personFieldGetters();
      var traits = new MethodHandle[]{traitFunc("stringEquals"), traitFunc("intEquals")};

      assertThat(DeriveDispatch.equalsImpl(getters, traits,
          new Person("Alice", 30), new Person("Alice", 30))).isTrue();
      assertThat(DeriveDispatch.equalsImpl(getters, traits,
          new Person("Alice", 30), new Person("Bob", 30))).isFalse();
      assertThat(DeriveDispatch.equalsImpl(getters, traits,
          new Person("Alice", 30), new Person("Alice", 25))).isFalse();
    }

    @Test
    void shortCircuitsOnFirstMismatch() throws Throwable {
      var getters = pointFieldGetters();
      // Second trait func throws if called — verifies short-circuit
      var bomb = MethodHandles.dropArguments(
          MethodHandles.throwException(boolean.class, RuntimeException.class)
              .bindTo(new RuntimeException("should not be called")),
          0, Object.class, Object.class);
      var traits = new MethodHandle[]{traitFunc("intEquals"), bomb};

      // x differs, so second field should never be checked
      assertThat(DeriveDispatch.equalsImpl(getters, traits,
          new Point(1, 2), new Point(9, 2))).isFalse();
    }
  }

  @Nested
  class ToStringImpl {
    @Test
    void formatsPoint() throws Throwable {
      var getters = pointFieldGetters();
      var traits = new MethodHandle[]{traitFunc("intToString"), traitFunc("intToString")};

      var result = DeriveDispatch.toStringImpl(
          new String[]{"x", "y"}, getters, traits, new Point(1, 2));
      assertThat(result).isEqualTo("{ x: 1, y: 2 }");
    }

    @Test
    void formatsPerson() throws Throwable {
      var getters = personFieldGetters();
      var traits = new MethodHandle[]{traitFunc("stringToString"), traitFunc("intToString")};

      var result = DeriveDispatch.toStringImpl(
          new String[]{"name", "age"}, getters, traits, new Person("Alice", 30));
      assertThat(result).isEqualTo("{ name: Alice, age: 30 }");
    }

    @Test
    void singleField() throws Throwable {
      var getters = new MethodHandle[]{
          LOOKUP.findGetter(Point.class, "x", int.class)
              .asType(MethodType.methodType(Object.class, Object.class))
      };
      var traits = new MethodHandle[]{traitFunc("intToString")};

      var result = DeriveDispatch.toStringImpl(
          new String[]{"x"}, getters, traits, new Point(42, 0));
      assertThat(result).isEqualTo("{ x: 42 }");
    }
  }

  @Nested
  class HashCodeImpl {
    @Test
    void consistentForEqualPoints() throws Throwable {
      var getters = pointFieldGetters();
      var traits = new MethodHandle[]{traitFunc("intHashCode"), traitFunc("intHashCode")};

      int h1 = DeriveDispatch.hashCodeImpl(getters, traits, new Point(1, 2));
      int h2 = DeriveDispatch.hashCodeImpl(getters, traits, new Point(1, 2));
      assertThat(h1).isEqualTo(h2);
    }

    @Test
    void differentForDifferentPoints() throws Throwable {
      var getters = pointFieldGetters();
      var traits = new MethodHandle[]{traitFunc("intHashCode"), traitFunc("intHashCode")};

      int h1 = DeriveDispatch.hashCodeImpl(getters, traits, new Point(1, 2));
      int h2 = DeriveDispatch.hashCodeImpl(getters, traits, new Point(3, 4));
      assertThat(h1).isNotEqualTo(h2);
    }

    @Test
    void fieldOrderMatters() throws Throwable {
      var getters = pointFieldGetters();
      var traits = new MethodHandle[]{traitFunc("intHashCode"), traitFunc("intHashCode")};

      int h1 = DeriveDispatch.hashCodeImpl(getters, traits, new Point(1, 2));
      int h2 = DeriveDispatch.hashCodeImpl(getters, traits, new Point(2, 1));
      assertThat(h1).isNotEqualTo(h2);
    }

    @Test
    void mixedFieldTypes() throws Throwable {
      var getters = personFieldGetters();
      var traits = new MethodHandle[]{traitFunc("stringHashCode"), traitFunc("intHashCode")};

      int h1 = DeriveDispatch.hashCodeImpl(getters, traits, new Person("Alice", 30));
      int h2 = DeriveDispatch.hashCodeImpl(getters, traits, new Person("Alice", 30));
      assertThat(h1).isEqualTo(h2);

      int h3 = DeriveDispatch.hashCodeImpl(getters, traits, new Person("Bob", 30));
      assertThat(h1).isNotEqualTo(h3);
    }
  }
}
