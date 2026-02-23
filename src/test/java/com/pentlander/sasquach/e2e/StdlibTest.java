package com.pentlander.sasquach.e2e;

import static com.pentlander.sasquach.TestUtils.invokeMain;
import static org.assertj.core.api.Assertions.assertThat;

import com.pentlander.sasquach.BaseTest;
import com.pentlander.sasquach.BaseTest.DefaultOptions;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DefaultOptions(BaseTest.INCLUDE_STD)
public class StdlibTest extends BaseTest {
  @Test
  void test() throws Exception {
    var clazz = compile("""
        Main {
           main = fn(): Int -> 1
        }
        """);

  }

  @Nested
  class IntTest extends BaseTest {
    @ParameterizedTest
    @CsvSource({"3, true", "4, false"})
    void testEquals(int i, boolean expected) throws Exception {
      var clazz = compile("""
        Main {
          use std/Int,

          main = fn(): Boolean -> Int.equals(3, %s)
        }
        """.formatted(i));

      boolean isEqual = invokeMain(clazz);
      assertThat(isEqual).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"123, 123", "-456, -456", "0, 0"})
    void testParse(String str, int expected) throws Exception {
      var clazz = compile("""
        Main {
          use std/Int,

          main = fn(): Int -> Int.parse("%s")
        }
        """.formatted(str));

      int result = invokeMain(clazz);
      assertThat(result).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"42, 42", "-123, -123", "0, 0"})
    void testToString(int i, String expected) throws Exception {
      // For negative numbers, we need to use a variable to avoid syntax issues
      String code;
      if (i < 0) {
        code = """
          Main {
            use std/Int,
            use std/String,

            main = fn(): Boolean -> {
              let num = 0 - %d
              String.equals(Int.toString(num), "%s")
            }
          }
          """.formatted(-i, expected);
      } else {
        code = """
          Main {
            use std/Int,
            use std/String,

            main = fn(): Boolean -> String.equals(Int.toString(%d), "%s")
          }
          """.formatted(i, expected);
      }

      var clazz = compile(code);
      boolean result = invokeMain(clazz);
      assertThat(result).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"42, 42", "-123, 123", "0, 0"})
    void testAbs(int i, int expected) throws Exception {
      // For negative numbers, we need to use a variable to avoid syntax issues
      String code;
      if (i < 0) {
        code = """
          Main {
            use std/Int,

            main = fn(): Int -> {
              let num = 0 - %d
              Int.abs(num)
            }
          }
          """.formatted(-i);
      } else {
        code = """
          Main {
            use std/Int,

            main = fn(): Int -> Int.abs(%d)
          }
          """.formatted(i);
      }

      var clazz = compile(code);
      int result = invokeMain(clazz);
      assertThat(result).isEqualTo(expected);
    }
  }

  @Nested
  class StringTest extends BaseTest {
    @ParameterizedTest
    @CsvSource({"foo, true", "bar, false"})
    void testEquals(String str, boolean expected) throws Exception {
      var clazz = compile("""
        Main {
          use std/String,

          main = fn(): Boolean -> String.equals("foo", "%s")
        }
        """.formatted(str));

        boolean isEqual = invokeMain(clazz);
        assertThat(isEqual).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"hello, 5", "a, 1", "'', 0"})
    void testLength(String str, int expected) throws Exception {
      var clazz = compile("""
        Main {
          use std/String,

          main = fn(): Int -> String.length("%s")
        }
        """.formatted(str));

        int length = invokeMain(clazz);
        assertThat(length).isEqualTo(expected);
    }

    @Test
    void testConcat() throws Exception {
      var clazz = compile("""
        Main {
          use std/String,

          main = fn(): String -> String.concat("hello", " world")
        }
        """);

        String result = invokeMain(clazz);
        assertThat(result).isEqualTo("hello world");
    }

    @ParameterizedTest
    @CsvSource({"hello world, world, true", "hello world, xyz, false", "hello world, '', true"})
    void testContains(String str, String substr, boolean expected) throws Exception {
      var clazz = compile("""
        Main {
          use std/String,

          main = fn(): Boolean -> String.contains("%s", "%s")
        }
        """.formatted(str, substr));

        boolean result = invokeMain(clazz);
        assertThat(result).isEqualTo(expected);
    }

    @Test
    void testSplit() throws Exception {
      var clazz = compile("""
        Main {
          use std/String,
          use std/List,

          main = fn(): Int -> {
            let parts = String.split("a,b,c", ",")
            List.size(parts)
          }
        }
        """);

        int size = invokeMain(clazz);
        assertThat(size).isEqualTo(3);
    }
  }

  @Nested
  class IteratorTest extends BaseTest {
    @Test
    void map() throws Exception {
      var clazz = compile("""
        Main {
          use std/Iterator,
          use std/String,
          use std/Char,
          use std/Option,

          main = fn(): Int -> {
            "test"
              |> String.iter()
              |> Iterator.map(fn(ch) -> Char.toString(ch))
              |> Iterator.filter(fn(s) -> {
                String.equals(s, "t")
              })
              |> Iterator.forEach(fn(s) -> { print s })
              1
          }
        }
        """);

      int value = invokeMain(clazz);
      assertThat(value).isEqualTo(1);
    }

    @Test
    void reduce() throws Exception {
      var clazz = compile("""
        Main {
          use std/Iterator,
          use std/String,
          use std/Char,
          use std/Int,

          main = fn(): Int -> {
            "12345"
              |> String.iter()
              |> Iterator.map(fn(ch) -> Int.parse(Char.toString(ch)))
              |> Iterator.reduce(0, fn(sum, num) -> sum + num)
          }
        }
        """);

      int sum = invokeMain(clazz);
      assertThat(sum).isEqualTo(15); // 1+2+3+4+5 = 15
    }

    @Test
    void filter() throws Exception {
      var clazz = compile("""
        Main {
          use std/Iterator,
          use std/String,
          use std/List,

          main = fn(): Int -> {
            let filtered = "abcde"
              |> String.iter()
              |> Iterator.filter(fn(ch) -> ch == 'a' || ch == 'c' || ch == 'e')
              |> Iterator.reduce(0, fn(count, _) -> count + 1)

            filtered
          }
        }
        """);

      int count = invokeMain(clazz);
      assertThat(count).isEqualTo(3); // 'a', 'c', 'e'
    }

    @Test
    void flatMap() throws Exception {
      var clazz = compile("""
        Main {
          use std/Iterator,
          use std/String,
          use std/Option,
          use std/Ref,

          // Create a single-element iterator for 'x' chars, empty for others
          onceIfX = fn(ch: Char): Iterator.T[Char] -> {
            let doneRef = Ref.new(false)
            Iterator.new(fn() -> {
              if (Ref.get(doneRef)) {
                Option.None
              } else {
                Ref.set(doneRef, true)
                if (ch == 'x') {
                  Option.Some(ch)
                } else {
                  Option.None
                }
              }
            })
          },

          main = fn(): Int -> {
            let count = "axbxc"
              |> String.iter()
              |> Iterator.flatMap(fn(c) -> onceIfX(c))
              |> Iterator.reduce(0, fn(count, _) -> count + 1)

            count
          }
        }
        """);

      int count = invokeMain(clazz);
      assertThat(count).isEqualTo(2); // 'x' appears twice
    }

    @Test
    void empty() throws Exception {
      var clazz = compile("""
        Main {
          use std/Iterator,
          use std/Option,

          main = fn(): Boolean -> {
            let iter: Iterator.T[Int] = Iterator.empty()
            let result = Iterator.next(iter)
            let isEmpty = Option.isSome(result) == false
            isEmpty
          }
        }
        """);

      boolean isEmpty = invokeMain(clazz);
      assertThat(isEmpty).isTrue();
    }

    @Test
    void zip() throws Exception {
      var clazz = compile("""
        Main {
          use std/Iterator,
          use std/Option,
          use std/List,

          main = fn(): (Int, String) -> {
            let ints = List.of(1) |> List.iter()
            let strs = List.of("a") |> List.iter()
            let zipped = Iterator.zip(ints, strs)
            Iterator.next(zipped) |> Option.unwrap()
          }
        }
        """);

      Object tuple = invokeMain(clazz);
      assertThat(tuple).extracting("_0").isEqualTo(1);
      assertThat(tuple).extracting("_1").isEqualTo("a");
    }

    @Test
    void zip_patternMatch() throws Exception {
      var clazz = compile("""
        Main {
          use std/Option,
          use std/Exception,

          unwrapBoth = fn[A, B](a: Option.T[A], b: Option.T[B]): (A, B) ->
            match a {
              Option.Some(aVal) -> match b {
                Option.Some(bVal) -> (aVal, bVal),
                Option.None -> Exception.illegalState("b is none"),
              },
              Option.None -> Exception.illegalState("a is none"),
            },

          main = fn(): (Int, String) -> {
            let a = Option.Some(1)
            let b = Option.Some("hello")
            unwrapBoth(a, b)
          }
        }
        """);

      Object tuple = invokeMain(clazz);
      assertThat(tuple).extracting("_0").isEqualTo(1);
      assertThat(tuple).extracting("_1").isEqualTo("hello");
    }

    @Test
    void zip_withPatternMatch() throws Exception {
      // Tests the actual zip implementation using pattern matching on both options,
      // which was the original bug described in the stdlib comment
      var clazz = compile("""
        Main {
          use std/Option,
          use std/List,
          use std/Iterator,

          main = fn(): (Int, String) -> {
            let ints = List.of(1) |> List.iter()
            let strs = List.of("a") |> List.iter()

            let item = Iterator.next(ints)
            let otherItem = Iterator.next(strs)
            match item {
              Option.Some(a) -> match otherItem {
                Option.Some(b) -> (a, b),
                Option.None -> (0, ""),
              },
              Option.None -> (0, ""),
            }
          }
        }
        """);

      Object tuple = invokeMain(clazz);
      assertThat(tuple).extracting("_0").isEqualTo(1);
      assertThat(tuple).extracting("_1").isEqualTo("a");
    }
  }

  @Nested
  class MapTest extends BaseTest {
    @Test
    void assocAndGet() throws Exception {
      var clazz = compileDebug("""
        Main {
          use std/Hash,
          use std/Map,
          use std/Option,

          main = fn(): Int -> {
            let hash = Hash.new(fn(value) -> 0)
            let map = Map.new(hash)

            let mapWithKey = map |> Map.assoc("foo", 1)

            mapWithKey
              |> Map.get("foo")
              |> Option.unwrap()
          }
        }
        """);

      int value = invokeMain(clazz);
      assertThat(value).isEqualTo(1);
    }

    @Test
    void assocAndGet_structKey() throws Exception {
      var clazz = compileDebug("""
        Main {
          use std/Hash,
          use std/Map,
          use std/Option,

          type User = { id: Int, name: String },

          main = fn(): Int -> {
            let hash = Hash.new(fn(user: User) -> user.id)
            let map = Map.new(hash)

            let user = User { id = 1, name = "Bob", }
            let mapWithKey = Map.assoc(map, user, 10)

            let userCopy = User { id = 1, name = "Bob", }
            mapWithKey
              |> Map.get(userCopy)
              |> Option.unwrap()
          }
        }
        """);

      int value = invokeMain(clazz);
      assertThat(value).isEqualTo(10);
    }

    @Test
    void dissoc() throws Exception {
      var clazz = compileDebug("""
        Main {
          use std/Hash,
          use std/Map,
          use std/Option,

          main = fn(): Boolean -> {
            let hash = Hash.new(fn(value) -> 0)
            let map = Map.new(hash)

            let mapWithKey = map |> Map.assoc("foo", 1)
            let mapWithoutKey = mapWithKey |> Map.dissoc("foo")

            let result = mapWithoutKey |> Map.get("foo")
            Option.isSome(result) == false
          }
        }
        """);

      boolean result = invokeMain(clazz);
      assertThat(result).isTrue();
    }

    @Test
    void size() throws Exception {
      var clazz = compileDebug("""
        Main {
          use std/Hash,
          use std/Map,

          main = fn(): Int -> {
            let hash = Hash.new(fn(value) -> 0)
            let map = Map.new(hash)

            let map1 = map |> Map.assoc("a", 1)
            let map2 = map1 |> Map.assoc("b", 2)
            let map3 = map2 |> Map.assoc("c", 3)

            Map.size(map3)
          }
        }
        """);

      int size = invokeMain(clazz);
      assertThat(size).isEqualTo(3);
    }

    @Test
    void getOr() throws Exception {
      var clazz = compileDebug("""
        Main {
          use std/Hash,
          use std/Map,

          main = fn(): Int -> {
            let hash = Hash.new(fn(value) -> 0)
            let map = Map.new(hash)

            let mapWithKey = Map.assoc(map, "foo", 42)

            // Test existing key
            let existingValue = Map.getOr(mapWithKey, "foo", 99)

            // Verify existing key value
            existingValue
          }
        }
        """);

      int existingValue = invokeMain(clazz);
      assertThat(existingValue).isEqualTo(42);

      var clazz2 = compileDebug("""
        Main {
          use std/Hash,
          use std/Map,

          main = fn(): Int -> {
            let hash = Hash.new(fn(value) -> 0)
            let map = Map.new(hash)

            let mapWithKey = Map.assoc(map, "foo", 42)

            // Test missing key
            let defaultValue = Map.getOr(mapWithKey, "bar", 99)

            // Verify default value
            defaultValue
          }
        }
        """);

      int defaultValue = invokeMain(clazz2);
      assertThat(defaultValue).isEqualTo(99);
    }

    @Test
    void update() throws Exception {
      var clazz = compileDebug("""
        Main {
          use std/Hash,
          use std/Map,
          use std/Option,

          main = fn(): Int -> {
            let hash = Hash.new(fn(value) -> 0)
            let map = Map.new(hash)

            let mapWithKey = map |> Map.assoc("counter", 5)
            let mapWithUpdatedKey = mapWithKey |> Map.update("counter", fn(value) ->
              if (Option.isSome(value)) {
                Option.unwrap(value) * 2
              } else {
                0
              }
            )

            mapWithUpdatedKey
              |> Map.get("counter")
              |> Option.unwrap()
          }
        }
        """);

      int value = invokeMain(clazz);
      assertThat(value).isEqualTo(10); // 5 * 2
    }
  }

  @Nested
  class OptionTest extends BaseTest {
    @Test
    void someAndUnwrap() throws Exception {
      var clazz = compile("""
        Main {
          use std/Option,

          main = fn(): Int -> {
            let opt = Option.some(42)
            Option.unwrap(opt)
          }
        }
        """);

      int value = invokeMain(clazz);
      assertThat(value).isEqualTo(42);
    }

    @Test
    void noneAndIsSome() throws Exception {
      var clazz = compile("""
        Main {
          use std/Option,

          main = fn(): Boolean -> {
            let opt: Option.T[Int] = Option.none()
            !Option.isSome(opt)
          }
        }
        """);

      boolean result = invokeMain(clazz);
      assertThat(result).isTrue();
    }

    @Test
    void unwrapOr() throws Exception {
      var clazz = compile("""
        Main {
          use std/Option,

          main = fn(): Int -> {
            let some = Option.some(42)

            // Test unwrapOr on Some
            let someValue = Option.unwrapOr(some, 99)

            // Test unwrapOr on None
            let noneValue = Option.unwrapOr(Option.None, 99)

            // Return both values to verify
            someValue * 1000 + noneValue
          }
        }
        """);

      int result = invokeMain(clazz);
      assertThat(result).isEqualTo(42099); // 42 * 1000 + 99
    }

    @Test
    void map() throws Exception {
      var clazz = compile("""
        Main {
          use std/Option,

          main = fn(): Int -> {
            let some = Option.some(21)

            // Map Some value
            let mappedSome = Option.map(some, fn(n) -> n * 2)
            let someResult = Option.unwrap(mappedSome)

            // Map None value
            let none: Option.T[Int] = Option.None
            let mappedNone = Option.map(none, fn(n) -> n * 2)
            let isNoneResult = !Option.isSome(mappedNone)

            // Return result
            if (isNoneResult) {
              someResult
            } else {
              0
            }
          }
        }
        """);

      int result = invokeMain(clazz);
      assertThat(result).isEqualTo(42); // 21 * 2 * 1
    }

    @Test
    void flatMap() throws Exception {
      var clazz = compile("""
        Main {
          use std/Option,

          main = fn(): Int -> {
            // Define isEven function inside main
            let isEven = fn(n: Int): Boolean -> {
              let half = n / 2
              let doubled = half * 2
              doubled == n
            }

            // Define half function inside main
            let half = fn(n: Int): Option.T[Int] -> {
              if (isEven(n)) {
                Option.some(n / 2)
              } else {
                Option.None
              }
            }

            // Test flatMap with Some result
            let evenOpt = Option.some(84)
            let halfEven = Option.flatMap(evenOpt, half)
            let evenResult = Option.unwrap(halfEven)

            // Test flatMap with None result
            let oddOpt = Option.some(43)
            let halfOdd = Option.flatMap(oddOpt, half)
            let isSomeOdd = Option.isSome(halfOdd)
            let oddIsNone = isSomeOdd == false

            // Test flatMap with None input
            let noneOpt = Option.none()
            let noneResult = Option.flatMap(noneOpt, half)
            let isSomeNone = Option.isSome(noneResult)
            let noneIsNone = isSomeNone == false

            // Return result
            if (oddIsNone && noneIsNone) {
              evenResult
            } else {
              0
            }
          }
        }
        """);

      int result = invokeMain(clazz);
      assertThat(result).isEqualTo(42); // 84 / 2 * 1
    }

    @Test
    void filter() throws Exception {
      var clazz = compile("""
        Main {
          use std/Option,

          main = fn(): Boolean -> {
            let opt = Option.some(42)

            // Filter that passes
            let filtered1 = Option.filter(opt, fn(n) -> n > 40)
            let result1 = Option.isSome(filtered1)

            // Filter that fails
            let filtered2 = Option.filter(opt, fn(n) -> n < 40)
            let isSome2 = Option.isSome(filtered2)
            let result2 = isSome2 == false

            // Filter on None
            let none: Option.T[Int] = Option.none()
            let filtered3 = Option.filter(none, fn(n) -> true)
            let isSome3 = Option.isSome(filtered3)
            let result3 = isSome3 == false

            // Combine results
            let r1And2 = result1 && result2
            let allResults = r1And2 && result3
            allResults
          }
        }
        """);

      boolean result = invokeMain(clazz);
      assertThat(result).isTrue();
    }
  }

  @Nested
  class ListTest extends BaseTest {
    @Test
    void newAndSize() throws Exception {
      var clazz = compile("""
        Main {
          use std/List,

          main = fn(): Int -> {
            let list: List.T[Int] = List.new()
            List.size(list)
          }
        }
        """);

      int size = invokeMain(clazz);
      assertThat(size).isEqualTo(0);
    }

    @Test
    void conjAndGet() throws Exception {
      var clazz = compile("""
        Main {
          use std/List,

          main = fn(): Int -> {
            let list = List.new()
            let list1 = List.conj(list, 10)
            let list2 = List.conj(list1, 20)
            let list3 = List.conj(list2, 30)

            // Get elements and verify
            let first = List.get(list3, 0)
            let second = List.get(list3, 1)
            let third = List.get(list3, 2)

            first + second + third
          }
        }
        """);

      int sum = invokeMain(clazz);
      assertThat(sum).isEqualTo(60); // 10 + 20 + 30
    }

    @Test
    void map() throws Exception {
      var clazz = compile("""
        Main {
          use std/List,

          main = fn(): Int -> {
            let list = List.new()
            let list1 = List.conj(list, 1)
            let list2 = List.conj(list1, 2)
            let list3 = List.conj(list2, 3)

            // Map elements
            let mapped = List.map(list3, fn(n) -> n * 10)

            // Get elements and verify
            let first = List.get(mapped, 0)
            let second = List.get(mapped, 1)
            let third = List.get(mapped, 2)

            first + second + third
          }
        }
        """);

      int sum = invokeMain(clazz);
      assertThat(sum).isEqualTo(60); // 10 + 20 + 30
    }

    @Test
    void filter() throws Exception {
      var clazz = compile("""
        Main {
          use std/List,

          main = fn(): Int -> {
            // Define isEven function inside main
            let isEven = fn(n: Int): Boolean -> {
              let half = n / 2
              let doubled = half * 2
              doubled == n
            }

            let list = List.new()
            let list1 = List.conj(list, 1)
            let list2 = List.conj(list1, 2)
            let list3 = List.conj(list2, 3)
            let list4 = List.conj(list3, 4)
            let list5 = List.conj(list4, 5)

            // Filter even numbers
            let filtered = List.filter(list5, isEven)

            // Get size and elements
            let size = List.size(filtered)
            let first = List.get(filtered, 0)
            let second = List.get(filtered, 1)

            // Return result as a single number
            let result = 0
            let result1 = result + size * 100
            let result2 = result1 + first * 10
            let result3 = result2 + second
            result3
          }
        }
        """);

      int result = invokeMain(clazz);
      assertThat(result).isEqualTo(224); // 2 * 100 + 2 * 10 + 4
    }

    @Test
    void reduce() throws Exception {
      var clazz = compile("""
        Main {
          use std/List,

          main = fn(): Int -> {
            let list = List.new()
            let list1 = List.conj(list, 1)
            let list2 = List.conj(list1, 2)
            let list3 = List.conj(list2, 3)
            let list4 = List.conj(list3, 4)
            let list5 = List.conj(list4, 5)

            // Reduce to sum
            List.reduce(list5, 0, fn(acc, n) -> acc + n)
          }
        }
        """);

      int sum = invokeMain(clazz);
      assertThat(sum).isEqualTo(15); // 1 + 2 + 3 + 4 + 5
    }
  }

  @Nested
  class ResultTest extends BaseTest {
    @Test
    void okAndIsOk() throws Exception {
      var clazz = compile("""
        Main {
          use std/Result,

          main = fn(): Boolean -> {
            let result: Result.T[Int, String] = Result.ok(42)
            Result.isOk(result)
          }
        }
        """);

      boolean isOk = invokeMain(clazz);
      assertThat(isOk).isTrue();
    }

    @Test
    void errAndIsOk() throws Exception {
      var clazz = compile("""
        Main {
          use std/Result,

          main = fn(): Boolean -> {
            let err: Result.T[Int, String] = Result.err("error")
            !Result.isOk(err)
          }
        }
        """);

      boolean isNotOk = invokeMain(clazz);
      assertThat(isNotOk).isTrue();
    }

    @Test
    void getOrElse() throws Exception {
      var clazz = compile("""
        Main {
          use std/Result,

          main = fn(): Int -> {
            let ok: Result.T[Int, String] = Result.ok(42)
            let err: Result.T[Int, String] = Result.err("error")

            // Test getOrElse on Ok
            let okValue = Result.getOrElse(ok, fn() -> 99)

            // Test getOrElse on Err
            let errValue = Result.getOrElse(err, fn() -> 99)

            // Return both values to verify
            okValue * 1000 + errValue
          }
        }
        """);

      int result = invokeMain(clazz);
      assertThat(result).isEqualTo(42099); // 42 * 1000 + 99
    }

    @Test
    void map() throws Exception {
      var clazz = compile("""
        Main {
          use std/Result,

          main = fn(): Int -> {
            let ok: Result.T[Int, String] = Result.ok(21)
            let err: Result.T[Int, String] = Result.err("error")

            // Map Ok value
            let mappedOk = Result.map(ok, fn(n) -> n * 2)
            let okResult = Result.getOrElse(mappedOk, fn() -> 0)

            // Map Err value
            let mappedErr = Result.map(err, fn(n) -> n * 2)
            let errIsErr = !Result.isOk(mappedErr)

            // Return result
            if (errIsErr) {
              okResult
            } else {
              0
            }
          }
        }
        """);

      int result = invokeMain(clazz);
      assertThat(result).isEqualTo(42); // 21 * 2 * 1
    }

    @Test
    void mapErr() throws Exception {
      var clazz = compile("""
        Main {
          use std/Result,
          use std/String,

          main = fn(): Boolean -> {
            let ok: Result.T[Int, String] = Result.Ok(42)
            let err: Result.T[Int, String] = Result.Err("error")

            // MapErr on Ok value
            let mappedOkErr = Result.mapErr(ok, fn(e) -> String.concat(e, "!"))
            let okIsOk = Result.isOk(mappedOkErr)

            // MapErr on Err value
            let mappedErrErr = Result.mapErr(err, fn(e) -> String.concat(e, "!"))
            let errIsErr = !Result.isOk(mappedErrErr)

            okIsOk && errIsErr
          }
        }
        """);

      boolean result = invokeMain(clazz);
      assertThat(result).isTrue();
    }

    @Test
    void flatMap() throws Exception {
      var clazz = compile("""
        Main {
          use std/Result,

          main = fn(): Int -> {
            // Define isEven function inside main
            let isEven = fn(n: Int): Boolean -> {
              let half = n / 2
              let doubled = half * 2
              doubled == n
            }

            // Define half function inside main
            let half = fn(n: Int): Result.T[Int, String] -> {
              if (isEven(n)) {
                Result.Ok(n / 2)
              } else {
                let errorMsg = "odd"
                Result.Err(errorMsg)
              }
            }

            // Test flatMap with Ok result
            let evenResult: Result.T[Int, String] = Result.Ok(84)
            let halfEven = Result.flatMap(evenResult, half)
            let evenValue = Result.getOrElse(halfEven, fn() -> 0)

            // Test flatMap with Err result from function
            let oddResult: Result.T[Int, String] = Result.Ok(43)
            let halfOdd = Result.flatMap(oddResult, half)
            let isOkOdd = Result.isOk(halfOdd)
            let oddIsErr = isOkOdd == false

            // Test flatMap with Err input
            let errMsg = "error"
            let errResult: Result.T[Int, String] = Result.Err(errMsg)
            let errFlatMap = Result.flatMap(errResult, half)
            let isOkErr = Result.isOk(errFlatMap)
            let errIsErr = isOkErr == false

            // Return result
            if (oddIsErr && errIsErr) {
              evenValue
            } else {
              0
            }
          }
        }
        """);

      int result = invokeMain(clazz);
      assertThat(result).isEqualTo(42); // 84 / 2 * 1
    }

    @Test
    void toOption() throws Exception {
      var clazz = compile("""
        Main {
          use std/Result,
          use std/Option,

          main = fn(): Boolean -> {
            let ok: Result.T[Int, String] = Result.Ok(42)
            let err: Result.T[Int, String] = Result.Err("error")

            // Convert Ok to Option
            let okOption = Result.toOption(ok)
            let okIsSome = Option.isSome(okOption)
            let okValue = Option.unwrapOr(okOption, 0)

            // Convert Err to Option
            let errOption = Result.toOption(err)
            let errIsNone = !Option.isSome(errOption)

            okIsSome && errIsNone && okValue == 42
          }
        }
        """);

      boolean result = invokeMain(clazz);
      assertThat(result).isTrue();
    }
  }
}
