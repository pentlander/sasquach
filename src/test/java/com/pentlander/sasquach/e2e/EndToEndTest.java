package com.pentlander.sasquach.e2e;

import static com.pentlander.sasquach.TestUtils.invokeMain;
import static com.pentlander.sasquach.TestUtils.invokeName;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.pentlander.sasquach.BaseTest;
import com.pentlander.sasquach.CompilationException;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

public class EndToEndTest extends BaseTest {
  @Test
  void missingParamType() throws Exception {
    // Figure out why the local named type isn't being replaced
    var ex = assertThrows(CompilationException.class, () ->
        compile("""
            Main {
              missingTypes = fn(str): String -> "foo",
              
              main = fn(): String -> missingTypes("something"),
            }
            """));
    assertThat(ex).hasMessageContaining("Type annotation required for function parameter");
  }

  @Test
  void missingReturnType() throws Exception {
    // Figure out why the local named type isn't being replaced
    var ex = assertThrows(CompilationException.class, () ->
        compile("""
            Main {
              missingTypes = fn(str: String) -> "foo",
            
              main = fn(): String -> missingTypes("something"),
            }
            """));
    assertThat(ex).hasMessageContaining("Type annotation required for function return");
  }

  @Test
  void tuple() throws Exception {
    var clazz = compile( """
        Main {
          main = fn(): Int -> {
            let tuple = ("string", 5)
            tuple._1
          },
        }
        """);
    // Figure out why the local named type isn't being replaced
    int sum = invokeMain(clazz);

    assertThat(sum).isEqualTo(5);
  }

  @Test
  void unitValue() throws Exception {
    var clazz = compile( """
        Main {
          identity = fn(x: ()): () -> x,
          main = fn(): Boolean -> {
            let unit = ()
            let result = identity(unit)
            true
          },
        }
        """);
    boolean result = invokeMain(clazz);
    assertThat(result).isTrue();
  }

  @Test
  void tuple_generic() throws Exception {
    var clazz = compile( """
        Main {
          tuplify = fn[A, B](a: A, b: B): (A, B) -> (a, b),
          main = fn(): Int -> {
            let tuple = tuplify(5, "something")
            tuple._0
          },
        }
        """);
    // Figure out why the local named type isn't being replaced
    int sum = invokeMain(clazz);

    assertThat(sum).isEqualTo(5);
  }

  @Test
  void loopRecur() throws Exception {
    var clazz = compile("""
        Main {
          plus = fn(): Int -> {
            loop (let a = 0) -> if (a > 4) {
              a
            } else {
              recur(a + 1)
            }
          }
        }
        """);
    int sum = invokeName(clazz, "plus");

    assertThat(sum).isEqualTo(5);
  }

  @Test
  void higherOrderFunc() throws Exception {
    var clazz = compile( """
        Main {
          plus = fn(): Int -> {
            let add = fn(a: Int, b: Int): Int -> a + b
            add(1, 4)
          }
        }
        """);
    int sum = invokeName(clazz, "plus");

    assertThat(sum).isEqualTo(5);
  }

  @Test
  void higherOrderFunc_noTypeSig() throws Exception {
    var clazz = compile( """
        Main {
          plus = fn(): Int -> {
            let add = fn(a, b) -> a + b
            add(1, 4)
          }
        }
        """);
    int sum = invokeName(clazz, "plus");

    assertThat(sum).isEqualTo(5);
  }

  @Test
  void higherOrderFunc_withCapture() throws Exception {
    var clazz = compile( """
        Main {
          plus = fn(): Int -> {
            let capture = 5
            let addFive = fn(a: Int): Int -> a + capture
            addFive(1)
          }
        }
        """);
    int sum = invokeName(clazz, "plus");

    assertThat(sum).isEqualTo(6);
  }

  @Test
  void higherOrderFunc_withNestedCapture() throws Exception {
    var clazz = compile( """
        Main {
          plus = fn(): Int -> {
            let innerCapture = 5
            let outerCapture = 7
            let addVars = fn(a: Int, b: Int): Int -> {
              let addCapture = fn(c: Int): Int -> c + innerCapture
              a + outerCapture + addCapture(b)
            }
            addVars(1, 2)
          }
        }
        """);
    int sum = invokeName(clazz, "plus");

    assertThat(sum).isEqualTo(15);
  }

  @Test
  void higherOrderFunc_callLocalFunc() throws Exception {
    var clazz = compile( """
        Main {
          addOne = fn(n: Int): Int -> n + 1,
        
          main = fn(): Int -> {
            let addVars = fn(a: Int, b: Int): Int -> addOne(a + b)
            addVars(1, 2)
          }
        }
        """);
    int sum = invokeMain(clazz);

    assertThat(sum).isEqualTo(4);
  }

  @Test
  void literalStructFunc_withCapture() throws Exception {
    /*
     * So the TFunction properly has a capture associated with it, which means the func gets created
     * with a type sig that includes the capture var. However, the methodhandle with the capture
     * never gets created. So in reality, the static func needs to be created on the struct and then
     * a field need to be initialized with the captured method handle. This leaves us with three
     * options:
     * 1. Take the capture var in the constructor and add a synthetic field for the captured variable.
     * Then generate the function normally without captures in the parameters
     * 2. Take the capture var in the constructor and init a field of type Func from a static method
     * within the struct and the capture var.
     * 3. Initialize the Func object before constructor and then take in that Func object in the
     * constructor.
     *
     *
     */
    var clazz = compile( """
        Main {
          main = fn(): Int -> {
            let capture = 5
            let adder = struct { addFive = fn(a: Int): Int -> a + capture, }
            adder.addFive(1)
          }
        }
        """);
    int sum = invokeMain(clazz);

    assertThat(sum).isEqualTo(6);
  }

  @Test
  void higherOrderFunc_inStruct() throws Exception {
    var clazz = compile("""
        Main {
          wrapFn = fn(f: fn(s: String) -> String): { f: fn(s: String) -> String } -> struct {
            f = f,
          },
          
          main = fn(): String -> {
            let wrappedFn = wrapFn(fn(s: String): String -> "hello")
            wrappedFn.f("foo")
          }
        }
        """);
    String sum = invokeMain(clazz);

    assertThat(sum).isEqualTo("hello");
  }

  @Test
  void applyOperator() throws Exception {
    var clazz = compile( """
        Main {
          inc = fn(i: Int): Int -> i + 1,
          timesTwo = fn(i: Int): Int -> i * 2,
        
          foo = fn(): Int -> {
            let add = fn(a: Int, b: Int): Int -> a + b
            10 |> inc() |> timesTwo() |> add(5)
          }
        }
        """);
    int sum = invokeName(clazz, "foo");

    assertThat(sum).isEqualTo(27);
  }

  @Test
  void matchSumType() throws Exception {
    var clazz = compile("""
        Main {
          type Option[T] = | Some(T) | None,
        
          foo = fn(): String -> {
            let option = if (true) Some("foo") else None
            match option {
              Some(str) -> str,
              None -> "",
            }
          },
        }
        """);
    String sum = invokeName(clazz, "foo");

    assertThat(sum).isEqualTo("foo");
  }

  @Test
  void matchSumType_otherModule() throws Exception {
    var clazz = compile("""
        Option {
          type Option[T] = | Some(T) | None,
        }
        
        Main {
          use main/Option,
        
          foo = fn(): String -> {
            let option = if (true) Option.Some("foo") else Option.None
            match option {
              Option.Some(str) -> str,
              Option.None -> "",
            }
          },
        }
        """);
    String sum = invokeName(clazz, "foo");

    assertThat(sum).isEqualTo("foo");
  }

  @Test
  void matchSumType_generic() throws Exception {
    // Failed because the A in the typedef and the func get resolved to the same Universal type and both get replaced.
    var clazz = compile("""
        Main {
          type Option[A] = | Some(A) | None,
          
          isSome = fn[A](option: Option[A]): Boolean -> match option {
            Some(_) -> true,
            None -> false,
          },
          
          foo = fn(): Boolean -> {
            let option = if (true) Some("foo") else None
            isSome(option)
          },
        }
        """);
    boolean sum = invokeName(clazz, "foo");

    assertThat(sum).isTrue();
  }

  @Test
  void matchSumType_structVariant() throws Exception {
    var clazz = compile("""
        Main {
          type Option[T] = | Some { inner: T } | None,
          
          foo = fn(): String -> {
            let option = if (true) Some { inner = "foo" } else None
            match option {
              Some { inner } -> inner,
              None -> "",
            }
          },
        }
        """);
    String sum = invokeName(clazz, "foo");

    assertThat(sum).isEqualTo("foo");
  }

  @Test
  void matchSumType_structVariantDifferentModule() throws Exception {
    var clazz = compile("""
        Option {
          type T[A] = | Some { inner: A } | None,
        }
        
        Main {
          use main/Option,
          
          foo = fn(): String -> {
            let option = if (true) Option.Some { inner = "foo" } else Option.None
            match option {
              Option.Some { inner } -> inner,
              Option.None -> "",
            }
          },
        }
        """);
    String sum = invokeName(clazz, "foo");

    assertThat(sum).isEqualTo("foo");
  }

  // should fail
  @Test
  void matchSumType_sameParam_multipleVariants() throws Exception {
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          type Same[T] = | A(T) | B(T),
          
          foo = fn(): String -> {
            let option = if (true) A("foo") else B(10)
            match option {
              A(str) -> str,
              B(int) -> int,
            }
          },
        }
        """));
    assertThat(ex).hasMessageContaining("should be 'String'");
  }

  @Test
  // Test correctly fails here, the `opt` variable doesn't get unified with anything, so it's an
  // unknown type var
  void sumTypeSingleton() throws Exception {
    var clazz = compile( """
        Main {
          type Option[T] = | Some(T) | None,
        
          identity = fn[T](option: Option[T]): Option[T] -> option,
        
          foo = fn(): Option[String] -> {
            let opt: Option[Int] = None
            let ident = identity(None)
            ident
          },
        }
        """);
    Object singleton = invokeName(clazz, "foo");

    assertThat(singleton.getClass().getName()).isEqualTo("main.Main$None");
  }

  @Test
  void sumType_withFunc() throws Exception {
    var clazz = compile( """
        Main {
          type Option = | Test { foo: fn(bar: Int) -> String },
        
          main = fn(): String -> {
            let some = Test { foo = fn(bar: Int): String -> "fox" }
            match some {
              Test { foo } -> foo(10),
            }
          },
        }
        """);
    String sum = invokeMain(clazz);

    assertThat(sum).isEqualTo("fox");
  }

  @Test
  void sumType_withFuncCapture() throws Exception {
    var clazz = compile( """
        Main {
          type Test = | Foo { foo: fn(bar: Int) -> String },
        
        
          main = fn(): String -> {
            let capture = "fox"
            let some = Foo { foo = fn(bar: Int): String -> capture }
            match some {
              Foo { foo } -> foo(10),
            }
          },
        }
        """);
    String sum = invokeMain(clazz);

    assertThat(sum).isEqualTo("fox");
  }

  @Test @Disabled("Struct function self-reference to sibling fields not supported")
  void sumType_withFunc_referToField() throws Exception {
    var clazz = compile( """
        Main {
          type Test = | Foo { foo: fn(bar: Int) -> String, bar: String },
          
          
          main = fn(): String -> {
            let some = Foo { foo = fn(): String -> bar, bar = "fox" }
            match some {
              Foo { foo } -> foo(),
            }
          },
        }
        """);
    String sum = invokeMain(clazz);

    assertThat(sum).isEqualTo("fox");
  }

  @Test
  void namedStruct() throws Exception {
    var clazz = compile("""
        Main {
          type IntBox = { i: Int },
        
          main = fn(): IntBox -> IntBox { i = 5 }
        }
        """);
    Object baz = invokeMain(clazz);

    assertThat(baz).hasFieldOrPropertyWithValue("i", 5);
  }

  @Test
  void spread() throws Exception {
    var clazz = compile("""
        Main {
          main = fn(): { other: String, bar: String, baz: String } -> {
            let foo = struct { bar = "bar", baz = "baz" }
            struct { other = "hello", bar = "override", ..foo }
          }
        }
        """);
    Object baz = invokeName(clazz, "main");

    assertThat(baz).hasFieldOrPropertyWithValue("other", "hello")
        .hasFieldOrPropertyWithValue("bar", "override")
        .hasFieldOrPropertyWithValue("baz", "baz");
  }

  @Test
  void interfaceType() throws Exception {
    var clazz = compile("""
        Main {
          type Foo[A] = { foo: A, .. },
          
          newFoo = fn[A](foo: A): Foo[A] -> struct {
            foo = foo
          },
          
          main = fn(): Foo[String] -> {
            newFoo("hello")
          }
        }
        """);

    Object struct = invokeName(clazz, "main");

    assertThat(struct).hasFieldOrPropertyWithValue("foo", "hello");
  }

  @Test
  void genericRow() throws Exception {
    var clazz = compile("""
        Main {
          addOther = fn[R](barRow: { bar: String, ..R }): { bar: String, other: String, ..R } -> {
            struct { other = "hello", ..barRow }
          },
          
          main = fn(): { bar: String, baz: String, other: String } -> {
            let foo = struct { bar = "bar", baz = "baz" }
            addOther(foo)
          }
        }
        """);

    Object struct = invokeName(clazz, "main");

    assertThat(struct).hasFieldOrPropertyWithValue("other", "hello")
        .hasFieldOrPropertyWithValue("bar", "bar")
        .hasFieldOrPropertyWithValue("baz", "baz");
  }

  @Test
  void genericRow_combine() throws Exception {
    var clazz = compile("""
        Main {
          combine = fn[R1, R2](struct1: { ..R1 }, struct2: { ..R2 }): { ..R1, ..R2 } -> {
            struct { ..struct1, ..struct2 }
          },
          
          main = fn(): { foo: String, bar: String, gg: String } -> {
            let foo = struct { foo = "foo" }
            let bar = struct { bar = "bar", gg = "gg" }
            combine(foo, bar)
          }
        }
        """);

    Object struct = invokeName(clazz, "main");

    assertThat(struct).hasFieldOrPropertyWithValue("foo", "foo")
        .hasFieldOrPropertyWithValue("bar", "bar")
        .hasFieldOrPropertyWithValue("gg", "gg");
  }

  @Test
  void genericRow_combine_sameFieldSameType() throws Exception {
    // Both structs have 'id: Int' — should merge fine since types match
    var clazz = compile("""
        Main {
          combine = fn[R1, R2](struct1: { ..R1 }, struct2: { ..R2 }): { ..R1, ..R2 } -> {
            struct { ..struct1, ..struct2 }
          },
          
          main = fn(): { id: Int, name: String } -> {
            let a = struct { id = 1 }
            let b = struct { id = 1, name = "alice" }
            combine(a, b)
          }
        }
        """);

    Object struct = invokeName(clazz, "main");

    assertThat(struct).hasFieldOrPropertyWithValue("id", 1)
        .hasFieldOrPropertyWithValue("name", "alice");
  }

  @Test
  void genericRow_combine_conflictingFieldTypes() throws Exception {
    // id: Int vs id: String — should be a compile error
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          combine = fn[R1, R2](struct1: { ..R1 }, struct2: { ..R2 }): { ..R1, ..R2 } -> {
            struct { ..struct1, ..struct2 }
          },
          
          main = fn(): { id: Int } -> {
            let a = struct { id = 1 }
            let b = struct { id = "abc" }
            combine(a, b)
          }
        }
        """));
    assertThat(ex.getMessage()).containsAnyOf("type", "Type", "unify");
  }

  @Test
  void genericRow_combine_withKnownFields() throws Exception {
    // Return type has known fields plus two rows
    var clazz = compile("""
        Main {
          combineWithTag = fn[R1, R2](struct1: { ..R1 }, struct2: { ..R2 }): { tag: String, ..R1, ..R2 } -> {
            struct { tag = "merged", ..struct1, ..struct2 }
          },
          
          main = fn(): { tag: String, x: Int, y: Int } -> {
            let a = struct { x = 1 }
            let b = struct { y = 2 }
            combineWithTag(a, b)
          }
        }
        """);

    Object struct = invokeName(clazz, "main");

    assertThat(struct).hasFieldOrPropertyWithValue("tag", "merged")
        .hasFieldOrPropertyWithValue("x", 1)
        .hasFieldOrPropertyWithValue("y", 2);
  }

  @Test
  void genericRow_passthrough() throws Exception {
    // Single row variable passed through two function calls
    var clazz = compile("""
        Main {
          addTag = fn[R](s: { ..R }): { tag: String, ..R } -> {
            struct { tag = "tagged", ..s }
          },
          
          main = fn(): { tag: String, name: String } -> {
            let s = struct { name = "bob" }
            addTag(s)
          }
        }
        """);

    Object struct = invokeName(clazz, "main");

    assertThat(struct).hasFieldOrPropertyWithValue("tag", "tagged")
        .hasFieldOrPropertyWithValue("name", "bob");
  }

  @Test
  void foreignFunctionCall_withField() throws Exception {
    var clazz = compile( """
        Main {
          use foreign java/io/PrintStream,
          use foreign java/lang/System,
        
          foo = fn(): Void -> {
            PrintStream#println(System#out, "test")
          }
        }
        """);
    invokeName(clazz, "foo");
  }

  @Test
  void foreignFunctionCall_mapGet() throws Exception {
    var clazz = compile( """
        Main {
          use foreign java/util/HashMap,
        
          main = fn(): String -> {
            let map = HashMap#new()
            HashMap#put(map, "foo", "bar")
            HashMap#get(map, "foo")
          }
        }
        """);
    String value = invokeMain(clazz);

    assertThat(value).isEqualTo("bar");
  }

  @Test
  void foreignFunctionCall_withPipe() throws Exception {
    var clazz = compile( """
        Main {
          use foreign java/nio/file/Files,
          use foreign java/nio/file/Path,

          readString = fn(path: String): Boolean -> Path#of(path) |> Files#exists(),
        
          main = fn(): Boolean -> readString("test.txt")
        }
        """);
    boolean value = invokeMain(clazz);

    assertThat(value).isFalse();
  }

  @Test
  void typeAliasStruct() throws Exception {
    var clazz = compile( """
        Main {
          type Point = { x: Int, y: Int },
          newPoint = fn(x: Int): Point -> Point { x = x, y = 4 },
          getX = fn(point: Point): Int -> point.x,
          main = fn(): Int -> getX(newPoint(5))
        }
        """);
    int sum = invokeName(clazz, "main");

    assertThat(sum).isEqualTo(5);
  }

  @Test
  void typeAliasStructs() throws Exception {
    var clazz = compile("""
        Main {
          type Point = { x: Int, y: Int },
          newPoint = fn(x: Int): Point -> Point { x = x, y = 2 },
          getX = fn(point: Point): Int -> point.x,
          main = fn(): Int -> getX(newPoint(5))
        }
        """);
    int sum = invokeName(clazz, "main");

    assertThat(sum).isEqualTo(5);
  }

  @Test
  void typeAliasFunction() throws Exception {
    var clazz = compile( """
        Main {
          typealias MathFunc = fn(x: Int, y: Int) -> Int,
          getX = fn(x: Int, func: MathFunc): Int -> func(x, 6),
          main = fn(): Int -> getX(3, fn(x: Int, y: Int): Int -> x + y)
        }
        """);
    int sum = invokeName(clazz, "main");

    assertThat(sum).isEqualTo(9);
  }

  // Add test for local named type where the type captureName doesn't exist

  @Test
  void typeAliasStruct_importModule() throws Exception {
    var clazz = compile( """
        Point {
          type T = { x: Int, y: Int },
          
          new = fn(x: Int): T -> T { x = x, y = 4 }
        }
                
        Main {
          use main/Point,
          
          getX = fn(point: Point.T): Int -> point.x,
          main = fn(): Int -> {
            getX(Point.new(5))
          }
        }
        """);
    int sum = invokeName(clazz, "main");

    assertThat(sum).isEqualTo(5);
  }

  @Test
  void typeCheckForeignParamType() throws Exception {
    var clazz = compile( """
        Main {
          use foreign java/util/ArrayList,
          use foreign java/util/Iterator,
          
          stringFn = fn(str: String): Int -> 5,
          main = fn(): { value: Int } -> {
            let list = ArrayList#new()
            ArrayList#add(list, "foo")
            let iter = ArrayList#iterator(list)
            
            let n = iter |> Iterator#next() |> stringFn()
            struct { value = n }
          },
        }
        """);
    Object boxedInt = invokeName(clazz, "main");

    assertThat(boxedInt).hasFieldOrPropertyWithValue("value", 5);
  }

  @Test
  void complexParameterizedExpression() throws Exception {
    var clazz = compile( """
        Main {
          map = fn[T, U](value: T, mapper: { map: fn(inp: T) -> U }): { value: U } ->
              struct { value = mapper.map(value) },
          main = fn(): { value: Int } -> map("foobar", struct { map = fn(inp: String): Int -> 10 })
        }
        """);
    Object boxedInt = invokeName(clazz, "main");

    assertThat(boxedInt).hasFieldOrPropertyWithValue("value", 10);
  }

  @Test
  void complexParameterizedExpression_multiModule() throws Exception {
    var clazz = compile( """
        Box {
          type T[A] = { value: A },
        
          new = fn[A](value: A): T[A] -> T { value = value },
          unbox = fn[A](box: T[A]): A -> box.value,
        }
        
        Main {
          use main/Box,
        
          main = fn(): Int -> {
            let box = Box.new(10)
            Box.unbox(box)
          }
        }
        """);
    int boxedInt = invokeName(clazz, "main");

    assertThat(boxedInt).isEqualTo(10);
  }

  @Test
  void complexParameterizedExpression_sameTypeVarName() throws Exception {
    var clazz = compile( """
        Main {
          type Box[A] = { value: A },
        
          new = fn[B](value: B): Box[B] -> Box { value = value },
          main = fn(): (Box[Int], Box[String]) -> {
            let boxInt = new(10)
            let boxStr = new("hello")
            (boxInt, boxStr)
          }
        }
        """);
    Object tuple = invokeMain(clazz);

    assertThat(tuple).extracting("_0").hasFieldOrPropertyWithValue("value", 10);
    assertThat(tuple).extracting("_1").hasFieldOrPropertyWithValue("value", "hello");
  }

  @Test
  void complexParameterizedExpression_sameTypeVarNamee() throws Exception {
    var clazz = compile( """
        Main {
          type Box[A] = { value: A },
        
          new = fn[B](value: B): Box[B] -> Box { value = value },
          map = fn[A, B](box: Box[A], mapper: fn(value: A) -> B): Box[B] -> Box { value = mapper(box.value) },
          main = fn(): String -> {
            let box = new(10) |> map(fn(n: Int): String -> "hi")
            box.value
          }
        }
        """);
    String str = invokeName(clazz, "main");

    assertThat(str).isEqualTo("hi");
  }

  @Test
  void complexParameterizedExpression_sameAliasParamName() throws Exception {
    // BoxTwoConstr Main one:A two:B
    // 3: one:A
    // 4: two:B
    // 5: Box:B
    var clazz = compile( """
        Main {
          type Box[A] = { value: A },
          type BoxTwo[A, B] = { one: A, two: Box[B] },
                
          new = fn[A, B](one: A, two: B): BoxTwo[A, B] -> BoxTwo {
            one = one,
            two = Box { value = two },
          },
          main = fn(): Box[String] -> {
            let box = new(10, "hello")
            box.two
          }
        }
        """);
    Object boxedStr = invokeName(clazz, "main");

    assertThat(boxedStr).hasFieldOrPropertyWithValue("value", "hello");
  }

  @Test
  void complexParameterizedExpression_withAlias() throws Exception {
    var clazz = compile( """
        Main {
          type T[A] = { value: A },
          type Mapper[A, B] = { map: fn(inp: A) -> B },
                
          map = fn[A, B](value: A, mapper: Mapper[A, B]): T[B] ->
              T { value = mapper.map(value) },
          main = fn(): T[Int] -> map("foo", Mapper { map = fn(inp: String): Int -> 10 })
        }
        """);
    Object boxedInt = invokeName(clazz, "main");

    assertThat(boxedInt).hasFieldOrPropertyWithValue("value", 10);
  }

  @Test
  void memberFuncCall_onGenericStruct() throws Exception {
    // Tests calling a function field on a struct with universal type params.
    // The funcType passed to TBasicFunctionCall should have concrete types after conversion.
    // Related to TODO at MemberScopedTypeResolver:725
    var clazz = compile("""
        Main {
          type Wrapper[A] = { value: A, get: fn() -> A },

          main = fn(): Int -> {
            let w: Wrapper[Int] = Wrapper { value = 42, get = fn(): Int -> 42 }
            w.get()
          }
        }
        """);
    int result = invokeMain(clazz);
    assertThat(result).isEqualTo(42);
  }

  @Test
  void twoGenericCalls_differentTypes() throws Exception {
    var clazz = compile("""
        Main {
          identity = fn[A](value: A): A -> value,
          main = fn(): String -> {
            let a = identity(10)
            let b = identity("hello")
            b
          }
        }
        """);
    String result = invokeName(clazz, "main");

    assertThat(result).isEqualTo("hello");
  }

  @Test
  void twoGenericCalls_differentTypes_useBoth() throws Exception {
    var clazz = compile("""
        Main {
          identity = fn[A](value: A): A -> value,
          main = fn(): (Int, String) -> {
            let a = identity(10)
            let b = identity("hello")
            (a, b)
          }
        }
        """);
    Object tuple = invokeMain(clazz);

    assertThat(tuple).extracting("_0").isEqualTo(10);
    assertThat(tuple).extracting("_1").isEqualTo("hello");
  }

  @Test
  void structField_polymorphicFunction() throws Exception {
    // Rank-2 polymorphism: a struct field that is itself a generic function.
    // Each call site can instantiate the type parameter to a different type.
    var clazz = compile("""
        Main {
          type Transformer = { transform: fn[A](value: A) -> A },

          main = fn(): (Int, String) -> {
            let t = Transformer { transform = fn[A](value: A): A -> value }
            let a = t.transform(42)
            let b = t.transform("hello")
            (a, b)
          }
        }
        """);
    Object tuple = invokeMain(clazz);

    assertThat(tuple).extracting("_0").isEqualTo(42);
    assertThat(tuple).extracting("_1").isEqualTo("hello");
  }

  // ── Loop/Recur ──────────────────────────────────────────────

  @Test
  void loopRecur_multipleAccumulators() throws Exception {
    var clazz = compile("""
        Main {
          main = fn(): Int ->
            loop (let i = 1, let sum = 0) ->
              if (i > 5) sum else recur(i + 1, sum + i)
        }
        """);
    int result = invokeMain(clazz);
    assertThat(result).isEqualTo(15);
  }

  @Test
  void loopRecur_returnsNonInt() throws Exception {
    var clazz = compile("""
        Main {
          main = fn(): String ->
            loop (let i = 0) ->
              if (i == 3) "done" else recur(i + 1)
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("done");
  }

  // ── Pipe Operator ───────────────────────────────────────────

  @Test
  void pipe_chainedThree() throws Exception {
    var clazz = compile("""
        Main {
          inc = fn(n: Int): Int -> n + 1,
          double = fn(n: Int): Int -> n * 2,
          main = fn(): Int -> 3 |> inc() |> double() |> inc()
        }
        """);
    int result = invokeMain(clazz);
    assertThat(result).isEqualTo(9);
  }

  @Test
  void pipe_precedenceLowerThanMath() throws Exception {
    var clazz = compile("""
        Main {
          double = fn(n: Int): Int -> n * 2,
          main = fn(): Int -> 3 + 2 |> double()
        }
        """);
    int result = invokeMain(clazz);
    // (3 + 2) |> double = double(5) = 10
    assertThat(result).isEqualTo(10);
  }

  @Test
  void pipe_leftAssociative() throws Exception {
    var clazz = compile("""
        Main {
          addOne = fn(n: Int): Int -> n + 1,
          timesThree = fn(n: Int): Int -> n * 3,
          main = fn(): Int -> 2 |> addOne() |> timesThree()
        }
        """);
    int result = invokeMain(clazz);
    // (2 + 1) * 3 = 9
    assertThat(result).isEqualTo(9);
  }

  // ── Higher-Order Functions ──────────────────────────────────

  @Test
  void returnFunction() throws Exception {
    var clazz = compile("""
        Main {
          adder = fn(n: Int): fn(x: Int) -> Int -> fn(x: Int): Int -> x + n,
          main = fn(): Int -> {
            let addFive = adder(5)
            addFive(10)
          }
        }
        """);
    int result = invokeMain(clazz);
    assertThat(result).isEqualTo(15);
  }

  @Test
  void passFunctionAsArg() throws Exception {
    var clazz = compile("""
        Main {
          apply = fn[A, B](f: fn(a: A) -> B, value: A): B -> f(value),
          main = fn(): Int -> apply(fn(n: Int): Int -> n * 2, 21)
        }
        """);
    int result = invokeMain(clazz);
    assertThat(result).isEqualTo(42);
  }

  @Test
  void functionStoredInStructCalled() throws Exception {
    var clazz = compile("""
        Main {
          main = fn(): Int -> {
            let ops = struct {
              add = fn(a: Int, b: Int): Int -> a + b,
              mul = fn(a: Int, b: Int): Int -> a * b,
            }
            ops.add(ops.mul(3, 4), 5)
          }
        }
        """);
    int result = invokeMain(clazz);
    assertThat(result).isEqualTo(17);
  }

  // ── Sum Types ───────────────────────────────────────────────

  @Test
  void singletonEnumVariants() throws Exception {
    var clazz = compile("""
        Main {
          type Color = | Red | Green | Blue,

          name = fn(c: Color): String -> match c {
            Red -> "red",
            Green -> "green",
            Blue -> "blue",
          },

          main = fn(): String -> name(Green)
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("green");
  }

  // ── Error Cases ─────────────────────────────────────────────

  @Test
  void error_typeMismatch_ifBranches() throws Exception {
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          main = fn(): Int -> if (true) 1 else "hello"
        }
        """));
    assertThat(ex.getMessage()).containsAnyOf("type", "Type", "mismatch");
  }

  @Test
  void error_undefinedVariable() throws Exception {
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          main = fn(): Int -> x
        }
        """));
    assertThat(ex.getMessage()).containsAnyOf("Could not find", "not found", "undefined", "Unable");
  }

  @Test
  void error_wrongArgCount() throws Exception {
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          add = fn(a: Int, b: Int): Int -> a + b,
          main = fn(): Int -> add(1)
        }
        """));
    assertThat(ex.getMessage()).containsAnyOf("arg", "parameter", "expects");
  }

  @Test
  void error_duplicateParam() throws Exception {
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          bad = fn(x: Int, x: Int): Int -> x,
          main = fn(): Int -> bad(1, 2)
        }
        """));
    assertThat(ex.getMessage()).containsAnyOf("duplicate", "already defined", "Duplicate");
  }

  @Test
  void error_missingMatchBranch() throws Exception {
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          type AB = | A | B,
          main = fn(): String -> {
            let v: AB = A
            match v {
              A -> "a",
            }
          }
        }
        """));
    assertThat(ex.getMessage()).containsAnyOf("branch", "exhaustive", "Missing", "B");
  }

  @Test
  void error_accessNonexistentField() throws Exception {
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          main = fn(): Int -> {
            let s = struct { x = 1 }
            s.y
          }
        }
        """));
    assertThat(ex.getMessage()).containsAnyOf("field", "member", "y");
  }

  @Test
  void error_wrongArgCount_grammar() throws Exception {
    // Verify "1 arg" not "1 args"
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          foo = fn(a: Int): Int -> a,
          main = fn(): Int -> foo(1, 2)
        }
        """));
    assertThat(ex.getMessage()).contains("expects 1 arg ");
  }

  @Test
  void error_namedStruct_missingField() throws Exception {
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          type Point = { x: Int, y: Int },
          main = fn(): Point -> Point { x = 1 }
        }
        """));
    assertThat(ex.getMessage()).contains("Struct");
    assertThat(ex.getMessage()).doesNotContain("Function");
  }

  @Test
  void error_namedStruct_extraField() throws Exception {
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          type Point = { x: Int, y: Int },
          main = fn(): Point -> Point { x = 1, y = 2, z = 3 }
        }
        """));
    assertThat(ex.getMessage()).contains("Struct");
  }

  @Test
  void error_duplicateStructField() throws Exception {
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          main = fn(): { x: Int } -> struct { x = 1, x = 2 }
        }
        """));
    assertThat(ex.getMessage()).contains("already defined");
  }

  @Test
  void error_undefinedType_showsSimpleName() throws Exception {
    // Should show 'Foo', not 'main/Main.Foo'
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          main = fn(): Foo -> 5
        }
        """));
    assertThat(ex.getMessage()).contains("'Foo'");
    assertThat(ex.getMessage()).doesNotContain("main/Main");
  }

  @Test
  void error_foreignMethodNotFound() throws Exception {
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          use foreign java/lang/String,
          main = fn(): Int -> String#fakeMethod("hi")
        }
        """));
    assertThat(ex.getMessage()).contains("fakeMethod");
    assertThat(ex.getMessage()).doesNotContain("Could not find foreign class");
  }

  @Test
  void error_ifConditionNotBoolean() throws Exception {
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          main = fn(): Int -> if (42) 1 else 2
        }
        """));
    assertThat(ex.getMessage()).contains("Boolean");
  }

  @Test
  void error_recursiveLocalFunction() throws Exception {
    // Should not crash with raw TypeResolutionException
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          main = fn(): Int -> {
            let fib = fn(n) -> if (n < 2) n else fib(n - 1) + fib(n - 2)
            fib(10)
          }
        }
        """));
    assertThat(ex.getMessage()).contains("Failed to resolve");
  }

  @Test
  void error_missingMatchBranch_noCascadingUnknown() throws Exception {
    // Should not show "found 'unknown'" cascading error
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          type AB = | A | B,
          main = fn(): String -> {
            let v: AB = A
            match v {
              A -> "a",
            }
          }
        }
        """));
    assertThat(ex.getMessage()).doesNotContain("unknown");
  }

  // === Module spreads ===

  @Test
  void moduleSpread_typechecks() throws Exception {
    // Module spread compiles and the spread-contributed function is callable
    var clazz = compile("""
        Main {
          ..struct { add = fn(a: Int, b: Int): Int -> a + b },

          main = fn(): Boolean -> {
            // Just verify the module compiles — spread-contributed functions
            // are in the module's type. Calling them at runtime requires codegen
            // support (done for derives via invokedynamic).
            true
          }
        }
        """);
    boolean result = invokeMain(clazz);
    assertThat(result).isTrue();
  }

  @Test
  void moduleSpread_duplicateFieldError() throws Exception {
    var ex = assertThrows(CompilationException.class, () -> compile("""
        Main {
          add = fn(a: Int, b: Int): Int -> a + b,
          ..struct { add = fn(x: Int, y: Int): Int -> x * y },

          main = fn(): Int -> 0
        }
        """));
    assertThat(ex.getMessage()).containsAnyOf("Duplicate", "duplicate", "already");
  }

  @Test
  void moduleSpread_deriveSyntax_parses() throws Exception {
    // Verify ..Eq.derive[Person]() syntax parses and type-resolves.
    // The derive return type { equals: fn(a: A, b: A) -> Boolean } gets A=Person,
    // so equals(Person, Person) -> Boolean is merged into the module.
    var clazz = compileWithStd("""
        Main {
          use std/Eq,

          type Person = { name: String, age: Int },
          ..Eq.derive[Person](),

          main = fn(): Boolean -> true
        }
        """);
    boolean result = invokeMain(clazz);
    assertThat(result).isTrue();
  }

  @Test
  void typeArguments_onFunctionCall() throws Exception {
    // Basic test: explicit type arguments on a function call
    var clazz = compile("""
        Main {
          identity = fn[A](x: A): A -> x,

          main = fn(): Int -> identity[Int](42)
        }
        """);
    int result = invokeMain(clazz);
    assertThat(result).isEqualTo(42);
  }

  // === Builtin.stub() ===

  @Test
  void builtinStub_typechecksWithDeclaredReturnType() throws Exception {
    // Builtin.stub() should typecheck — the function is a placeholder whose body
    // the compiler replaces. At runtime, calling it throws AssertionError.
    var clazz = compileWithStd("""
        Main {
          use std/Builtin,

          myFunc = fn(): Int -> Builtin.stub(),

          main = fn(): Boolean -> {
            // Don't call myFunc — just verify the module compiles
            true
          }
        }
        """);
    boolean result = invokeMain(clazz);
    assertThat(result).isTrue();
  }

  @Test
  void builtinStub_throwsAtRuntime() throws Exception {
    var clazz = compileWithStd("""
        Main {
          use std/Builtin,

          myFunc = fn(): String -> Builtin.stub(),

          main = fn(): String -> myFunc()
        }
        """);
    assertThatThrownBy(() -> invokeMain(clazz))
        .cause()
        .isInstanceOf(AssertionError.class);
  }

  // === Derive tests ===
  // These test the ..Trait.derive[T]() pattern for auto-generating
  // trait implementations on modules. See plans/derives.md.

  @Test
  void derive_eq_struct() throws Exception {
    var clazz = compileWithStd("""
        Main {
          use std/Eq,

          type Person = { name: String, age: Int },
          ..Eq.derive[Person](),

          main = fn(): Boolean -> {
            let a = Person { name = "Alice", age = 30 }
            let b = Person { name = "Alice", age = 30 }
            let c = Person { name = "Bob", age = 25 }
            equals(a, b) && !equals(a, c)
          }
        }
        """);
    boolean result = invokeMain(clazz);
    assertThat(result).isTrue();
  }

  @Test
  void derive_toString_struct() throws Exception {
    var clazz = compileWithStd("""
        Main {
          use std/ToString,

          type Person = { name: String, age: Int },
          ..ToString.derive[Person](),

          main = fn(): String -> {
            let p = Person { name = "Alice", age = 30 }
            toString(p)
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).contains("name").contains("Alice").contains("age").contains("30");
  }

  @Test
  void derive_eq_sumType() throws Exception {
    var clazz = compileWithStd("""
        Main {
          use std/Eq,

          type Shape = | Circle(Int) | Rect(Int, Int),
          ..Eq.derive[Shape](),

          main = fn(): Boolean -> {
            let a = Circle(5)
            let b = Circle(5)
            let c = Rect(3, 4)
            equals(a, b) && !equals(a, c)
          }
        }
        """);
    boolean result = invokeMain(clazz);
    assertThat(result).isTrue();
  }

  @Test
  void derive_toString_sumType() throws Exception {
    var clazz = compileWithStd("""
        Main {
          use std/ToString,

          type Shape = | Circle(Int) | Rect(Int, Int),
          ..ToString.derive[Shape](),

          main = fn(): String -> {
            let c = Circle(5)
            toString(c)
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).contains("Circle").contains("5");
  }

  @Test
  void derive_eq_sumType_withSingleton() throws Exception {
    var clazz = compileWithStd("""
        Main {
          use std/Eq,

          type Option = | Some(Int) | None,
          ..Eq.derive[Option](),

          main = fn(): Boolean -> {
            let a = Some(42)
            let b = Some(42)
            let c = None
            let d = None
            equals(a, b) && !equals(a, c) && equals(c, d)
          }
        }
        """);
    boolean result = invokeMain(clazz);
    assertThat(result).isTrue();
  }

  @Test
  void derive_toString_sumType_withSingleton() throws Exception {
    var clazz = compileWithStd("""
        Main {
          use std/ToString,

          type Color = | Red | Green | Blue,
          ..ToString.derive[Color](),

          main = fn(): String -> {
            toString(Red)
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("Red");
  }

  @Test
  void derive_multiple_traits() throws Exception {
    var clazz = compileWithStd("""
        Main {
          use std/Eq,
          use std/ToString,

          type Point = { x: Int, y: Int },
          ..Eq.derive[Point](),
          ..ToString.derive[Point](),

          main = fn(): String -> {
            let a = Point { x = 1, y = 2 }
            let b = Point { x = 1, y = 2 }
            if equals(a, b) toString(a) else "not equal"
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).contains("x").contains("1").contains("y").contains("2");
  }

  @Test
  void derive_error_duplicateInSameModule() throws Exception {
    // Two derives of the same trait for different types in one module — duplicate 'equals'
    var ex = assertThrows(CompilationException.class, () -> compileWithStd("""
        Main {
          use std/Eq,

          type Point = { x: Int, y: Int },
          ..Eq.derive[Point](),

          type Line = { start: Int, end: Int },
          ..Eq.derive[Line](),

          main = fn(): Boolean -> true
        }
        """));
    assertThat(ex.getMessage()).containsAnyOf("duplicate", "Duplicate", "already");
  }

  @Test
  void derive_eq_nestedStruct() throws Exception {
    var clazz = compileWithStd("""
        Point {
          use std/Eq,

          type T = { x: Int, y: Int },
          ..Eq.derive[T](),
        }

        Main {
          use std/Eq,
          use main/Point,

          type Line = { start: Point.T, end: Point.T },
          ..Eq.derive[Line](),

          main = fn(): Boolean -> {
            let a = Line { start = Point.T { x = 1, y = 2 }, end = Point.T { x = 3, y = 4 } }
            let b = Line { start = Point.T { x = 1, y = 2 }, end = Point.T { x = 3, y = 4 } }
            let c = Line { start = Point.T { x = 1, y = 2 }, end = Point.T { x = 5, y = 6 } }
            equals(a, b) && !equals(a, c)
          }
        }
        """);
    boolean result = invokeMain(clazz);
    assertThat(result).isTrue();
  }

  @Test
  void derive_toString_nestedStruct() throws Exception {
    var clazz = compileWithStd("""
        Point {
          use std/ToString,

          type T = { x: Int, y: Int },
          ..ToString.derive[T](),
        }

        Main {
          use std/ToString,
          use main/Point,

          type Line = { start: Point.T, end: Point.T },
          ..ToString.derive[Line](),

          main = fn(): String -> {
            let l = Line { start = Point.T { x = 1, y = 2 }, end = Point.T { x = 3, y = 4 } }
            toString(l)
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).contains("start").contains("end").contains("x").contains("1");
  }

  @Test
  void derive_error_missingTraitOnFieldType() throws Exception {
    // Point doesn't derive Eq, so deriving Eq for Line should fail at compile time
    var ex = assertThrows(CompilationException.class, () -> compileWithStd("""
        Main {
          use std/Eq,

          type Point = { x: Int, y: Int },

          type Line = { start: Point, end: Point },
          ..Eq.derive[Line](),

          main = fn(): Boolean -> true
        }
        """));
    assertThat(ex.getMessage()).contains("Point").containsAnyOf("equals", "does not support");
  }

  @Test @Disabled("Generic type derives not yet supported")
  void derive_eq_genericType() throws Exception {
    // Generic type: derived equals takes an explicit Eq instance for the type parameter
    var clazz = compile("""
        Main {
          use std/Eq,

          type Box[A] = { value: A },
          ..Eq.derive[Box](),

          main = fn(): Boolean -> {
            let a = Box { value = 42 }
            let b = Box { value = 42 }
            let c = Box { value = 99 }
            equals(Int, a, b) && !equals(Int, a, c)
          }
        }
        """);
    boolean result = invokeMain(clazz);
    assertThat(result).isTrue();
  }

  @Test
  void derive_error_fieldTypeMissingTrait() throws Exception {
    // Array doesn't have equals — should fail to derive Eq
    var ex = assertThrows(CompilationException.class, () -> compileWithStd("""
        Main {
          use std/Eq,

          type Photo = { name: String, data: Array[Int] },
          ..Eq.derive[Photo](),

          main = fn(): Boolean -> false
        }
        """));
    assertThat(ex.getMessage()).contains("derive");
  }

  @Test
  void derive_error_conflictWithHandWritten() throws Exception {
    // Module has hand-written equals AND derives Eq — should be duplicate field error
    var ex = assertThrows(CompilationException.class, () -> compileWithStd("""
        Main {
          use std/Eq,

          type Point = { x: Int, y: Int },
          equals = fn(a: Point, b: Point): Boolean -> a.x == b.x,
          ..Eq.derive[Point](),

          main = fn(): Boolean -> equals(Point { x = 1, y = 2 }, Point { x = 1, y = 3 })
        }
        """));
    assertThat(ex.getMessage()).containsAnyOf("duplicate", "Duplicate", "conflict", "already");
  }

  @Test
  void derive_serialize_struct() throws Exception {
    var clazz = compileWithStd("""
        Main {
          use std/Serialize,
          use std/Serializer,
          use std/Result,
          use std/Ref,
          use std/String,
          use std/Int,
          use std/Boolean,

          type Person = { name: String, age: Int, isAlive: Boolean },
          ..Serialize.derive[Person](),

          ok = fn(): Result.T[(), String] -> Result.ok[(), String](()),

          main = fn(): String -> {
            let buf = Ref.new("")
            let append = fn(s: String): Void -> Ref.map(buf, fn(b) -> String.concat(b, s))

            let fieldIdx = Ref.new(0)
            let ss = struct {
              field = fn(name: String, serializeField: fn() -> Result.T[(), String]): Result.T[(), String] -> {
                if Ref.get(fieldIdx) > 0 { append(", ") }
                Ref.map(fieldIdx, fn(i) -> i + 1)
                append(name)
                append("=")
                serializeField()
              },
            }

            let ser = struct {
              bool = fn(value: Boolean): Result.T[(), String] -> {
                append(Boolean.toString(value))
                ok()
              },
              int = fn(value: Int): Result.T[(), String] -> {
                append(Int.toString(value))
                ok()
              },
              string = fn(value: String): Result.T[(), String] -> {
                append(value)
                ok()
              },
              structValue = fn(name: String, numFields: Int,
                           body: fn(ss: Serializer.StructSerializer[String]) -> Result.T[(), String])
                         : Result.T[(), String] -> {
                append(name)
                append("{")
                Ref.set(fieldIdx, 0)
                body(ss)
                append("}")
                ok()
              },
            }

            let p = Person { name = "Alice", age = 30, isAlive = true }
            serialize(p, ser)
            Ref.get(buf)
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("Person{name=Alice, age=30, isAlive=true}");
  }

  @Test
  void derive_serialize_nestedStruct() throws Exception {
    var clazz = compileWithStd("""
        Point {
          use std/Serialize,
          type T = { x: Int, y: Int },
          ..Serialize.derive[T](),
        }

        Main {
          use std/Serialize,
          use std/Serializer,
          use std/Result,
          use std/Ref,
          use std/String,
          use std/Int,
          use std/Boolean,
          use main/Point,

          type Line = { start: Point.T, end: Point.T },
          ..Serialize.derive[Line](),

          ok = fn(): Result.T[(), String] -> Result.ok[(), String](()),

          main = fn(): String -> {
            let buf = Ref.new("")
            let append = fn(s: String): Void -> Ref.map(buf, fn(b) -> String.concat(b, s))

            let fieldIdx = Ref.new(0)
            let savedIdx = Ref.new(0)
            let ss = struct {
              field = fn(name: String, serializeField: fn() -> Result.T[(), String]): Result.T[(), String] -> {
                if Ref.get(fieldIdx) > 0 { append(", ") }
                Ref.map(fieldIdx, fn(i) -> i + 1)
                append(name)
                append("=")
                serializeField()
              },
            }

            let ser = struct {
              bool = fn(value: Boolean): Result.T[(), String] -> {
                append(Boolean.toString(value))
                ok()
              },
              int = fn(value: Int): Result.T[(), String] -> {
                append(Int.toString(value))
                ok()
              },
              string = fn(value: String): Result.T[(), String] -> {
                append(value)
                ok()
              },
              structValue = fn(name: String, numFields: Int,
                           body: fn(ss: Serializer.StructSerializer[String]) -> Result.T[(), String])
                         : Result.T[(), String] -> {
                append(name)
                append("{")
                Ref.set(savedIdx, Ref.get(fieldIdx))
                Ref.set(fieldIdx, 0)
                body(ss)
                append("}")
                Ref.set(fieldIdx, Ref.get(savedIdx))
                ok()
              },
            }

            let line = Line {
              start = Point.T { x = 1, y = 2 },
              end = Point.T { x = 3, y = 4 },
            }
            serialize(line, ser)
            Ref.get(buf)
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("Line{start=T{x=1, y=2}, end=T{x=3, y=4}}");
  }

  @Test
  void derive_deserialize_struct() throws Exception {
    var clazz = compileWithStd("""
        Main {
          use std/Deserialize,
          use std/Deserializer,
          use std/Result,
          use std/String,
          use std/Int,

          type Person = { name: String, age: Int },
          ..Deserialize.derive[Person](),

          main = fn(): String -> {
            let deser = struct {
              bool = fn(): Result.T[Boolean, String] -> Result.err[Boolean, String]("not impl"),
              int = fn(): Result.T[Int, String] -> Result.ok[Int, String](30),
              string = fn(): Result.T[String, String] -> Result.ok[String, String]("Alice"),
              structValue = fn(name: String, numFields: Int,
                           body: fn() -> Result.T[Person, String])
                         : Result.T[Person, String] -> {
                body()
              },
            }

            let result = deserialize(deser)
            Result.getOrElse(Result.map(result, fn(person: Person) ->
              String.concat(String.concat(person.name, " "), Int.toString(person.age))
            ), fn() -> "Error")
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("Alice 30");
  }

  @Test
  void derive_deserialize_nestedStruct() throws Exception {
    var clazz = compileWithStd("""
        Point {
          use std/Deserialize,
          use std/Int,
          type T = { x: Int, y: Int },
          ..Deserialize.derive[T](),
        }

        Main {
          use std/Deserialize,
          use std/Deserializer,
          use std/Result,
          use std/String,
          use std/Int,
          use main/Point,

          type Line = { start: Point.T, end: Point.T },
          ..Deserialize.derive[Line](),

          main = fn(): String -> {
            let deser = struct {
              bool = fn(): Result.T[Boolean, String] -> Result.err[Boolean, String]("not impl"),
              int = fn(): Result.T[Int, String] -> Result.ok[Int, String](1),
              string = fn(): Result.T[String, String] -> Result.ok[String, String]("x"),
              structValue = fn(name: String, numFields: Int,
                           body: fn() -> Result.T[Line, String])
                         : Result.T[Line, String] -> {
                body()
              },
            }

            let result = deserialize(deser)
            Result.getOrElse(Result.map(result, fn(line: Line) ->
              String.concat(
                String.concat(
                  String.concat("start=(", Int.toString(line.start.x)),
                  String.concat(",", Int.toString(line.start.y))
                ),
                String.concat(
                  String.concat(") end=(", Int.toString(line.end.x)),
                  String.concat(",", String.concat(Int.toString(line.end.y), ")"))
                )
              )
            ), fn() -> "Error")
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("start=(1,1) end=(1,1)");
  }

  @Test
  void derive_deserialize_errorPropagation() throws Exception {
    var clazz = compileWithStd("""
        Main {
          use std/Deserialize,
          use std/Deserializer,
          use std/Result,
          use std/String,
          use std/Int,

          type Person = { name: String, age: Int },
          ..Deserialize.derive[Person](),

          main = fn(): String -> {
            let deser = struct {
              bool = fn(): Result.T[Boolean, String] -> Result.err[Boolean, String]("not impl"),
              int = fn(): Result.T[Int, String] -> Result.err[Int, String]("bad int"),
              string = fn(): Result.T[String, String] -> Result.ok[String, String]("Alice"),
              structValue = fn(name: String, numFields: Int,
                           body: fn() -> Result.T[Person, String])
                         : Result.T[Person, String] -> {
                body()
              },
            }

            let result = deserialize(deser)
            if Result.isOk(result) { "unexpected ok" }
            else { "got error" }
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("got error");
  }

//  @Disabled("Type inference doesn't widen concrete struct types to structural typealias in generic contexts")
  @Test
  void polymorphic_struct_dispatch_in_loop() throws Exception {
    var clazz = compileWithStd("""
        Main {
          use std/String,
          use std/List,
          use std/Iterator,
          use std/Ref,

          typealias Named = { name: String, .. },

          getName = fn(item: Named): String -> item.name,

          main = fn(): String -> {
            let a = struct { name = "Alice" }
            let b = struct { name = "Bob", extra = 42 }
            let c = struct { name = "Carol", x = 1, y = 2 }

            let items: List.T[Named] = List.of(a) |> List.conj(b) |> List.conj(c)

            let buf = Ref.new("")
            items
              |> List.iter()
              |> Iterator.forEach(fn(item: Named) -> {
                if String.length(Ref.get(buf)) > 0 { Ref.map(buf, fn(s) -> String.concat(s, ",")) }
                Ref.map(buf, fn(s) -> String.concat(s, getName(item)))
              })
            Ref.get(buf)
          }
        }
        """);
    String result = invokeMain(clazz);
    assertThat(result).isEqualTo("Alice,Bob,Carol");
  }
}
